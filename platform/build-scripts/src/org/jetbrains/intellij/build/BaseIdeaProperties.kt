// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build

import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.plus
import org.jetbrains.intellij.build.kotlin.KotlinPluginBuilder
import org.jetbrains.intellij.build.productLayout.DEFAULT_BUNDLED_PLUGINS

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
  "intellij.keymap.eclipse",
  "intellij.keymap.visualStudio",
  "intellij.keymap.netbeans",
  "intellij.performanceTesting",
  "intellij.compose.ide.plugin",
)

val CE_CLASS_VERSIONS: Map<String, String> = mapOf(
  "" to "25",
  "plugins/java/lib/idea_rt.jar" to "1.8",
  "lib/forms_rt.jar" to "1.8",
  "lib/intellij.libraries.jetbrains.annotations.jar" to "1.8",
  "lib/util_rt.jar" to "1.8",
  "lib/util-8.jar" to "1.8",
  "lib/external-system-rt.jar" to "1.8",
  "plugins/java-coverage/lib/intellij.java.coverage.rt.jar" to "1.8",
  "plugins/java-coverage/lib/modules/intellij.java.coverage.rt.junit.jar" to "1.8",
  "plugins/java-coverage/lib/modules/intellij.java.coverage.rt.testng.jar" to "1.8",
  "plugins/junit/lib/intellij.junit.rt.jar" to "1.8",
  "plugins/junit/lib/modules/intellij.junit.v5.rt.jar" to "1.8",
  "plugins/gradle/lib/intellij.gradle.toolingExtension.jar" to "1.8",
  "plugins/gradle/lib/intellij.gradle.toolingExtension.impl.jar" to "1.8",
  "plugins/gradle/lib/intellij.gradle.java.testRepeat.rt.jar" to "1.8",
  "plugins/maven/lib/maven-server.jar" to "1.8",
  "plugins/maven/lib/intellij.maven.server3/maven3-server-common.jar" to "1.8",
  "plugins/maven/lib/intellij.maven.server3/maven3-server.jar" to "1.8",
  "plugins/maven/lib/artifact-resolver-m31.jar" to "1.8",
  "plugins/java/lib/sa-jdwp" to "",  // ignored
  "plugins/groovy/lib/intellij.groovy.rt.jar" to "1.8",
  "plugins/groovy/lib/intellij.groovy.constants.rt.jar" to "1.8",
)

fun configurePropertiesForAllEditionsOfIntelliJIdea(properties: JetBrainsProductProperties) {
  properties.productLayout.compatiblePluginsToIgnore += JavaPluginLayout.ALL_MAIN_MODULE_NAMES
  properties.modulesToCompileTests += persistentListOf("intellij.platform.jps.build.tests")
}
