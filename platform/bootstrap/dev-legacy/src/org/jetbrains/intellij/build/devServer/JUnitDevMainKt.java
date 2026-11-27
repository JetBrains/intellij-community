// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build.devServer;

import com.intellij.util.lang.PathClassLoader;
import com.intellij.util.lang.UrlClassLoader;
import org.jetbrains.annotations.ApiStatus;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.AbstractMap.SimpleImmutableEntry;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;

// in java - don't use kotlin to avoid loading non-JDK classes
@ApiStatus.Internal
public final class JUnitDevMainKt {
  private static final String PATH_SEPARATOR = System.getProperty("path.separator");

  @SuppressWarnings("UseOfSystemOutOrSystemErr")
  public static void main(String[] rawArgs) throws Throwable {
    long start = System.currentTimeMillis();

    MethodHandles.Lookup lookup = MethodHandles.lookup();

    if (!(JUnitDevMainKt.class.getClassLoader() instanceof PathClassLoader classLoader)) {
      System.err.println("********************************************************************************************");
      System.err.println("* The current class loader is not a com.intellij.util.lang.PathClassLoader.                *");
      System.err.println("* This may mean that the \"Plugin DevKit\" IntelliJ IDEA plugin is outdated or absent.     *");
      System.err.println("* Please make sure you have the latest version of the Plugin DevKit installed and enabled. *");
      System.err.println("********************************************************************************************");
      return;
    }

    String jUnitStarterModule = findJUnitStarter();

    System.setProperty("idea.vendor.name", "JetBrains");
    System.setProperty("idea.use.dev.build.server", "true");
    System.setProperty("idea.build.pack.test.source.enabled", "true");
    setBazelTestDirs();
    // idea.platform.prefix should be set
    if (System.getProperty("idea.platform.prefix") == null) {
      System.err.println("'idea.platform.prefix' is not set");
      System.exit(1);
    }

    // idea.dev.build.test.entry.point.module should be set
    if (System.getProperty("idea.dev.build.test.entry.point.module") == null) {
      System.err.println("'idea.dev.build.test.entry.point.module' is not set");
      System.exit(1);
    }
    // idea.dev.build.test.entry.point.class should be set
    if (jUnitStarterModule != null) {  // IDE
      System.setProperty("idea.dev.build.test.entry.point.class", "com.intellij.rt.junit.JUnitStarter");
    }
    else if (System.getProperty("idea.dev.build.test.entry.point.class") == null) {
      System.err.println("'idea.dev.build.test.entry.point.class' is not set");
      System.exit(1);
    }
    if (jUnitStarterModule != null) {
      // the JUnit runner of the IDE calls intellij.java.rt, so the test run takes both from the IDE
      String ideJavaRuntime = findIdeJavaRuntime();
      String runnerFiles = ideJavaRuntime == null ? jUnitStarterModule : jUnitStarterModule + PATH_SEPARATOR + ideJavaRuntime;
      System.setProperty("idea.dev.build.test.additional.modules", runnerFiles);
    }

    // additional.modules should be set
    if (System.getProperty("additional.modules") == null) {
      System.err.println("'additional.modules' is not set");
      System.exit(1);
    }

    // separate method to not retain local variables like implClass
    if (!build(lookup, classLoader)) {
      // Unable to build the classpath: terminate.
      System.exit(1);
    }

    System.out.println("build completed in " + (System.currentTimeMillis() - start) + "ms");

    Class<?> mainClass = classLoader.loadClass("com.intellij.idea.TestMain");
    //noinspection ConfusingArgumentToVarargsMethod
    lookup.findStatic(mainClass, "main", MethodType.methodType(void.class, String[].class)).invokeExact(rawArgs);
  }

  private static boolean build(MethodHandles.Lookup lookup, PathClassLoader classLoader) throws Throwable {
    // do not use classLoader as a parent - make sure that we don't make the initial classloader dirty
    // (say, do not load kotlin coroutine classes)
    PathClassLoader buildClassLoader = new PathClassLoader(UrlClassLoader.buildAsSystemClassLoader(classLoader.getFiles())
                                                             .parent(ClassLoader.getPlatformClassLoader()));
    Class<?> implClass = buildClassLoader.loadClass("org.jetbrains.intellij.build.devServer.DevMainImpl");

    // a ServiceLoader lookup in the build must find the providers of the build class loader
    Thread thread = Thread.currentThread();
    ClassLoader contextClassLoader = thread.getContextClassLoader();
    thread.setContextClassLoader(buildClassLoader);
    Collection<Path> newClassPath;
    try {
      @SuppressWarnings("unchecked")
      SimpleImmutableEntry<String, Collection<Path>> result = (SimpleImmutableEntry<String, Collection<Path>>)
        lookup.findStatic(implClass, "buildDevMain", MethodType.methodType(SimpleImmutableEntry.class)).invokeExact();
      newClassPath = result.getValue();
    }
    finally {
      thread.setContextClassLoader(contextClassLoader);
    }

    classLoader.reset(newClassPath);
    return true;
  }

  /**
   * Under `bazel test`, puts the config and system dirs into `TEST_TMPDIR`, as `BazelTestRun` does for a flat classpath.
   * The product reads them before the test runner starts. A value that the caller set stays.
   */
  private static void setBazelTestDirs() {
    String testTmpDir = System.getenv("TEST_TMPDIR");
    if (testTmpDir == null || testTmpDir.isBlank()) {
      return;
    }

    Path tempDir = Path.of(testTmpDir).toAbsolutePath();
    if (System.getProperty("idea.config.path") == null) {
      System.setProperty("idea.config.path", tempDir.resolve("config").toString());
    }
    if (System.getProperty("idea.system.path") == null) {
      System.setProperty("idea.system.path", tempDir.resolve("system").toString());
    }
  }

  /**
   * Returns the {@code intellij.java.rt} entry that the IDE puts on the classpath of the run.
   * An older installed IDE names the JAR {@code idea_rt.jar}, and an IDE from sources gives the module output.
   */
  private static String findIdeJavaRuntime() {
    List<Path> testEntryPointClasspath = getTestEntryPointClasspath();
    if (testEntryPointClasspath == null) {
      return null;
    }
    for (Path path : testEntryPointClasspath) {
      if (hasFileName(path, "idea_rt.jar") || hasFileName(path, "intellij.java.rt.jar") || hasFileName(path, "intellij.java.rt")) {
        return path.toString();
      }
    }
    return null;
  }

  private static List<Path> getTestEntryPointClasspath() {
    String testEntryPointClasspath = System.getProperty("idea.dev.build.test.entry.point.classpath");
    if (testEntryPointClasspath == null) {
      return null;
    }
    List<Path> result = new ArrayList<>();
    for (String entry : testEntryPointClasspath.split(PATH_SEPARATOR)) {
      try {
        result.add(Path.of(entry));
      }
      catch (InvalidPathException ignored) {
        // the entry names no file, so it matches no runtime jar
      }
    }
    return result;
  }

  private static boolean hasFileName(Path path, String fileName) {
    Path name = path.getFileName();
    return name != null && name.toString().equals(fileName);
  }

  private static String findJUnitStarter() {
    List<Path> testEntryPointClasspath = getTestEntryPointClasspath();
    if (testEntryPointClasspath == null) {
      return null;
    }

    String result = null;

    List<String> versions = Arrays.asList("", "5", "6");
    for (String version : versions) {
      String junitRtJar = "junit" + version + "-rt.jar";
      String junitRtPackage = "intellij.junit" + (version.isEmpty() ? "" : ".v" + version) + ".rt";
      for (Path path : testEntryPointClasspath) {
        if (hasFileName(path, junitRtJar) || hasFileName(path, junitRtPackage) || hasFileName(path, junitRtPackage + ".jar")) {
          result = result == null ? path.toString() : result + PATH_SEPARATOR + path;
          break;
        }
      }
    }

    return result;
  }
}
