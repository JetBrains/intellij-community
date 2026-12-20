// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build

import com.intellij.openapi.util.JDOMUtil
import org.jetbrains.intellij.build.impl.PLATFORM_FIXED_JAR_MODULES
import org.jetbrains.intellij.build.impl.runHelpPluginTool
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.readText
import kotlin.io.path.writeText

class BuiltInHelpPluginTest {
  @Test
  fun `help plugin requires the platform build that supplies its extension`(@TempDir tmpDir: Path) {
    val descriptor = JDOMUtil.load(renderHelpPluginXml(tmpDir, "263.7307.150.1", "263.7307.150", "IntelliJ IDEA"))
    assertEquals("263.7307.150", descriptor.getChild("idea-version").getAttributeValue("since-build"))
    val extensions = descriptor.getChild("extensions")
    assertNull(extensions.getChild("applicationService"))
    assertEquals("com.jetbrains.builtInHelp.BuiltInHelpManager",
                 extensions.getChild("helpTargetProvider").getAttributeValue("implementation"))
    assertEquals(2, extensions.getChildren("httpRequestHandler").size)
  }

  @Test
  fun `help descriptor declares dependencies outside the bootstrap jars`(@TempDir tmpDir: Path) {
    val module = JDOMUtil.load(BuildPaths.COMMUNITY_ROOT.communityRoot.resolve("plugins/built-in-help/intellij.builtInHelp.iml"))
    val bootstrapModules = PLATFORM_FIXED_JAR_MODULES.values.flatten().toSet()
    val dependencies = module.getChildren("component").flatMap { it.getChildren("orderEntry") }
      .filter { it.getAttributeValue("type") == "module" && it.getAttributeValue("scope") !in setOf("TEST", "PROVIDED") }
      .map { it.getAttributeValue("module-name") }.toSet() - bootstrapModules
    val descriptor = JDOMUtil.load(renderHelpPluginXml(tmpDir, "263.7307.150.1", "263.7307.150", "IntelliJ IDEA"))
    val declared = descriptor.getChild("dependencies").getChildren("module").map { it.getAttributeValue("name") }.toSet()
    assertEquals(dependencies, declared)
  }

  @Test
  fun `bazel help plugin lib jars match module libraries of intellij builtInHelp`() {
    val helpPluginBzl = BuildPaths.COMMUNITY_ROOT.communityRoot.parent.resolve("build/ide_help_plugin.bzl")
    assumeTrue(Files.isRegularFile(helpPluginBzl), "Ultimate build/ide_help_plugin.bzl is absent in a community-only checkout")

    val module = JDOMUtil.load(BuildPaths.COMMUNITY_ROOT.communityRoot.resolve("plugins/built-in-help/intellij.builtInHelp.iml"))
    val expectedLabels = module.getChildren("component").flatMap { it.getChildren("orderEntry") }
      .filter { it.getAttributeValue("type") == "module-library" && it.getAttributeValue("scope") !in setOf("TEST", "PROVIDED") }
      .mapNotNull { it.getChild("library")?.getAttributeValue("name") }
      .map { "@lib//:built_in_help-$it" }
      .sorted()

    val block = Regex("""_HELP_PLUGIN_LIB_JARS\s*=\s*\[([^\]]*)]""").find(helpPluginBzl.readText())
      ?: error("_HELP_PLUGIN_LIB_JARS list not found in $helpPluginBzl")
    val actualLabels = Regex(""""([^"]+)"""").findAll(block.groupValues[1]).map { it.groupValues[1] }.sorted().toList()

    assertEquals(expectedLabels, actualLabels)
  }

  private fun renderHelpPluginXml(tmpDir: Path, version: String, buildNumber: String, productName: String): String {
    val mainClasses = Files.createDirectories(tmpDir.resolve("main"))
    mainClasses.resolve("Marker.class").writeText("x")
    val topicsDir = Files.createDirectories(tmpDir.resolve("topics"))
    topicsDir.resolve("app.js").writeText("console.log('help');")
    val searchDir = Files.createDirectories(tmpDir.resolve("search"))
    searchDir.resolve("rlist").writeText("_0.cfe\n")
    return runHelpPluginTool(
      tool = NativeBinaryDownloader.getDistTool("dist-installer"),
      productName = productName,
      buildNumber = buildNumber,
      pluginVersion = version,
      mainJar = mainClasses,
      topicsDir = topicsDir,
      searchDir = searchDir,
      out = tmpDir.resolve("IntelliJIDEAHelp.zip"),
    ).pluginXml
  }
}
