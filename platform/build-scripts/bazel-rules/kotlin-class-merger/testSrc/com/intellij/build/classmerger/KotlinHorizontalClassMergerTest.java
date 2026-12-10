// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.build.classmerger;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Enumeration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public final class KotlinHorizontalClassMergerTest {
  @Rule
  public final TemporaryFolder tmp = new TemporaryFolder();

  private Path fixtureJar() {
    String raw = System.getenv("MERGER_FIXTURE_JARS");
    assertNotNull("MERGER_FIXTURE_JARS env var must be set", raw);
    for (String token : raw.split("\\s+")) {
      if (token.endsWith(".jar")) {
        Path p = Path.of(token);
        if (Files.isRegularFile(p)) return p;
      }
    }
    throw new AssertionError("No .jar found in MERGER_FIXTURE_JARS=" + raw);
  }

  private static List<Path> runtimeClasspathJars() {
    String cp = System.getProperty("java.class.path", "");
    List<Path> jars = new ArrayList<>();
    for (String entry : cp.split(System.getProperty("path.separator"))) {
      if (entry.endsWith(".jar")) {
        Path p = Path.of(entry);
        if (Files.isRegularFile(p)) jars.add(p);
      }
    }
    return jars;
  }

  @Test
  public void mergesKotlinClassesDeterministicallyPreservesBehaviorAndStackTracesAndFiltersClassList() throws Exception {
    Path srcJar = fixtureJar();
    // Copy fixture jar and inject a synthetic *-classes.txt containing both surviving and mergeable class names.
    Path inputJar = tmp.newFile("input.jar").toPath();
    List<String> allInputClassDotNames = new ArrayList<>();
    try (ZipFile in = new ZipFile(srcJar.toFile());
         ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(inputJar))) {
      Enumeration<? extends ZipEntry> entries = in.entries();
      while (entries.hasMoreElements()) {
        ZipEntry ze = entries.nextElement();
        if (ze.isDirectory()) continue;
        byte[] bytes = in.getInputStream(ze).readAllBytes();
        if (ze.getName().endsWith(".class")) {
          String internal = ze.getName().substring(0, ze.getName().length() - 6);
          allInputClassDotNames.add(internal.replace('/', '.'));
        }
        out.putNextEntry(new ZipEntry(ze.getName()));
        out.write(bytes);
        out.closeEntry();
      }
      out.putNextEntry(new ZipEntry("test/sample-classes.txt"));
      out.write((String.join("\n", allInputClassDotNames) + "\n").getBytes(StandardCharsets.UTF_8));
      out.closeEntry();
    }

    Path mergedJar1 = tmp.newFile("merged1.jar").toPath();
    Path mergedJar2 = tmp.newFile("merged2.jar").toPath();
    List<Path> cpJars = runtimeClasspathJars();

    KotlinHorizontalClassMerger.Stats st1 = KotlinHorizontalClassMerger.processJar(inputJar, mergedJar1, cpJars, true);
    KotlinHorizontalClassMerger.Stats st2 = KotlinHorizontalClassMerger.processJar(inputJar, mergedJar2, cpJars, true);

    // 1. Byte-for-byte determinism.
    assertArrayEquals("Merged output must be byte-for-byte deterministic", sha256(mergedJar1), sha256(mergedJar2));
    assertTrue("Expected class reduction: " + st1.inputClasses + " -> " + st1.outputClasses, st1.outputClasses < st1.inputClasses);
    assertTrue("Expected ContinuationImpl merges", st1.mergedCont >= 2);
    assertTrue("Expected SuspendLambda merges", st1.mergedSusp >= 2);
    assertTrue("Expected FunctionReferenceImpl merges", st1.mergedFnRef >= 2);
    assertTrue("Expected $$inlined$ Comparator merges", st1.mergedInlined >= 2);
    assertTrue("Expected $WhenMappings merges", st1.mergedWhen >= 2);
    assertTrue("Expected merged classes to be stripped from *-classes.txt", st1.strippedClassListEntries > 0);
    assertEquals(st1.strippedClassListEntries, st2.strippedClassListEntries);

    // 2. Verify *-classes.txt contains ONLY surviving classes (zero merged-away classes and zero $$Merged$ names).
    Set<String> outputClassDotNames = new TreeSet<>();
    String filteredClassList = null;
    try (ZipFile zf = new ZipFile(mergedJar1.toFile())) {
      Enumeration<? extends ZipEntry> entries = zf.entries();
      while (entries.hasMoreElements()) {
        ZipEntry ze = entries.nextElement();
        if (ze.getName().endsWith(".class")) {
          String internal = ze.getName().substring(0, ze.getName().length() - 6);
          outputClassDotNames.add(internal.replace('/', '.'));
        }
        else if (ze.getName().equals("test/sample-classes.txt")) {
          filteredClassList = new String(zf.getInputStream(ze).readAllBytes(), StandardCharsets.UTF_8);
        }
      }
    }
    assertNotNull(filteredClassList);
    for (String line : filteredClassList.split("\n")) {
      String trimmed = line.trim();
      if (trimmed.isEmpty()) continue;
      assertTrue("Class list entry must still exist in merged JAR: " + trimmed, outputClassDotNames.contains(trimmed));
      assertFalse("Class list must not contain $$Merged$ names: " + trimmed, trimmed.contains("$$Merged$"));
    }

    // 3. Execute all merged code inside a child-first URLClassLoader under -Xverify:all.
    try (URLClassLoader cl = new ChildFirstClassLoader(new URL[]{mergedJar1.toUri().toURL()}, getClass().getClassLoader())) {
      Class<?> outerCls = cl.loadClass("com.intellij.build.classmerger.fixture.SampleOuter");
      Object outer = outerCls.getDeclaredConstructor().newInstance();

      // Suspend funs + SuspendLambdas + NestHost private member access.
      int suspendSum = (Integer) outerCls.getMethod("runSuspends").invoke(outer);
      // stepOne(2) = (2+1)*10 = 30; stepTwo(3) = (3+2+3)+10 = 18; lambda1 = 5*10 = 50; lambda2 = 7+10 = 17 => 115
      assertEquals(115, suspendSum);

      // Function references (stateless INSTANCE + bound receiver).
      int fnSum = (Integer) outerCls.getMethod("runFnRefs").invoke(outer);
      // 3*2 + 4*3 + 2*10 + (5+10) = 6 + 12 + 20 + 15 = 53
      assertEquals(53, fnSum);

      // $$inlined$ Comparators.
      Object sorted = outerCls.getMethod("runComparators").invoke(outer);
      assertEquals(Arrays.asList("a", "cc", "bbb", "bbb", "cc", "a"), sorted);

      // $WhenMappings lazy initialization: mapping FirstEnum must NOT initialize SecondEnum!
      Class<?> firstEnum = cl.loadClass("com.intellij.build.classmerger.fixture.FirstEnum");
      Object firstA = Enum.valueOf(firstEnum.asSubclass(Enum.class), "A");
      assertEquals(11, outerCls.getMethod("mapFirst", firstEnum).invoke(outer, firstA));

      Class<?> probeCls = cl.loadClass("com.intellij.build.classmerger.fixture.LazyProbe");
      assertFalse("SecondEnum must remain uninitialized until its own WhenMappings getter runs",
                  probeCls.getField("secondEnumInitialized").getBoolean(null));

      Class<?> secondEnum = cl.loadClass("com.intellij.build.classmerger.fixture.SecondEnum");
      Class<?> otherCls = cl.loadClass("com.intellij.build.classmerger.fixture.OtherOuter");
      Object other = otherCls.getDeclaredConstructor().newInstance();
      Object secondY = Enum.valueOf(secondEnum.asSubclass(Enum.class), "Y");
      assertEquals(202, otherCls.getMethod("mapSecond", secondEnum).invoke(other, secondY));
      assertTrue("SecondEnum must be initialized after its own WhenMappings getter runs",
                 probeCls.getField("secondEnumInitialized").getBoolean(null));

      // Readable stack traces via BaseContinuationImpl.getStackTraceElement() on merged ContinuationImpl!
      Method captureStepOne = outerCls.getMethod("captureStepOneContinuationFrame");
      StackTraceElement frame = (StackTraceElement) captureStepOne.invoke(outer);
      assertNotNull("Expected non-null StackTraceElement from merged ContinuationImpl", frame);
      assertEquals("Fixture.kt", frame.getFileName());
      assertEquals("stepOne", frame.getMethodName());
      assertEquals("com.intellij.build.classmerger.fixture.SampleOuter", frame.getClassName());
      assertTrue("Expected positive line number in Fixture.kt, got " + frame.getLineNumber(), frame.getLineNumber() > 0);
    }
  }

  @Test
  public void classHierarchyResolverFindsExactCommonSuperClass() throws Exception {
    try (ClassHierarchyResolver resolver = new ClassHierarchyResolver(Map.of(), List.of(), runtimeClasspathJars())) {
      assertEquals("java/util/AbstractList", resolver.getCommonSuperClass("java/util/ArrayList", "java/util/Vector"));
      assertEquals("java/util/List", resolver.getCommonSuperClass("java/util/List", "java/util/ArrayList"));
      assertEquals("java/lang/Number", resolver.getCommonSuperClass("java/lang/Integer", "java/lang/Double"));
      assertEquals("java/lang/Object", resolver.getCommonSuperClass("java/lang/String", "java/lang/Integer"));
    }
  }

  private static byte[] sha256(Path path) throws Exception {
    MessageDigest md = MessageDigest.getInstance("SHA-256");
    md.update(Files.readAllBytes(path));
    return md.digest();
  }

  private static final class ChildFirstClassLoader extends URLClassLoader {
    ChildFirstClassLoader(URL[] urls, ClassLoader parent) {
      super(urls, parent);
    }

    @Override
    protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
      if (name.startsWith("com.intellij.build.classmerger.fixture.")) {
        synchronized (getClassLoadingLock(name)) {
          Class<?> c = findLoadedClass(name);
          if (c == null) {
            c = findClass(name);
          }
          if (resolve) resolveClass(c);
          return c;
        }
      }
      return super.loadClass(name, resolve);
    }
  }
}
