// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl.view

import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorPaintingTestCase
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.editor.impl.EditorImpl
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.ui.Graphics2DDelegate
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.awt.AlphaComposite
import java.awt.Color
import java.awt.Font
import java.awt.Graphics2D
import java.awt.Rectangle
import java.awt.RenderingHints
import java.awt.font.GlyphVector
import java.awt.geom.RoundRectangle2D
import java.awt.image.BufferedImage

/**
 * The text calls of an editor paint with LCD text.
 */
@TestApplication
class LcdFallbackPaintingTest : EditorPaintingTestCase() {
  @Test
  fun `the editor draws glyph vectors under a rounded clip`(): Unit = myFixture.runTest {
    initText("foo bar")

    val calls = paintLcdText(editor) { it.clip(ROUNDED_CLIP) }

    assertThat(calls).isNotEmpty().containsOnly(GLYPH_VECTOR)
  }

  @Test
  fun `the editor draws the prefix as glyph vectors under a rounded clip`(): Unit = myFixture.runTest {
    initText("")
    (editor as EditorEx).setPrefixTextAndAttributes("ab", TextAttributes(Color.BLACK, null, null, null, Font.PLAIN))

    val calls = paintLcdText(editor) { it.clip(ROUNDED_CLIP) }

    assertThat(calls).isNotEmpty().containsOnly(GLYPH_VECTOR)
  }

  @Test
  fun `the editor draws glyph vectors with a translucent composite`(): Unit = myFixture.runTest {
    initText("foo bar")

    val calls = paintLcdText(editor) { it.composite = AlphaComposite.SrcOver.derive(0.5f) }

    assertThat(calls).isNotEmpty().containsOnly(GLYPH_VECTOR)
  }

  @Test
  fun `the editor draws glyph vectors on a translucent image`(): Unit = myFixture.runTest {
    initText("foo bar")

    val calls = paintLcdText(editor, BufferedImage.TYPE_INT_ARGB)

    assertThat(calls).isNotEmpty().containsOnly(GLYPH_VECTOR)
  }

  @Test
  fun `the editor draws chars under a rectangular clip`(): Unit = myFixture.runTest {
    initText("foo bar")

    val calls = paintLcdText(editor)

    assertThat(calls).isNotEmpty().containsOnly(CHARS)
  }

  @Test
  fun `the editor draws chars when a rectangle inside the rounded clip reduces it to a rectangle`(): Unit = myFixture.runTest {
    initText("\nfoo bar")

    // Swing adds such a rectangle when it paints a child of the clipping component, see Graphics.create(x, y, width, height)
    val calls = paintLcdText(editor) {
      it.clip(ROUNDED_CLIP)
      it.clipRect(10, 12, 150, 12)
    }

    assertThat(calls).isNotEmpty().containsOnly(CHARS)
  }

  /**
   * Paints the view of [editor] with LCD text on a new image of [imageType], and returns the kind of each text call.
   * The paint has the bounds of the image as its clip, as a Swing paint has a clip. [configure] can change the graphics.
   */
  private fun paintLcdText(
    editor: Editor,
    imageType: Int = BufferedImage.TYPE_INT_RGB,
    configure: (Graphics2D) -> Unit = {},
  ): List<String> {
    val image = BufferedImage(200, 50, imageType)
    val g = image.createGraphics()
    val calls = mutableListOf<String>()
    try {
      g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_LCD_HRGB)
      g.clip = Rectangle(0, 0, image.width, image.height)
      configure(g)
      (editor as EditorImpl).view.paint(TextCallRecorder(g, calls))
    }
    finally {
      g.dispose()
    }
    return calls
  }
}

private const val CHARS = "chars"
private const val GLYPH_VECTOR = "glyph vector"
private val ROUNDED_CLIP = RoundRectangle2D.Double(0.0, 0.0, 200.0, 50.0, 12.0, 12.0)

/**
 * Adds [CHARS] or [GLYPH_VECTOR] to [calls] for each text call, and draws nothing.
 */
private class TextCallRecorder(
  graphics: Graphics2D,
  private val calls: MutableList<String>,
) : Graphics2DDelegate(graphics) {
  override fun drawChars(data: CharArray, offset: Int, length: Int, x: Int, y: Int) {
    calls.add(CHARS)
  }

  override fun drawString(str: String, x: Int, y: Int) {
    calls.add(CHARS)
  }

  override fun drawString(str: String, x: Float, y: Float) {
    calls.add(CHARS)
  }

  override fun drawGlyphVector(g: GlyphVector, x: Float, y: Float) {
    calls.add(GLYPH_VECTOR)
  }
}
