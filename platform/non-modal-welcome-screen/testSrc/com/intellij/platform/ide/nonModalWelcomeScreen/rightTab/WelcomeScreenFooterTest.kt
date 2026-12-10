// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.ide.nonModalWelcomeScreen.rightTab

import com.intellij.platform.ide.nonModalWelcomeScreen.rightTab.WelcomeRightTabContentProvider.InfoButtonModel
import com.intellij.util.ui.EmptyIcon
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

internal class WelcomeScreenFooterTest {
  @Test
  fun theFooterShowsItsDefaultControlsInFrontOfTheButtonsOfTheProduct() {
    val models = footerModels(hasDefaultControls = true, additionalButtons = listOf(button(DOCS))) {
      listOf(ButtonInfoPanelModel(button(PLUGINS)))
    }

    assertEquals(listOf(PLUGINS, DOCS), models.map { it.itemPrefix })
  }

  @Test
  fun aProductWithoutTheDefaultControlsKeepsItsOwnButtons() {
    val models = footerModels(hasDefaultControls = false, additionalButtons = listOf(button(DOCS))) {
      error("The footer must not build the default controls")
    }

    assertEquals(listOf(DOCS), models.map { it.itemPrefix })
  }

  @Test
  fun aProductWithoutTheDefaultControlsAndWithoutButtonsHasNoControl() {
    val models = footerModels(hasDefaultControls = false, additionalButtons = emptyList()) {
      error("The footer must not build the default controls")
    }

    assertEquals(emptyList<String>(), models.map { it.itemPrefix })
  }

  private fun button(text: String): InfoButtonModel = InfoButtonModel(text, EmptyIcon.ICON_16) { _, _ -> }

  private companion object {
    private const val PLUGINS = "Plugins"
    private const val DOCS = "Docs"
  }
}
