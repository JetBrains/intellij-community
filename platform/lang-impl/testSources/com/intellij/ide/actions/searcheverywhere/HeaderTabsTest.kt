// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.actions.searcheverywhere

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class HeaderTabsTest {

  @Test
  fun contributorDefinedStrategyTest() {
    ContributorDefinedTabsCustomizationStrategy().doTest(
      mapOf(
        emptyList<Pair<String, Boolean>>() to emptyList(),
        listOf("c1" to true, "c2" to true, "c3" to false, "c4" to true, "c5" to false) to listOf("c1", "c2", "c4"),
        listOf("c1" to false, "c2" to false, "c3" to false, "c4" to false, "c5" to false) to emptyList()
        )
    )
  }

  @Test
  fun fixedListDefinedStrategyTest() {
    createFixedListStrategy(listOf("c1", "c2", "c5")).doTest(
      mapOf(
        emptyList<Pair<String, Boolean>>() to emptyList(),
        listOf("c1" to true, "c2" to true, "c3" to false, "c4" to true, "c5" to false) to listOf("c1", "c2"),
        listOf("c1" to false, "c2" to false, "c3" to false, "c4" to false, "c5" to false) to emptyList()
      )
    )

    createFixedListStrategy(emptyList()).doTest(
      mapOf(
        emptyList<Pair<String, Boolean>>() to emptyList(),
        listOf("c1" to true, "c2" to true, "c3" to false, "c4" to true, "c5" to false) to emptyList(),
        listOf("c1" to false, "c2" to false, "c3" to false, "c4" to false, "c5" to false) to emptyList()
      )
    )
  }

  private fun createFixedListStrategy(ids: List<String>): TabsCustomizationStrategy {
    return object : FixedTabsListCustomizationStrategy(ids) {}
  }

  private fun TabsCustomizationStrategy.doTest(map: Map<List<Pair<String, Boolean>>, List<String>>) {
    map.forEach { (contributors, expected) ->
      val actual = contributors
        .map { createDumbContributor(it.first, it.second) }
        .let { getSeparateTabContributors(it) }
        .map { it.searchProviderId }

      assertEquals(expected, actual)
    }
  }
}