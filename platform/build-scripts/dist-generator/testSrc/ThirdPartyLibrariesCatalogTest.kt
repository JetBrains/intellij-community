// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.buildScripts.distGenerator

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.assertj.core.api.Assertions.entry
import org.junit.jupiter.api.Test

/**
 * The catalog holds each entry of the third-party library tables once, by key. The table of a product lists the keys of
 * its entries in the order of its entries.
 */
class ThirdPartyLibrariesCatalogTest {
  @Test
  fun `the catalog holds each entry once and a table lists the keys in its order`() {
    val koogAgents = """{"name": "Koog", "url": null, "library": "ai.koog.agents", "license": "Apache 2.0", "licenseUrl": null}"""
    val koogRag = """{"name": "Koog", "url": null, "library": "ai.koog.rag", "license": "Apache 2.0", "licenseUrl": null}"""
    val schema = """{"name": "Schema", "url": "https://s", "version": "6", "license": "MIT", "licenseUrl": null}"""
    val plain = """{"name": "Plain", "url": null, "version": null, "license": "MIT", "licenseUrl": null}"""

    val catalog = thirdPartyLibrariesCatalog(linkedMapOf(
      "b.json" to "[$koogRag, $koogAgents, $plain]",
      "a.json" to "[$koogAgents, $schema]",
    ))

    assertThat(catalog.tables).containsExactly(
      entry("b.json", "[\n  \"Koog | ai.koog.rag\",\n  \"Koog | ai.koog.agents\",\n  \"Plain\"\n]\n"),
      entry("a.json", "[\n  \"Koog | ai.koog.agents\",\n  \"Schema | 6\"\n]\n"),
    )
    assertThat(catalog.catalog).isEqualTo(
      """
      |{
      |  "Koog | ai.koog.agents": {
      |    "name": "Koog",
      |    "url": null,
      |    "library": "ai.koog.agents",
      |    "license": "Apache 2.0",
      |    "licenseUrl": null
      |  },
      |  "Koog | ai.koog.rag": {
      |    "name": "Koog",
      |    "url": null,
      |    "library": "ai.koog.rag",
      |    "license": "Apache 2.0",
      |    "licenseUrl": null
      |  },
      |  "Plain": {
      |    "name": "Plain",
      |    "url": null,
      |    "version": null,
      |    "license": "MIT",
      |    "licenseUrl": null
      |  },
      |  "Schema | 6": {
      |    "name": "Schema",
      |    "url": "https://s",
      |    "version": "6",
      |    "license": "MIT",
      |    "licenseUrl": null
      |  }
      |}
      |""".trimMargin()
    )
  }

  @Test
  fun `two different entries with one key fail`() {
    val first = """{"name": "A", "url": null, "version": "1", "license": "MIT", "licenseUrl": null}"""
    val second = """{"name": "A", "url": "https://a", "version": "1", "license": "MIT", "licenseUrl": null}"""

    assertThatThrownBy { thirdPartyLibrariesCatalog(mapOf("a.json" to "[$first]", "b.json" to "[$second]")) }
      .isInstanceOf(IllegalStateException::class.java)
      .hasMessageStartingWith("The third-party libraries have two entries with the key 'A | 1'")
  }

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

  @Test
  fun `third party library keys preserve same-name tie order and duplicate keys`() {
    val keysByProduct = linkedMapOf(
      "a" to listOf("Alpha | 1", "Gopher | custom", "Koog | rag", "Zeta | 1"),
      "b" to listOf("Alpha | 1", "Gopher | custom", "Gopher | custom", "Koog | agents", "Koog | rag", "Zeta | 1"),
      "c" to listOf("Alpha | 1", "Gopher | custom", "Koog | rag", "Zeta | 1"),
    )
    val base = computeThirdPartyLibraryKeysBase(keysByProduct)
    assertThat(base).containsExactly("Alpha | 1", "Gopher | custom", "Koog | rag", "Zeta | 1")

    // Product "b" places "Koog | agents" before "Koog | rag", which is in base, and duplicates "Gopher | custom".
    // Moving "Koog | rag" into remove and emitting both Koog entries in add preserves the exact product order.
    val rendered = renderThirdPartyLibraryKeys(keys = keysByProduct.getValue("b"), base = base, indent = "  ")
    assertThat(rendered).isEqualTo(
      """
      |  third_party_library_keys = _third_party_keys(
      |      _THIRD_PARTY_LIBRARY_KEYS_BASE,
      |      add = [
      |          "Gopher | custom",
      |          "Koog | agents",
      |          "Koog | rag",
      |      ],
      |      remove = [
      |          "Koog | rag",
      |      ],
      |  ),
      |""".trimMargin()
    )

    // Evaluating `_third_party_keys` on the rendered delta reproduces the exact product key list.
    val remove = setOf("Koog | rag")
    val add = listOf("Gopher | custom", "Koog | agents", "Koog | rag")
    val evaluated = (base.filterNot(remove::contains) + add).sortedBy { it.substringBefore(" | ") }
    assertThat(evaluated).containsExactly("Alpha | 1", "Gopher | custom", "Gopher | custom", "Koog | agents", "Koog | rag", "Zeta | 1")
  }
}
