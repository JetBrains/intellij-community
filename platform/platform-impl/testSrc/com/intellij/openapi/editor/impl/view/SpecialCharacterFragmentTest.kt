// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("SuspiciousPackagePrivateAccess")

package com.intellij.openapi.editor.impl.view

import com.intellij.openapi.editor.ex.DocumentText
import com.intellij.openapi.editor.ex.util.EmptyEditorHighlighter
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.testFramework.junit5.TestApplication
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.awt.Color
import java.awt.Font
import java.awt.RenderingHints
import java.awt.font.FontRenderContext
import java.awt.image.BufferedImage

private const val NO_BREAK_SPACE = 0xA0
private const val X = 10
private const val BASELINE = 20
private const val CAP_HEIGHT = 5

/**
 * Checks the brackets that a [SpecialCharacterFragment] draws around its code.
 * A bracket has a vertical tick at the start x, so the painted rows of that column give the top and the bottom bracket.
 */
@TestApplication
internal class SpecialCharacterFragmentTest {
  @Test
  fun `the brackets keep a distance to the text`() {
    val rows = paintedRows(specialCharacterFragment(metrics(ascent = 13, descent = 3)))
    assertEquals(BASELINE - 9, rows.first, "the top bracket is 4 pixels above the cap height")
    assertEquals(BASELINE + 2, rows.last, "the bottom bracket is in the last row of the descent")
  }

  @Test
  fun `the brackets stay inside the ascent and the descent`() {
    val rows = paintedRows(specialCharacterFragment(metrics(ascent = 7, descent = 1)))
    assertEquals(BASELINE - 7, rows.first, "the top bracket is in the first row of the ascent")
    assertEquals(BASELINE, rows.last, "the bottom bracket is in the only row of the descent")
  }
}

private fun specialCharacterFragment(metrics: EditorViewMetrics): LineFragment {
  val viewSnapshot = EditorViewSnapshot(
    fontRenderContext = FontRenderContext(null, false, false),
    document = DocumentText.createText(""),
    highlighter = EmptyEditorHighlighter(TextAttributes()),
    bidiTextFoundCallback = {},
    tabSize = 4,
    rtlEnabled = false,
    caretInsideTabs = false,
    insets = EditorInsets(0, 0, 0, 0),
  ).withMetrics(metrics)
  val font = Font(Font.MONOSPACED, Font.PLAIN, 6)
  return checkNotNull(SpecialCharacterFragment.create(viewSnapshot, font, NO_BREAK_SPACE, null, 0))
}

private fun metrics(ascent: Int, descent: Int): EditorViewMetrics {
  return EditorViewMetrics(
    /* editorFontSize = */ 12,
    /* plainSpaceWidth = */ 7f,
    /* lineHeight = */ ascent + descent,
    /* descent = */ descent,
    /* ascent = */ ascent,
    /* charHeight = */ CAP_HEIGHT,
    /* maxCharWidth = */ 8f,
    /* capHeight = */ CAP_HEIGHT,
    /* topOverhang = */ 0,
    /* bottomOverhang = */ 0,
    /* caretHeight = */ ascent + descent,
    /* caretTopOverhang = */ 0,
  )
}

/**
 * Draws [fragment] in black on white, without antialiasing, and returns the range of the painted rows at its start x.
 */
private fun paintedRows(fragment: LineFragment): IntRange {
  val image = BufferedImage(100, 40, BufferedImage.TYPE_INT_RGB)
  val graphics = image.createGraphics()
  try {
    graphics.color = Color.WHITE
    graphics.fillRect(0, 0, image.width, image.height)
    graphics.color = Color.BLACK
    graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_OFF)
    graphics.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_OFF)
    fragment.draw(X.toFloat(), BASELINE.toFloat(), 0, 1).accept(graphics)
  } finally {
    graphics.dispose()
  }
  val rows = (0 until image.height).filter { image.getRGB(X, it) != Color.WHITE.rgb }
  return rows.first()..rows.last()
}
