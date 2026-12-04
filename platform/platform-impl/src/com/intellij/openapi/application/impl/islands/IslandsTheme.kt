// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.application.impl.islands

import com.intellij.ide.ui.LafManager
import com.intellij.ide.ui.UITheme

internal object IslandsTheme {
  fun isIslandTheme(): Boolean {
    return isIslandTheme(LafManager.getInstance().currentUIThemeLookAndFeel?.id ?: return false)
  }

  fun isIslandTheme(themeId: String): Boolean =
    themeId == UITheme.ISLANDS_DARK_ID || themeId == UITheme.ISLANDS_LIGHT_ID || themeId == UITheme.ISLANDS_DARCULA_ID
}
