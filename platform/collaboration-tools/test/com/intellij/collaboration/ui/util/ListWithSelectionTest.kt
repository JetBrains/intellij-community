// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.collaboration.ui.util

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ListWithSelectionTest {
  @Test
  fun `simple selects the given item`() {
    val selection = ListWithSelection.simple(listOf("a", "b"), "b")
    assertEquals(1, selection.selectedIndex)
    assertEquals("b", selection.selectedItem)
  }

  @Test
  fun `simple selects the first item when the items do not have the given item`() {
    assertEquals("a", ListWithSelection.simple(listOf("a", "b"), "c").selectedItem)
    assertEquals("a", ListWithSelection.simple(listOf("a", "b"), null).selectedItem)
  }

  @Test
  fun `simple selects no item in an empty list`() {
    val selection = ListWithSelection.simple(emptyList<String>(), "a")
    assertEquals(-1, selection.selectedIndex)
    assertEquals(null, selection.selectedItem)
  }

  @Test
  fun `simple lists with the same items and selection are equal`() {
    assertEquals(ListWithSelection.simple(listOf("a", "b"), "b"), ListWithSelection.simple(listOf("a", "b"), "b"))
  }
}
