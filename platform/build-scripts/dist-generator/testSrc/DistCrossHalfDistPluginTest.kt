// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.buildScripts.distGenerator

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** The `dist_plugin` call of a plugin in a package of its own, see [renderCrossHalfDistPlugin]. */
class DistCrossHalfDistPluginTest {
  private val labels = mapOf("intellij.x" to "@community//x", "intellij.x.a" to "@community//x/a", "intellij.x.b" to "//ultimate/b:b")

  private fun entry(
    contentModules: List<String> = listOf("intellij.x.b", "intellij.x.a", "intellij.x.a/sub"),
    descriptorInTestOutput: Boolean = false,
    versionSuffix: String = "",
    variant: String = "",
  ): PluginDescriptorEntry = PluginDescriptorEntry(
    mainModule = "intellij.x",
    variant = variant,
    moduleTarget = "@community//x:x",
    descriptor = "resources/META-INF/plugin.xml",
    descriptorInTestOutput = descriptorInTestOutput,
    refusedContentModules = emptyList(),
    separateJar = emptyList(),
    descriptors = emptyList(),
    includeDescriptors = emptyList(),
    libraryDescriptorRows = emptyList(),
    libraryDescriptors = emptyList(),
    markers = emptyList(),
    versionSuffix = versionSuffix,
    compatibleBuildRange = null,
    derivesOsArchStamps = false,
    embedsContentModules = true,
    exactVersion = false,
    retainProductDescriptor = false,
    directoryName = null,
    contentModules = contentModules.map { DeclaredContentModule(it, true, null) },
    modeRefusedContentModules = mapOf("frontend" to listOf("intellij.x.a", "intellij.x.a/sub")),
    modeIncompatibilities = mapOf("frontend" to { module -> module != "intellij.x" }),
  )

  private fun packaging(jars: Map<String, List<String>>, reusedModules: List<String>): DistSimplePackaging = DistSimplePackaging(
    mainModule = "intellij.x",
    pluginDirectory = derivedPluginDirectoryName("intellij.x"),
    jars = jars,
    moduleJarPaths = emptyMap(),
    reusedModules = reusedModules,
    crossHalf = true,
    contentModuleJarLabels = emptyMap(),
    classpathJars = emptyList(),
    files = emptyMap(),
    filePrefixes = emptyMap(),
    executables = emptyList(),
    treeFiles = emptyList(),
    testModules = emptyList(),
  )

  private fun render(
    entries: List<PluginDescriptorEntry>,
    packaging: DistSimplePackaging? = null,
    jarLabel: (String) -> String? = { "${labels.getValue(it)}_jar" },
  ): String? = renderCrossHalfDistPlugin(
    entries = entries,
    packaging = packaging,
    planLabel = { it },
    conventionalLabel = { null },
    moduleLabel = labels::get,
    contentModuleJarLabel = jarLabel,
  )

  @Test
  fun `the call keeps the order of the content modules and states only the refusals that the leaf cannot compute`() {
    assertThat(render(listOf(entry()))).isEqualTo("""
      dist_plugin(
          content_modules = {
              "intellij.x.b": "//ultimate/b:b",
              "intellij.x.a": "@community//x/a",
          },
          descriptor = "@community//x:resources/META-INF/plugin.xml",
          main_module = "intellij.x",
          mode_refused_content_modules = {
              "frontend": ["intellij.x.a/sub"],
          },
          module_labels = {
              "intellij.x": "@community//x",
          },
          required_content_modules = [
              "intellij.x.b",
          ],
          stamp_class_modes = [
              "frontend",
          ],
      )

    """.trimIndent())
  }

  @Test
  fun `the jars keep the classpath order, and a jar label in another package is stated`() {
    val call = render(
      listOf(entry()),
      packaging(jars = linkedMapOf("lib/z.jar" to listOf("intellij.x"), "lib/a.jar" to listOf("intellij.x.a")), reusedModules = listOf("intellij.x.b")),
    )!!

    assertThat(call.indexOf("lib/z.jar")).isGreaterThan(0).isLessThan(call.indexOf("lib/a.jar"))
    assertThat(call).contains("        \"intellij.x.b\": \"//ultimate/b:b_jar\",\n")
  }

  @Test
  fun `a plugin that the macro cannot state gets no call`() {
    assertThat(render(listOf(entry(descriptorInTestOutput = true)))).isNull()
    assertThat(render(listOf(entry(contentModules = listOf("intellij.unknown"))))).isNull()
    // Two variants with another fact than the variant.
    assertThat(render(listOf(entry(variant = "linux"), entry(variant = "windows", versionSuffix = "-w")))).isNull()
    // The packaging must reuse the jar of each content module that no jar merges.
    assertThat(render(listOf(entry()), packaging(jars = mapOf("lib/x.jar" to listOf("intellij.x")), reusedModules = listOf("intellij.x.b")))).isNull()
  }
}
