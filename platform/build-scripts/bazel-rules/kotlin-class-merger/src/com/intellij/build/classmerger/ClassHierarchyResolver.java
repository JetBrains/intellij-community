// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.build.classmerger;

import org.jetbrains.org.objectweb.asm.ClassReader;
import org.jetbrains.org.objectweb.asm.Opcodes;
import org.jetbrains.org.objectweb.asm.tree.ClassNode;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Resolves JVM class and interface hierarchies across the target JAR, compile classpath JARs, and the JDK
 * so ASM {@code COMPUTE_FRAMES} produces exact stack-map frames.
 *
 * <p>If a transitive runtime-only type is absent from the compile classpath (ijars), resolution falls back to
 * {@code java/lang/Object} rather than aborting the build; I/O failures while reading an existing JAR are rethrown.
 * Instances are single-threaded and scoped to one {@link KotlinHorizontalClassMerger#processJar} call.
 */
final class ClassHierarchyResolver implements Closeable {
  private static final String OBJECT = "java/lang/Object";

  private record TypeInfo(String superName, List<String> interfaces, boolean isInterface) {}

  private static final TypeInfo MISSING = new TypeInfo(null, List.of(), false);

  private final Map<String, TypeInfo> cache = new HashMap<>();
  private final Map<String, ZipFile> entryToJar = new HashMap<>();
  private final List<ZipFile> openJars = new ArrayList<>();
  private final ClassLoader platformLoader = ClassLoader.getPlatformClassLoader();
  private final ClassLoader systemLoader = ClassLoader.getSystemClassLoader();

  ClassHierarchyResolver(
    Map<String, ClassNode> targetClasses,
    List<ClassNode> generatedClasses,
    List<Path> classpathJars
  ) throws IOException {
    cache.put(OBJECT, new TypeInfo(null, List.of(), false));
    for (ClassNode cn : targetClasses.values()) {
      cache.put(cn.name, toTypeInfo(cn));
    }
    for (ClassNode cn : generatedClasses) {
      cache.put(cn.name, toTypeInfo(cn));
    }
    for (Path jarPath : classpathJars) {
      if (!Files.isRegularFile(jarPath)) continue;
      ZipFile zf = new ZipFile(jarPath.toFile());
      openJars.add(zf);
      Enumeration<? extends ZipEntry> entries = zf.entries();
      while (entries.hasMoreElements()) {
        ZipEntry ze = entries.nextElement();
        String name = ze.getName();
        if (!ze.isDirectory() && name.endsWith(".class")
            && !name.equals("module-info.class") && !name.startsWith("META-INF/versions/")) {
          String internalName = name.substring(0, name.length() - 6);
          entryToJar.putIfAbsent(internalName, zf);
        }
      }
    }
  }

  private static TypeInfo toTypeInfo(ClassNode cn) {
    List<String> ifaces = cn.interfaces == null ? List.of() : List.copyOf(cn.interfaces);
    return new TypeInfo(cn.superName, ifaces, (cn.access & Opcodes.ACC_INTERFACE) != 0);
  }

  String getCommonSuperClass(String type1, String type2) {
    if (type1.equals(type2)) return type1;
    if (OBJECT.equals(type1) || OBJECT.equals(type2)) return OBJECT;
    if (isAssignableFrom(type1, type2)) return type1;
    if (isAssignableFrom(type2, type1)) return type2;

    TypeInfo info1 = resolve(type1);
    TypeInfo info2 = resolve(type2);
    if (info1 == MISSING || info2 == MISSING || info1.isInterface || info2.isInterface) {
      return OBJECT;
    }

    Set<String> ancestors1 = new HashSet<>();
    String cur = type1;
    while (cur != null && ancestors1.add(cur)) {
      TypeInfo ti = resolve(cur);
      cur = (ti == MISSING) ? null : ti.superName;
    }
    Set<String> visited2 = new HashSet<>();
    cur = type2;
    while (cur != null && visited2.add(cur)) {
      if (ancestors1.contains(cur)) return cur;
      TypeInfo ti = resolve(cur);
      cur = (ti == MISSING) ? null : ti.superName;
    }
    return OBJECT;
  }

  boolean isInterface(String internalName) {
    TypeInfo ti = resolve(internalName);
    return ti != MISSING && ti.isInterface;
  }

  String getSuperName(String internalName) {
    TypeInfo ti = resolve(internalName);
    return ti == MISSING ? null : ti.superName;
  }

  boolean isAssignableFrom(String superType, String subType) {
    if (superType.equals(subType) || OBJECT.equals(superType)) return true;
    Deque<String> stack = new ArrayDeque<>();
    Set<String> visited = new HashSet<>();
    stack.push(subType);
    visited.add(subType);
    while (!stack.isEmpty()) {
      String cur = stack.pop();
      TypeInfo ti = resolve(cur);
      if (ti == MISSING) continue;
      if (ti.superName != null) {
        if (superType.equals(ti.superName)) return true;
        if (visited.add(ti.superName)) stack.push(ti.superName);
      }
      for (String iface : ti.interfaces) {
        if (superType.equals(iface)) return true;
        if (visited.add(iface)) stack.push(iface);
      }
    }
    return false;
  }

  private TypeInfo resolve(String internalName) {
    TypeInfo cached = cache.get(internalName);
    if (cached != null) return cached;

    TypeInfo loaded = loadFromClasspathJar(internalName);
    if (loaded == null) {
      loaded = loadFromJdk(internalName);
    }
    TypeInfo result = loaded != null ? loaded : MISSING;
    cache.put(internalName, result);
    return result;
  }

  private TypeInfo loadFromClasspathJar(String internalName) {
    ZipFile zf = entryToJar.get(internalName);
    if (zf == null) return null;
    ZipEntry ze = zf.getEntry(internalName + ".class");
    if (ze == null) return null;
    try (InputStream is = zf.getInputStream(ze)) {
      return parseHeader(is.readAllBytes());
    }
    catch (IOException e) {
      throw new UncheckedIOException("Failed to read class header for " + internalName + " from " + zf.getName(), e);
    }
  }

  private TypeInfo loadFromJdk(String internalName) {
    String resource = internalName + ".class";
    try (InputStream is = openJdkResource(resource)) {
      if (is == null) return null;
      return parseHeader(is.readAllBytes());
    }
    catch (IOException e) {
      throw new UncheckedIOException("Failed to read JDK class header for " + internalName, e);
    }
  }

  private InputStream openJdkResource(String resource) {
    InputStream is = platformLoader.getResourceAsStream(resource);
    if (is != null) return is;
    return systemLoader != null ? systemLoader.getResourceAsStream(resource) : null;
  }

  private static TypeInfo parseHeader(byte[] bytes) {
    ClassReader cr = new ClassReader(bytes);
    String[] ifaces = cr.getInterfaces();
    List<String> ifaceList = ifaces == null || ifaces.length == 0 ? Collections.emptyList() : List.of(ifaces);
    return new TypeInfo(cr.getSuperName(), ifaceList, (cr.getAccess() & Opcodes.ACC_INTERFACE) != 0);
  }

  @Override
  public void close() throws IOException {
    IOException first = null;
    for (ZipFile zf : openJars) {
      try {
        zf.close();
      }
      catch (IOException e) {
        if (first == null) first = e;
      }
    }
    openJars.clear();
    entryToJar.clear();
    if (first != null) throw first;
  }
}
