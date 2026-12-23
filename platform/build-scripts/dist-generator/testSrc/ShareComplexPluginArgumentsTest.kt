// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.buildScripts.distGenerator

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * The `dev_plugin` calls of a product package state each multi-line argument value that two or more calls
 * state alike once, as a private constant. A call states inline only what differs from the other calls.
 */
class ShareComplexPluginArgumentsTest {
  @Test
  fun `a value of two calls becomes a constant, and a value of one call stays inline`() {
    val calls = """
      |dev_plugin(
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
      |dev_plugin(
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
      |dev_plugin(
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
      |dev_plugin(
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
      |dev_plugin(
      |    libraries = _LIBRARIES,
      |    main_module = "m",
      |    platforms = ["darwin_x64"],
      |    remainder_files = _REMAINDER_FILES,
      |)
      |
      |dev_plugin(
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
  fun `the value of the most calls takes the constant of the argument, and each other value stays inline`() {
    val call = { value: String -> "dev_plugin(\n    libraries = [\n        \"$value\",\n        \"//:z\",\n    ],\n)\n" }
    val calls = listOf(call("//:a"), call("//:b"), call("//:a"), call("//:b"), call("//:b")).joinToString("\n")

    val shared = shareComplexPluginArguments(calls)

    assertThat(shared).startsWith("_LIBRARIES = [\n    \"//:b\",\n    \"//:z\",\n]\n\n" + call("//:a"))
    assertThat(shared).endsWith("dev_plugin(\n    libraries = _LIBRARIES,\n)\n")
    assertThat(shareComplexPluginArguments(call("//:a"))).isEqualTo(call("//:a"))
  }
}
