// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ui.laf

import com.intellij.ide.ui.laf.shouldPreloadDefaultUiFont
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class LafFontPreloadGuardTest {
  private fun guard(
    isMac: Boolean = false,
    isJetBrainsJvm: Boolean = true,
    fallbackToSystemFont: Boolean = false,
    isNewUi: Boolean = true,
    isInterForced: Boolean = false,
    isCustomUiFont: Boolean = false,
  ): Boolean {
    return shouldPreloadDefaultUiFont(
      isMac = isMac,
      isJetBrainsJvm = isJetBrainsJvm,
      fallbackToSystemFont = fallbackToSystemFont,
      isNewUi = isNewUi,
      isInterForced = isInterForced,
      isCustomUiFont = isCustomUiFont,
    )
  }

  @Test
  fun `new UI on the JetBrains Runtime preloads`() {
    assertTrue(guard())
  }

  @Test
  fun `the Classic UI does not preload`() {
    assertFalse(guard(isNewUi = false))
  }

  @Test
  fun `a custom UI font does not preload`() {
    assertFalse(guard(isCustomUiFont = true))
  }

  @Test
  fun `macOS does not preload`() {
    assertFalse(guard(isMac = true))
  }

  @Test
  fun `a locale with a system font fallback does not preload`() {
    assertFalse(guard(fallbackToSystemFont = true))
  }

  @Test
  fun `the registry key forces the preload in the Classic UI`() {
    assertTrue(guard(isNewUi = false, isInterForced = true))
  }

  @Test
  fun `the new UI without the JetBrains Runtime does not preload`() {
    assertFalse(guard(isJetBrainsJvm = false))
  }
}
