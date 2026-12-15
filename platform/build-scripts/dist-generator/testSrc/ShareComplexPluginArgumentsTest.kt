// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.buildScripts.distGenerator

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * The `dist_complex_plugin` calls of a product package state each multi-line argument value that two or more calls
 * state alike once, as a private constant. A call states inline only what differs from the other calls.
 */
class ShareComplexPluginArgumentsTest {
  @Test
  fun `a value of two calls becomes a constant, and a value of one call stays inline`() {
    val calls = """
      |dist_complex_plugin(
      |    libraries = [
      |        "//:a",
      |        "//:b",
      |    ],
      |    main_module = "m",
      |    platforms = ["linux_x64"],
      |    remainder_files = {
      |        "x": {
      |            "destination": "x",
      |        },
      |    },
      |)
      |
      |dist_complex_plugin(
      |    libraries = [
      |        "//:a",
      |        "//:b",
      |    ],
      |    main_module = "m",
      |    platforms = ["darwin_x64"],
      |    remainder_files = {
      |        "y": {
      |            "destination": "y",
      |        },
      |    },
      |)
      |
      |dist_complex_plugin(
      |    libraries = [
      |        "//:c",
      |        "//:d",
      |    ],
      |    main_module = "m",
      |    plan_class = "G",
      |    remainder_files = {
      |        "y": {
      |            "destination": "y",
      |        },
      |    },
      |)
      |""".trimMargin()

    assertThat(shareComplexPluginArguments(calls)).isEqualTo(
      """
      |_LIBRARIES = [
      |    "//:a",
      |    "//:b",
      |]
      |
      |_REMAINDER_FILES = {
      |    "y": {
      |        "destination": "y",
      |    },
      |}
      |
      |dist_complex_plugin(
      |    libraries = _LIBRARIES,
      |    main_module = "m",
      |    platforms = ["linux_x64"],
      |    remainder_files = {
      |        "x": {
      |            "destination": "x",
      |        },
      |    },
      |)
      |
      |dist_complex_plugin(
      |    libraries = _LIBRARIES,
      |    main_module = "m",
      |    platforms = ["darwin_x64"],
      |    remainder_files = _REMAINDER_FILES,
      |)
      |
      |dist_complex_plugin(
      |    libraries = [
      |        "//:c",
      |        "//:d",
      |    ],
      |    main_module = "m",
      |    plan_class = "G",
      |    remainder_files = _REMAINDER_FILES,
      |)
      |""".trimMargin()
    )
  }

  @Test
  fun `two shared values of one argument are numbered, and one call stays as it is`() {
    val call = { value: String -> "dist_complex_plugin(\n    libraries = [\n        \"$value\",\n        \"//:z\",\n    ],\n)\n" }
    val calls = listOf(call("//:a"), call("//:b"), call("//:a"), call("//:b")).joinToString("\n")

    val shared = shareComplexPluginArguments(calls)

    assertThat(shared).startsWith("_LIBRARIES_1 = [\n    \"//:a\",\n    \"//:z\",\n]\n\n_LIBRARIES_2 = [\n    \"//:b\",\n")
    assertThat(shared).endsWith("dist_complex_plugin(\n    libraries = _LIBRARIES_2,\n)\n")
    assertThat(shareComplexPluginArguments(call("//:a"))).isEqualTo(call("//:a"))
  }
}
