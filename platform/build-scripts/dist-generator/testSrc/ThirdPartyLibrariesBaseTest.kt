// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.buildScripts.distGenerator

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * The plan file states the library declarations that all sharing products state once, as `_THIRD_PARTY_LIBRARIES_BASE`.
 * A sharing product states that list and its own declarations. A product without a shared label keeps its list inline.
 */
class ThirdPartyLibrariesBaseTest {
  @Test
  fun `the base is the labels that all sharing products state, and a product without a shared label is not part of it`() {
    val base = thirdPartyLibrariesBase(listOf(
      "a" to listOf("//:c", "//:d", "//:x"),
      "b" to listOf("//:c", "//:d"),
      "own" to listOf("//:own"),
      "c" to listOf("//:a", "//:c", "//:d", "//:x"),
    ))

    assertThat(base).containsExactly("//:c", "//:d")
  }

  @Test
  fun `fewer than two sharing products give no base`() {
    assertThat(thirdPartyLibrariesBase(emptyList())).isEmpty()
    assertThat(thirdPartyLibrariesBase(listOf("a" to listOf("//:a", "//:b")))).isEmpty()
    assertThat(thirdPartyLibrariesBase(listOf("a" to listOf("//:a"), "b" to listOf("//:b")))).isEmpty()
  }

  @Test
  fun `the field is the base plus the own labels, the base alone, or the inline list`() {
    val base = listOf("//:c", "//:d")

    assertThat(renderThirdPartyLibraries(declarations = listOf("//:a", "//:c", "//:d", "//:x"), base = base, indent = "  ")).isEqualTo(
      """
      |  third_party_libraries = _THIRD_PARTY_LIBRARIES_BASE + [
      |      "//:a",
      |      "//:x",
      |  ],
      |""".trimMargin()
    )
    assertThat(renderThirdPartyLibraries(declarations = listOf("//:c", "//:d"), base = base, indent = "  "))
      .isEqualTo("  third_party_libraries = _THIRD_PARTY_LIBRARIES_BASE,\n")
    assertThat(renderThirdPartyLibraries(declarations = listOf("//:own"), base = base, indent = "  ")).isEqualTo(
      """
      |  third_party_libraries = [
      |      "//:own",
      |  ],
      |""".trimMargin()
    )
  }
}
