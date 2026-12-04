// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.ui

import com.intellij.testFramework.junit5.TestApplication
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test

/**
 * The look and feel of a window that opens before the Application exists (the redirect window of a moved product)
 * asks [UITheme.isDirectChildOrBasedOnTheme] about a theme whose parent is a base theme. There is no theme list at that time.
 */
internal class UIThemeIsBasedOnThemeTest {
  private fun bean(parent: String?) = UIThemeBean().also { it.parentTheme = parent }

  /** No Application: [com.intellij.ide.ui.laf.UiThemeProviderListManager] cannot be asked, and must not be. */
  @Test
  fun `a direct child is based on its parent without a theme list`() {
    assertTrue(UITheme.isDirectChildOrBasedOnTheme("Islands Dark", bean(UITheme.EXPERIMENTAL_DARK_ID), UITheme.EXPERIMENTAL_DARK_ID))
  }

  @Test
  fun `a theme is based on itself without a theme list`() {
    assertTrue(UITheme.isDirectChildOrBasedOnTheme(UITheme.EXPERIMENTAL_DARK_ID, bean(null), UITheme.EXPERIMENTAL_DARK_ID))
  }

  @Test
  fun `a theme without a parent is not based on another theme without a theme list`() {
    assertFalse(UITheme.isDirectChildOrBasedOnTheme("Darcula", bean(null), UITheme.EXPERIMENTAL_DARK_ID))
  }

  @TestApplication
  @Nested
  inner class WithThemeList {
    @Test
    fun `a theme with an unknown parent is not based on a theme that is not its parent`() {
      assertFalse(UITheme.isBasedOnTheme("Custom", bean("NoSuchTheme"), UITheme.EXPERIMENTAL_DARK_ID))
    }

    @Test
    fun `a direct child of a known theme is based on it`() {
      assertTrue(UITheme.isBasedOnTheme("Custom", bean(UITheme.EXPERIMENTAL_LIGHT_ID), UITheme.EXPERIMENTAL_LIGHT_ID))
    }

    @Test
    fun `a theme whose parent is another known theme is not based on the other base`() {
      assertFalse(UITheme.isBasedOnTheme("Custom", bean(UITheme.EXPERIMENTAL_LIGHT_ID), UITheme.EXPERIMENTAL_DARK_ID))
    }

    @Test
    fun `a theme that is not a direct child reaches its base through the parent of its parent`() {
      assertTrue(UITheme.isBasedOnTheme("Custom", bean("Islands Dark"), UITheme.EXPERIMENTAL_DARK_ID))
      assertTrue(UITheme.isDirectChildOrBasedOnTheme("Custom", bean("Islands Dark"), UITheme.EXPERIMENTAL_DARK_ID))
    }
  }
}
