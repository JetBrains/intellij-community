// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.execution.junit;

import com.intellij.execution.CantRunException;
import com.intellij.execution.JUnitBundle;
import com.intellij.ide.plugins.cl.PluginAwareClassLoader;
import com.intellij.junit4.JUnit4IdeaTestRunner;
import com.intellij.openapi.application.ArchivedCompilationContextUtil;
import com.intellij.openapi.vfs.StandardFileSystems;
import com.intellij.openapi.vfs.VfsUtil;
import com.intellij.openapi.vfs.VirtualFileManager;
import com.intellij.rt.junit.JUnitStarter;
import com.intellij.util.PathUtil;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/**
 * Finds the jars of the IDE test runner that a JUnit launch adds to the class path.
 */
@ApiStatus.Internal
public final class JUnitRtJars {
  static final Map<String, String> RUNNER_VERSIONS = Map.of(
    JUnitStarter.JUNIT3_PARAMETER, "3",
    JUnitStarter.JUNIT4_PARAMETER, "4",
    JUnitStarter.JUNIT5_PARAMETER, "5",
    JUnitStarter.JUNIT6_PARAMETER, "6"
  );

  public static File getJUnitRtFile(@NotNull String runner) throws CantRunException {
    String version = RUNNER_VERSIONS.getOrDefault(runner, "5");
    File junit4Rt = getJUnitRtPath();
    if (version.equals("3") || version.equals("4")) {
      return junit4Rt;
    }

    // guess by module name, flat classloaders
    String junitCurrentModuleName = "intellij.junit.v" + version + ".rt";
    if (junit4Rt.isDirectory()) {
      return new File(junit4Rt.getParent(), junitCurrentModuleName);
    }
    else {
      var relevantJarsRoot = ArchivedCompilationContextUtil.getArchivedCompiledClassesLocation();
      Map<String, String> mapping = ArchivedCompilationContextUtil.getArchivedCompiledClassesMapping();
      if (relevantJarsRoot != null && junit4Rt.toPath().startsWith(relevantJarsRoot) && mapping != null) {
        String junitCurrentRt = mapping.get("production/" + junitCurrentModuleName);
        if (junitCurrentRt != null) {
          return new File(junitCurrentRt);
        }
      }
    }

    // production-like classloaders: the IDE does not load the runtime modules of JUnit 5 and 6, so it takes the JAR of a content module
    if (JUnitRtJars.class.getClassLoader() instanceof PluginAwareClassLoader pluginClassLoader) {
      Path pluginPath = pluginClassLoader.getPluginDescriptor().getPluginPath();
      if (pluginPath != null) {
        Path moduleJar = pluginPath.resolve("lib/modules/" + junitCurrentModuleName + ".jar");
        if (Files.isRegularFile(moduleJar)) {
          return moduleJar.toFile();
        }
      }
    }

    // fallback to idea test runner jar location, flat classloaders with JARs
    String junitCurrentIdeaTestRunnerClassName = "com.intellij.junit" + version + ".JUnit" + version + "IdeaTestRunner";
    Class<?> junitCurrentIdeaTestRunnerClass;
    try {
      junitCurrentIdeaTestRunnerClass = Class.forName(junitCurrentIdeaTestRunnerClassName, false, JUnitRtJars.class.getClassLoader());
    }
    catch (ClassNotFoundException e) {
      throw new CantRunException(JUnitBundle.message("dialog.message.failed.to.resolve.junit.rt.jar.class.0.not.found", junitCurrentIdeaTestRunnerClassName), e);
    }

    return new File(PathUtil.getJarPathForClass(junitCurrentIdeaTestRunnerClass));
  }

  public static File getJUnitRtPath() {
    String currentPath = PathUtil.getJarPathForClass(JUnitRtJars.class);
    String currentUrl = VfsUtil.getUrlForLibraryRoot(new File(currentPath));
    if (StandardFileSystems.FILE_PROTOCOL.equals(VirtualFileManager.extractProtocol(currentUrl))) {  // JPS compilation
      File rtDir = new File(new File(currentPath).getParentFile(), "intellij.junit.rt");
      if (rtDir.isDirectory()) {
        return rtDir;
      }
    }
    else if (StandardFileSystems.JAR_PROTOCOL.equals(VirtualFileManager.extractProtocol(currentUrl))) {  // Bazel compilation
      File rtJar = new File(new File(new File(currentPath).getParentFile().getParentFile().getParentFile(), "junit_rt"), "junit-rt.jar");
      if (rtJar.isFile()) {
        return rtJar;
      }
    }
    return new File(PathUtil.getJarPathForClass(JUnit4IdeaTestRunner.class));
  }
}
