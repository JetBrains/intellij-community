// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl

import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.colors.EditorFontType
import com.intellij.openapi.editor.impl.view.FontLayoutService
import com.intellij.testFramework.MockFontLayoutService
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.ui.Graphics2DDelegate
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import java.awt.Color
import java.awt.Font
import java.awt.FontMetrics
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.font.FontRenderContext
import java.awt.font.GlyphVector
import java.awt.image.BufferedImage
import javax.swing.JComponent

@TestApplication
internal class LineNumberLayoutCacheTest {
  private val cache = LineNumberLayoutCache()

  @AfterEach
  fun tearDown() {
    FontLayoutService.setInstance(null)
  }

  @Test
  fun `the width of a text comes from the font layout service once`() {
    val service = install(CountingFontLayoutService())
    val g = graphics(font(12f))
    assertThat(cache.width(g, "12")).isEqualTo(20)
    assertThat(cache.width(g, "12")).isEqualTo(20)
    assertThat(cache.width(g, "123")).isEqualTo(30)
    assertThat(service.stringWidthCalls).isEqualTo(2)
  }

  @Test
  fun `an equal font keeps the widths`() {
    val service = install(CountingFontLayoutService())
    val g = graphics(font(12f))
    cache.width(g, "12")
    g.font = font(12f)
    cache.width(g, "12")
    assertThat(service.stringWidthCalls).isEqualTo(1)
  }

  @Test
  fun `another font drops the widths`() {
    val service = install(CountingFontLayoutService())
    val g = graphics(font(12f))
    cache.width(g, "12")
    g.font = font(13f)
    cache.width(g, "12")
    assertThat(service.stringWidthCalls).isEqualTo(2)
  }

  @Test
  fun `another font render context drops the widths`() {
    val service = install(CountingFontLayoutService())
    val g = graphics(font(12f))
    cache.width(g, "12")
    g.scale(2.0, 2.0)
    cache.width(g, "12")
    assertThat(service.stringWidthCalls).isEqualTo(2)
  }

  @Test
  fun `another font layout service drops the widths`() {
    install(CountingFontLayoutService())
    val g = graphics(font(12f))
    cache.width(g, "12")
    val service = install(CountingFontLayoutService())
    cache.width(g, "12")
    assertThat(service.stringWidthCalls).isEqualTo(1)
  }

  @Test
  fun `clear drops the widths`() {
    val service = install(CountingFontLayoutService())
    val g = graphics(font(12f))
    cache.width(g, "12")
    cache.clear()
    cache.width(g, "12")
    assertThat(service.stringWidthCalls).isEqualTo(2)
  }

  @Test
  fun `the gutter measures the line numbers again after the settings of the editor change`() {
    val service = install(CountingFontLayoutService())
    runInEdtAndWait {
      val factory = EditorFactory.getInstance()
      val editor = factory.createEditor(factory.createDocument("a\n".repeat(12))) as EditorImpl
      try {
        editor.settings.isLineNumbersShown = true
        editor.colorsScheme.isUseLigatures = false
        val gutter = editor.gutterComponentEx
        gutter.setSize(gutter.preferredSize.width, 400)
        paint(gutter)
        paint(gutter)
        assertThat(service.stringWidthTexts.count { it == "1" }).isEqualTo(1)
        editor.reinitSettings()
        paint(gutter)
        assertThat(service.stringWidthTexts.count { it == "1" }).isEqualTo(2)
      } finally {
        factory.releaseEditor(editor)
      }
    }
  }

  @Test
  fun `a font with layout attributes lays out the glyphs of each text once`() {
    val service = install(CountingFontLayoutService())
    val g = graphics(EditorFontFeatures.withLigatures(font(12f), true))
    cache.width(g, "12")
    cache.width(g, "12")
    assertThat(service.layoutGlyphVectorCalls).isEqualTo(1)
  }

  @Test
  fun `a font without layout attributes gets no glyphs`() {
    val service = install(CountingFontLayoutService())
    cache.width(graphics(font(12f)), "12")
    assertThat(service.layoutGlyphVectorCalls).isEqualTo(0)
  }

  @Test
  fun `a text beyond printable ASCII gets no glyphs`() {
    val service = install(CountingFontLayoutService())
    cache.width(graphics(EditorFontFeatures.withLigatures(font(12f), true)), "\u0661\u0662")
    assertThat(service.layoutGlyphVectorCalls).isEqualTo(0)
  }

  @Test
  fun `a font with layout attributes draws the glyphs`() {
    val font = EditorFontFeatures.withLigatures(EditorColorsManager.getInstance().globalScheme.getFont(EditorFontType.PLAIN), true)
    val g = CountingGraphics(graphics(font))
    cache.draw(g, "12", 0, 10)
    assertThat(g.drawGlyphVectorCalls).isEqualTo(1)
    assertThat(g.drawStringCalls).isEqualTo(0)
  }

  @Test
  fun `the glyphs give the same pixels as drawString`() {
    val editorFont = EditorColorsManager.getInstance().globalScheme.getFont(EditorFontType.PLAIN)
    val fonts = listOf(
      EditorFontFeatures.withFeatures(editorFont, true, emptySet()),
      EditorFontFeatures.withFeatures(editorFont, true, setOf("zero")),
      EditorFontFeatures.withFeatures(editorFont, false, setOf("zero")),
    )
    val antialiasing = listOf(RenderingHints.VALUE_TEXT_ANTIALIAS_ON, RenderingHints.VALUE_TEXT_ANTIALIAS_LCD_HRGB)
    val fractionalMetrics = listOf(RenderingHints.VALUE_FRACTIONALMETRICS_OFF, RenderingHints.VALUE_FRACTIONALMETRICS_ON)
    for (font in fonts) {
      assertThat(font.hasLayoutAttributes()).describedAs(font.toString()).isTrue()
      for (scale in listOf(1.0, 1.5, 2.0)) {
        for (aa in antialiasing) {
          for (fm in fractionalMetrics) {
            val cache = LineNumberLayoutCache()
            for (text in listOf("0", "7", "10", "123", "9999", "100000")) {
              val expected = paint(font, scale, aa, fm) { it.drawString(text, 3, 17) }
              val actual = paint(font, scale, aa, fm) { cache.draw(it, text, 3, 17) }
              assertThat(actual).describedAs("'$text' in $font at $scale, $aa, $fm").isEqualTo(expected)
            }
          }
        }
      }
    }
  }

  private fun paint(font: Font, scale: Double, antialiasing: Any, fractionalMetrics: Any, draw: (Graphics2D) -> Unit): IntArray {
    val image = BufferedImage(160, 50, BufferedImage.TYPE_INT_RGB)
    val g = image.createGraphics()
    try {
      g.color = Color.white
      g.fillRect(0, 0, image.width, image.height)
      g.scale(scale, scale)
      g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, antialiasing)
      g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, fractionalMetrics)
      g.color = Color.black
      g.font = font.deriveFont(13f)
      draw(g)
    } finally {
      g.dispose()
    }
    return image.getRGB(0, 0, image.width, image.height, null, 0, image.width)
  }

  private fun paint(component: JComponent) {
    val g = BufferedImage(component.width, component.height, BufferedImage.TYPE_INT_RGB).createGraphics()
    try {
      component.paint(g)
    } finally {
      g.dispose()
    }
  }

  private fun install(service: CountingFontLayoutService): CountingFontLayoutService {
    FontLayoutService.setInstance(service)
    return service
  }

  private fun graphics(font: Font): Graphics2D {
    val g = BufferedImage(10, 10, BufferedImage.TYPE_INT_RGB).createGraphics()
    g.font = font
    return g
  }

  private fun font(size: Float): Font {
    return Font(Font.MONOSPACED, Font.PLAIN, 1).deriveFont(size)
  }

  /**
   * Counts the calls of [drawString] and [drawGlyphVector].
   */
  private class CountingGraphics(g: Graphics2D) : Graphics2DDelegate(g) {
    var drawStringCalls: Int = 0
    var drawGlyphVectorCalls: Int = 0

    override fun drawString(str: String, x: Int, y: Int) {
      drawStringCalls++
      super.drawString(str, x, y)
    }

    override fun drawGlyphVector(g: GlyphVector, x: Float, y: Float) {
      drawGlyphVectorCalls++
      super.drawGlyphVector(g, x, y)
    }
  }

  /**
   * Gives each char a width of 10 and records the calls of [stringWidth] and [layoutGlyphVector].
   */
  private class CountingFontLayoutService : MockFontLayoutService(10, 10, 2) {
    var stringWidthCalls: Int = 0
    val stringWidthTexts: MutableList<String> = mutableListOf()
    var layoutGlyphVectorCalls: Int = 0

    override fun stringWidth(fontMetrics: FontMetrics, str: String): Int {
      stringWidthCalls++
      stringWidthTexts.add(str)
      return super.stringWidth(fontMetrics, str)
    }

    override fun layoutGlyphVector(
      font: Font,
      fontRenderContext: FontRenderContext,
      chars: CharArray,
      start: Int,
      end: Int,
      isRtl: Boolean,
    ): GlyphVector {
      layoutGlyphVectorCalls++
      return super.layoutGlyphVector(font, fontRenderContext, chars, start, end, isRtl)
    }
  }
}
