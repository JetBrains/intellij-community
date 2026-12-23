// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.buildScripts.distGenerator

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * An edit of one plugin or of one value changes only its own lines of a generated file. So two independent edits merge,
 * and the merged file is the file that the generator writes for both edits.
 */
class DistGeneratedDiffLocalityTest {
  /** Twelve products with one long common run of plugins, the input that a repeat search splits into blocks. */
  private val products = (1..12).associate { product ->
    "P${product.toString().padStart(2, '0')}" to (1..60).filter { it <= 45 || it % product == 0 }.map(::plugin)
  }

  private fun plugin(number: Int): String = "intellij.p${number.toString().padStart(2, '0')}"

  @Test
  fun `a new plugin adds only its own lines`() {
    val base = render(products)
    val changed = render(withPlugin("intellij.p20a", products.keys))

    val added = insertions(base, changed)
    assertThat(added.values.flatten()).allMatch { "intellij.p20a" in it }
    // One line in the component table, and one line in each product.
    assertThat(added.values.sumOf { it.size }).isEqualTo(products.size + 1)
  }

  @Test
  fun `two independent plugins merge into the file of both`() {
    val base = render(products)
    val first = insertions(base, render(withPlugin("intellij.p10a", products.keys)))
    val second = insertions(base, render(withPlugin("intellij.p30a", setOf("P03", "P07"))))
    assertThat(first.keys).doesNotContainAnyElementsOf(second.keys)

    val both = withPlugin("intellij.p30a", setOf("P03", "P07"), withPlugin("intellij.p10a", products.keys))
    assertThat(merge(base, first + second)).isEqualTo(render(both))
  }

  @Test
  fun `a new value renames no shared value`() {
    val base = listOf("_B" to "b", "_B" to "b", "_C" to "c", "_C" to "c")

    assertThat(sharedValuesByName(base) { it }).isEqualTo(mapOf("_B" to "b", "_C" to "c"))
    assertThat(sharedValuesByName(listOf("_A" to "a", "_A" to "a", "_B" to "x") + base) { it })
      .isEqualTo(mapOf("_A" to "a", "_B" to "b", "_C" to "c"))
    assertThat(sharedValuesByName(listOf("_A" to "2", "_A" to "1", "_A" to "2", "_A" to "1")) { it }).isEqualTo(mapOf("_A" to "1"))
    assertThat(sharedValuesByName(listOf("_A" to "1", "_A" to "2")) { it }).isEmpty()
  }

  private fun withPlugin(plugin: String, owners: Set<String>, base: Map<String, List<String>> = products): Map<String, List<String>> {
    return base.mapValues { (product, plugins) -> if (product in owners) (plugins + plugin).sorted() else plugins }
  }

  private fun render(products: Map<String, List<String>>): List<String> {
    val components = products.mapValues { (_, plugins) ->
      mapOf(
        DistPluginTier.BUNDLED to plugins.map { GeneratedPluginComponent(it, label = "//plugins/$it:c") },
        DistPluginTier.ADDITIONAL to emptyList(),
      )
    }
    return renderPluginComponents(components, planLabel = { it }, communityProducts = emptySet()) { emptyList() }.lines()
  }

  /** The lines that [changed] adds, by the index of the [base] line that follows them. Any other change fails. */
  private fun insertions(base: List<String>, changed: List<String>): Map<Int, List<String>> {
    val result = LinkedHashMap<Int, MutableList<String>>()
    var index = 0
    for (line in changed) {
      if (index < base.size && base[index] == line) {
        index++
      }
      else {
        result.computeIfAbsent(index) { ArrayList() }.add(line)
      }
    }
    assertThat(index).describedAs("The change removes or edits the line '${base.getOrNull(index)}'").isEqualTo(base.size)
    return result
  }

  private fun merge(base: List<String>, insertions: Map<Int, List<String>>): List<String> {
    return (0..base.size).flatMap { index -> insertions.get(index).orEmpty() + listOfNotNull(base.getOrNull(index)) }
  }
}
