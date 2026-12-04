// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build

import com.intellij.openapi.util.io.NioFiles
import org.jetbrains.intellij.build.impl.BaseLayout
import org.jetbrains.intellij.build.impl.JarPackager
import org.jetbrains.intellij.build.impl.LibraryPackMode
import org.jetbrains.intellij.build.impl.ModuleItem
import org.jetbrains.intellij.build.impl.ModuleOutputPatcher
import org.jetbrains.intellij.build.impl.PlatformLayout
import org.jetbrains.intellij.build.impl.buildJar
import org.jetbrains.intellij.build.io.zipWithCompression
import java.nio.file.Files
import java.nio.file.Path

/**
 * Creates JARs containing classes required to run the external build for IDEA project without IDE.
 */
fun buildCommunityStandaloneJpsBuilder(
  targetDir: Path,
  context: BuildContext,
  dryRun: Boolean = false,
  layoutCustomizer: ((BaseLayout) -> Unit) = {},
) {
  val layout = PlatformLayout()

  layout.withModules(sequenceOf(
    "intellij.platform.util",
    "intellij.platform.util.multiplatform",
    "intellij.platform.util.classLoader",
    "intellij.platform.util.base",
    "intellij.platform.util.base.multiplatform",
    "intellij.platform.util.xmlDom",
    "intellij.platform.util.jdom",
    "intellij.platform.tracing.rt",
    "intellij.platform.util.diff",
    "intellij.platform.util.rt.java8",
    "intellij.platform.util.trove",
    "intellij.platform.util.nanoxml",
    "intellij.libraries.hash4j",
    "intellij.libraries.caffeine",
    "intellij.libraries.gson",
    "intellij.libraries.fastutil",
    "intellij.libraries.commons.lang3",
    "intellij.libraries.commons.logging",
    "intellij.libraries.commons.codec",
    "intellij.libraries.aalto.xml",
    "intellij.libraries.lz4",
    "intellij.libraries.http.client",
    "intellij.libraries.cli.parser",
    "intellij.libraries.asm",
    "intellij.libraries.jgoodies.forms",
    "intellij.libraries.oro.matcher",
    "intellij.libraries.plexus.utils",
    "intellij.libraries.protobuf",
    "intellij.libraries.netty.buffer",
    "intellij.libraries.netty.codec.http",
    "intellij.libraries.maven.resolver.provider",
  ).map { ModuleItem(moduleName = it, relativeOutputFile = "util.jar", reason = null) })

  layout.withModule("intellij.platform.util.rt", "util_rt.jar")
  layout.withModule("intellij.platform.jps.build.launcher", "jps-launcher.jar")

  layout.withModule("intellij.platform.runtime.repository", "platform-runtime-repository.jar")
  layout.withModules(sequenceOf(
    "intellij.platform.jps.model",
    "intellij.platform.jps.model.impl",
    "intellij.platform.jps.model.serialization",
  ).map { ModuleItem(moduleName = it, relativeOutputFile = "jps-model.jar", reason = null) })

  layout.withModules(sequenceOf(
    "intellij.java.guiForms.rt",
    "intellij.java.guiForms.compiler",
    "intellij.java.compiler.instrumentationUtil",
    "intellij.java.compiler.instrumentationUtil.java8",
    "intellij.java.compiler.externalJavac",
    "intellij.platform.jps.build",
    "intellij.platform.jps.build.dependencyGraph",
    "intellij.tools.jps.build.standalone",
  ).map { ModuleItem(moduleName = it, relativeOutputFile = "jps-builders.jar", reason = null) })

  layout.withModule("intellij.java.rt", "idea_rt.jar")
  layout.withModule("intellij.platform.jps.build.javac.rt", "jps-builders-6.jar")
  layout.withModuleLibrary("netty-codec-protobuf", "intellij.libraries.netty.codec.protobuf", "")
  layout.withModuleLibrary("jetbrains-annotations", "intellij.libraries.jetbrains.annotations", "")
  layout.withModuleLibrary("zstd-jni", "intellij.libraries.zstd.jni", "")
  layout.withModuleLibrary("jps-javac-extension", "intellij.libraries.jps.javac.extension", "")
  layout.withModuleLibrary("kotlin-metadata", "intellij.libraries.kotlin.metadata", "")
  layout.withModuleLibrary("kotlinx-coroutines-core", "intellij.libraries.kotlinx.coroutines.core", "")

  // layout of groovy jars must be consistent with GroovyBuilder.getGroovyRtRoots method
  layout.withModule("intellij.libraries.groovy", "groovy.jar")
  layout.withModule("intellij.groovy.jps", "intellij.groovy.jps.jar")
  layout.withModule("intellij.groovy.rt", "intellij.groovy.rt.jar")
  layout.withModule("intellij.groovy.rt.classLoader", "intellij.groovy.rt.classLoader.jar")
  layout.withModule("intellij.groovy.constants.rt", "intellij.groovy.constants.rt.jar")
  layout.withModule("intellij.java.guiForms.jps", "intellij.java.guiForms.jps.jar")

  layout.withModule("intellij.maven.jps", "maven-jps.jar")
  layout.withModule("intellij.java.aetherDependencyResolver", "aether-dependency-resolver.jar")
  layout.withModule("intellij.gradle.jps", "intellij.gradle.jps.jar")

  layout.withModule("intellij.eclipse.jps", "intellij.eclipse.jps.jar")
  layout.withModule("intellij.eclipse.common", "intellij.eclipse.common.jar")
  layout.withModule("intellij.devkit.jps", "intellij.devkit.jps.jar")
  layout.withModule("intellij.java.langInjection.jps", "java-langInjection-jps.jar")

  layout.withModule("intellij.space.java.jps", "intellij.space.java.jps.jar")

  for (it in listOf(
    "Log4J",
    "slf4j-api",
    "kotlin-stdlib",
  )) {
    layout.withProjectLibrary(it, LibraryPackMode.STANDALONE_MERGED)
  }

  layout.withModuleLibrary("ecj", "intellij.java.libraries.eclipse", "eclipse.jar")

  layout.withModule("intellij.ant.jps", "intellij.ant.jps.jar")

  layoutCustomizer(layout)

  val buildNumber = context.fullBuildNumber

  Files.createDirectories(targetDir)
  val tempDir = Files.createTempDirectory(targetDir, "jps-standalone-community-")
  try {
    JarPackager.pack(
      includedModules = layout.includedModules,
      outputDir = tempDir,
      isCodesignEnabled = false,
      layout = layout,
      platformLayout = null,
      moduleOutputPatcher = ModuleOutputPatcher(),
      dryRun = dryRun,
      context = context,
    )

    val targetFile = targetDir.resolve("standalone-jps-$buildNumber.zip")
    buildJar(
      targetFile = tempDir.resolve("jps-build-test-$buildNumber.jar"),
      moduleNames = listOf(
        "intellij.platform.jps.build",
        "intellij.platform.jps.model.tests",
        "intellij.platform.jps.model.serialization.tests"
      ),
      context = context,
    )
    zipWithCompression(targetFile = targetFile, dirs = mapOf(tempDir to ""))

    context.notifyArtifactBuilt(targetFile)
  }
  finally {
    NioFiles.deleteRecursively(tempDir)
  }
}
