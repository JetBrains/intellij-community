// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.collaboration.ui.util

/**
 * A list of items and the selected item of this list.
 */
interface ListWithSelection<out T> {
  /**
   * The items of the list.
   */
  val items: List<T>

  /**
   * The index of the selected item in [items], or `-1` when no item is selected.
   */
  val selectedIndex: Int

  companion object {
    /**
     * Creates a list of [items] with [selected] as the selected item.
     * When [items] do not have [selected], the first item is selected.
     */
    fun <T> simple(items: List<T>, selected: T?): ListWithSelection<T> {
      val index = items.indexOfFirst { it == selected }
      return SimpleListWithSelection(items, if (index < 0 && items.isNotEmpty()) 0 else index)
    }
  }
}

/**
 * The selected item, or `null` when no item is selected.
 */
val <T> ListWithSelection<T>.selectedItem: T?
  get() = items.getOrNull(selectedIndex)

internal data class SimpleListWithSelection<out T>(
  override val items: List<T>,
  override val selectedIndex: Int,
) : ListWithSelection<T>
