// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.buildScripts.testFramework.pluginModel

/**
 * List of compile-only dependencies in intellij-community project that should be ignored by [PluginDependenciesValidator], see
 * [PluginDependenciesValidationOptions.compileOnlyDependencies].
 */
val compileOnlyDependenciesInCommunity: List<Pair<String, String>> = listOf(
  "*" to "intellij.platform.multiplatformSupport", // references are replaced by expects-compiler-plugin
  "*" to "fleet.util.multiplatform", // references are replaced by expects-compiler-plugin
  "*" to "intellij.platform.compose.compilerPlugin", // dependency is needed for compose compiler plugin
  "*" to "intellij.libraries.kotlinc.kotlinx.serialization.compiler.plugin", // dependency is needed for serialization compiler plugin
  "intellij.kotlin.jvm.debugger.coroutines" to "intellij.java.rt", // module is used to compile debugger helper classes for external processes
  "intellij.groovy.jps" to "intellij.java.libraries.eclipse", // the JPS build process gets ecj from EclipseCompilerTool.findEcjJarFile
  "intellij.platform.util" to "intellij.platform.util.troveCompileOnly", //used only for compilation of deprecated FileUtil.FILE_HASHING_STRATEGY left for compatibility
  "intellij.gradle" to "intellij.libraries.groovy", // the embedded module gets Groovy from the 'groovy' module library of intellij.gradle.plugin
  "intellij.gradle.toolingExtension.impl" to "intellij.libraries.groovy", // the embedded module gets Groovy from the 'groovy' module library of intellij.gradle.plugin
  "intellij.platform.buildScripts.downloader" to "intellij.libraries.zstd.jni", //zstd-jni is a private library of the Big Data Tools plugin and must not be packed into the platform, see IJPL-125; the library is needed at runtime, so the published Maven artifact declares it anyway, see COMPILE_ONLY_DEPENDENCIES_TO_PUBLISH in MavenArtifactsBuilder
)