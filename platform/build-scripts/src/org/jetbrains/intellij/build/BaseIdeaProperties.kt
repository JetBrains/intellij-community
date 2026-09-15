// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build

import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.plus
import org.jetbrains.intellij.build.kotlin.KotlinPluginBuilder
import org.jetbrains.intellij.build.productLayout.DEFAULT_BUNDLED_PLUGINS
import java.nio.file.Path

/**
 * Default bundled plugins for all editions of IntelliJ IDEA.
 * See also [org.jetbrains.intellij.build.productLayout.DEFAULT_BUNDLED_PLUGINS].
 */
val IDEA_BUNDLED_PLUGINS: PersistentList<String> = DEFAULT_BUNDLED_PLUGINS + persistentListOf(
  JavaPluginLayout.MAIN_MODULE_NAME,
  JavaPluginLayout.BASIC_PLUGIN_MAIN_MODULE_NAME,
  "intellij.java.ide.customization",
  "intellij.copyright",
  "intellij.properties.plugin",
  "intellij.terminal",
  "intellij.textmate.plugin",
  "intellij.editorconfig.plugin",
  "intellij.configurationScript",
  "intellij.json.plugin",
  "intellij.yaml.plugin",
  "intellij.html.tools",
  "intellij.maven.plugin",
  "intellij.gradle.plugin",
  "intellij.android.gradle.declarative.lang.ide",
  "intellij.android.gradle.dsl",
  "intellij.gradle.java.plugin",
  "intellij.gradle.xdl",
  "intellij.vcs.git",
  "intellij.vcs.git.commit.modal",
  "intellij.vcs.github.plugin",
  "intellij.vcs.gitlab",
  "intellij.groovy.scripting",
  "intellij.groovy",
  "intellij.groovy.live.templates",
  "intellij.junit",
  "intellij.testng",
  "intellij.java.i18n",
  "intellij.java.byteCodeViewer",
  "intellij.java.coverage",
  "intellij.java.decompiler",
  "intellij.eclipse",
  "intellij.sh.plugin",
  "intellij.markdown.plugin",
  "intellij.mermaid",
  "intellij.mcpserver.plugin",
  "intellij.webp",
  "intellij.grazie",
  "intellij.featuresTrainer",
  TomlPluginLayout.MAIN_MODULE_NAME,
  TomlPluginLayout.BASIC_PLUGIN_MAIN_MODULE_NAME,
  KotlinPluginBuilder.MAIN_KOTLIN_PLUGIN_MODULE,
  KotlinPluginBuilder.BASIC_KOTLIN_PLUGIN_MODULE,
  "intellij.keymap.eclipse",
  "intellij.keymap.visualStudio",
  "intellij.keymap.netbeans",
  "intellij.performanceTesting",
  "intellij.compose.ide.plugin",
)

/**
 * The class file rule files of IntelliJ IDEA Community below [communityHome]: the rules of the platform and of the IDEA plugins.
 * The Bazel distributions of the IDEA products name the same files.
 */
fun ideaCommunityClassFileRules(communityHome: Path): List<Path> {
  return listOf(
    communityHome.resolve("build/class-file-rules/platform.json"),
    communityHome.resolve("build/class-file-rules/idea-community.json"),
  )
}

fun configurePropertiesForAllEditionsOfIntelliJIdea(properties: JetBrainsProductProperties) {
  properties.productLayout.compatiblePluginsToIgnore += JavaPluginLayout.ALL_MAIN_MODULE_NAMES
  properties.modulesToCompileTests += persistentListOf("intellij.platform.jps.build.tests")
}
