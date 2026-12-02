// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.ex.util

import com.intellij.ide.ui.AntialiasingType
import com.intellij.ide.ui.UISettings
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.util.ui.UIUtil
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.awt.RenderingHints
import java.awt.image.BufferedImage

@TestApplication
class EditorUIUtilTest {
  @Test
  fun `the editor painting sets the text hints of the editor`() {
    val graphics = BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB).createGraphics()
    try {
      val lcdContrast = UIUtil.getLcdContrastValue()
      graphics.setRenderingHint(RenderingHints.KEY_TEXT_LCD_CONTRAST, if (lcdContrast == 100) 250 else 100)
      graphics.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_DEFAULT)
      graphics.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_DEFAULT)

      EditorUIUtil.setupEditorPainting(graphics, true)

      assertEquals(lcdContrast, graphics.getRenderingHint(RenderingHints.KEY_TEXT_LCD_CONTRAST))
      val antialiasing = graphics.getRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING)
      assertEquals(AntialiasingType.getKeyForCurrentScope(true), antialiasing)
      val fractionalMetrics = graphics.getRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS)
      assertEquals(UISettings.editorFractionalMetricsHint, fractionalMetrics)
    } finally {
      graphics.dispose()
    }
  }
}
