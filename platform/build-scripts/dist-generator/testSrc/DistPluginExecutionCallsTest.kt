// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.buildScripts.distGenerator

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

class DistPluginExecutionCallsTest {
  private val mainModule = "intellij.sample"
  private val platforms = listOf("darwin_aarch64", "linux_x64")

  /** The macro reads the folded plan file when the call states no `platform_plans`, so a fold without a slot states neither. */
  @Test
  fun `a folded plan without a slot states neither platform_values nor platform_plans`() {
    val text = renderDistPluginExecutionCalls(mainModule, platforms.map { variant(it, folded = true) })

    assertThat(text).isEqualTo(
      """
      dist_complex_plugin(
          descriptor = "//plugins/sample:descriptor_{platform}",
          main_module = "intellij.sample",
          platforms = [
              "darwin_aarch64",
              "linux_x64",
          ],
      )
      """.trimIndent() + "\n"
    )
  }

  @Test
  fun `a folded plan with a slot states the slot value of each platform`() {
    val variants = platforms.map { variant(it, folded = true, values = mapOf("destination" to "lib/$it")) }

    val text = renderDistPluginExecutionCalls(mainModule, variants)

    assertThat(text).isEqualTo(
      """
      dist_complex_plugin(
          descriptor = "//plugins/sample:descriptor_{platform}",
          main_module = "intellij.sample",
          platform_values = {
              "darwin_aarch64": {
                  "destination": "lib/darwin_aarch64",
              },
              "linux_x64": {
                  "destination": "lib/linux_x64",
              },
          },
          platforms = [
              "darwin_aarch64",
              "linux_x64",
          ],
      )
      """.trimIndent() + "\n"
    )
  }

  /** A refused fold keeps a plan file per platform. `platform_plans` tells the macro to derive those file names. */
  @Test
  fun `a refused fold states platform_plans and keeps the platforms`() {
    val text = renderDistPluginExecutionCalls(mainModule, platforms.map { variant(it, folded = false) })

    assertThat(text).isEqualTo(
      """
      dist_complex_plugin(
          descriptor = "//plugins/sample:descriptor_{platform}",
          main_module = "intellij.sample",
          platform_plans = True,
          platforms = [
              "darwin_aarch64",
              "linux_x64",
          ],
      )
      """.trimIndent() + "\n"
    )
  }

  @Test
  fun `a neutral chain states neither platforms nor platform_values nor platform_plans`() {
    val text = renderDistPluginExecutionCalls(mainModule, listOf(variant(platform = null, folded = false)))

    assertThat(text).isEqualTo(
      """
      dist_complex_plugin(
          descriptor = "//plugins/sample:descriptor",
          main_module = "intellij.sample",
      )
      """.trimIndent() + "\n"
    )
  }

  /** The executable patterns of each platform take no part in the fold, so two chains that differ in them stay one call. */
  @Test
  fun `a call states the executable patterns of each platform that has some`() {
    val variants = listOf(
      variant("darwin_aarch64", folded = true, executables = listOf("bin/mac/tool", "bin/*.sh")),
      variant("linux_x64", folded = true),
    )

    val text = renderDistPluginExecutionCalls(mainModule, variants)

    assertThat(text).isEqualTo(
      """
      dist_complex_plugin(
          descriptor = "//plugins/sample:descriptor_{platform}",
          executables = {
              "darwin_aarch64": [
                  "bin/mac/tool",
                  "bin/*.sh",
              ],
          },
          main_module = "intellij.sample",
          platforms = [
              "darwin_aarch64",
              "linux_x64",
          ],
      )
      """.trimIndent() + "\n"
    )
  }

  @Test
  fun `a neutral chain states its executable patterns as a list`() {
    val text = renderDistPluginExecutionCalls(mainModule, listOf(variant(platform = null, folded = false, executables = listOf("bin/tool"))))

    assertThat(text).isEqualTo(
      """
      dist_complex_plugin(
          descriptor = "//plugins/sample:descriptor",
          executables = ["bin/tool"],
          main_module = "intellij.sample",
      )
      """.trimIndent() + "\n"
    )
  }

  /** A partial fold leaves a platform with a plan file of its own, so its chain gets a call with `platform_plans`. */
  @Test
  fun `the folded chains share one call and a chain outside the fold keeps its own`() {
    val variants = listOf(
      variant("darwin_aarch64", folded = true, values = mapOf("destination" to "lib/darwin_aarch64")),
      variant("linux_x64", folded = true, values = mapOf("destination" to "lib/linux_x64")),
      variant("windows_x64", folded = false),
    )

    val text = renderDistPluginExecutionCalls(mainModule, variants)

    assertThat(text).isEqualTo(
      """
      dist_complex_plugin(
          descriptor = "//plugins/sample:descriptor_{platform}",
          main_module = "intellij.sample",
          platform_values = {
              "darwin_aarch64": {
                  "destination": "lib/darwin_aarch64",
              },
              "linux_x64": {
                  "destination": "lib/linux_x64",
              },
          },
          platforms = [
              "darwin_aarch64",
              "linux_x64",
          ],
      )

      dist_complex_plugin(
          descriptor = "//plugins/sample:descriptor_{platform}",
          main_module = "intellij.sample",
          platform_plans = True,
          platforms = ["windows_x64"],
      )
      """.trimIndent() + "\n"
    )
  }

  @Test
  fun `a call states direct plain-copy files per platform without splitting the call`() {
    val variants = listOf(
      variant("darwin_aarch64", folded = true, files = mapOf("native/darwin-aarch64/tool" to "//native:darwin_tool")),
      variant("windows_x64", folded = true, files = mapOf("native/windows-x64/tool.exe" to "//native:win_tool", "native/linux-x64/agent" to "//native:linux_agent")),
    )

    val text = renderDistPluginExecutionCalls(mainModule, variants)

    assertThat(text).isEqualTo(
      """
      dist_complex_plugin(
          descriptor = "//plugins/sample:descriptor_{platform}",
          files = {
              "darwin_aarch64": {
                  "native/darwin-aarch64/tool": "//native:darwin_tool",
              },
              "windows_x64": {
                  "native/linux-x64/agent": "//native:linux_agent",
                  "native/windows-x64/tool.exe": "//native:win_tool",
              },
          },
          main_module = "intellij.sample",
          platforms = [
              "darwin_aarch64",
              "windows_x64",
          ],
      )
      """.trimIndent() + "\n"
    )
  }

  @Test
  fun `a call folds shared direct plain-copy files when platforms differ only in the platform token`() {
    val variants = listOf(
      variant("darwin_aarch64", folded = true, files = mapOf("bin/tool" to "//native:tool_darwin_aarch64")),
      variant("linux_x64", folded = true, files = mapOf("bin/tool" to "//native:tool_linux_x64")),
    )

    val text = renderDistPluginExecutionCalls(mainModule, variants)

    assertThat(text).isEqualTo(
      """
      dist_complex_plugin(
          descriptor = "//plugins/sample:descriptor_{platform}",
          files = {
              "bin/tool": "//native:tool_{platform}",
          },
          main_module = "intellij.sample",
          platforms = [
              "darwin_aarch64",
              "linux_x64",
          ],
      )
      """.trimIndent() + "\n"
    )
  }

  @Test
  fun `slot values without a folded plan file fail the render`() {
    val variants = listOf(variant("darwin_aarch64", folded = false, values = mapOf("destination" to "lib")))

    assertThatThrownBy { renderDistPluginExecutionCalls(mainModule, variants) }
      .isInstanceOf(IllegalArgumentException::class.java)
      .hasMessageContaining("states plan slot values without a folded plan file")
  }

  private fun variant(
    platform: String?,
    folded: Boolean,
    values: Map<String, String> = emptyMap(),
    executables: List<String> = emptyList(),
    files: Map<String, String> = emptyMap(),
  ): DistPluginExecutionVariant {
    val descriptor = if (platform == null) "//plugins/sample:descriptor" else "//plugins/sample:descriptor_$platform"
    return DistPluginExecutionVariant(
      platform = platform,
      arguments = listOf("main_module" to "\"$mainModule\"", "descriptor" to "\"$descriptor\""),
      componentLabel = "//plugins/sample:${distChainStem(mainModule, chainClass = "", platform = platform)}_component",
      platformValues = values,
      folded = folded,
      executables = executables,
      files = files,
    )
  }
}
