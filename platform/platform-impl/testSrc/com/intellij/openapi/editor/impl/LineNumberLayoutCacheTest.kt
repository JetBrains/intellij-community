// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl

import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.impl.view.FontLayoutService
import com.intellij.testFramework.MockFontLayoutService
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.runInEdtAndWait
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import java.awt.Font
import java.awt.FontMetrics
import java.awt.Graphics2D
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
    val g = graphics(12f)
    assertThat(cache.width(g, "12")).isEqualTo(20)
    assertThat(cache.width(g, "12")).isEqualTo(20)
    assertThat(cache.width(g, "123")).isEqualTo(30)
    assertThat(service.stringWidthCalls).isEqualTo(2)
  }

  @Test
  fun `an equal font keeps the widths`() {
    val service = install(CountingFontLayoutService())
    val g = graphics(12f)
    cache.width(g, "12")
    g.font = font(12f)
    cache.width(g, "12")
    assertThat(service.stringWidthCalls).isEqualTo(1)
  }

  @Test
  fun `another font drops the widths`() {
    val service = install(CountingFontLayoutService())
    val g = graphics(12f)
    cache.width(g, "12")
    g.font = font(13f)
    cache.width(g, "12")
    assertThat(service.stringWidthCalls).isEqualTo(2)
  }

  @Test
  fun `another font render context drops the widths`() {
    val service = install(CountingFontLayoutService())
    val g = graphics(12f)
    cache.width(g, "12")
    g.scale(2.0, 2.0)
    cache.width(g, "12")
    assertThat(service.stringWidthCalls).isEqualTo(2)
  }

  @Test
  fun `another font layout service drops the widths`() {
    install(CountingFontLayoutService())
    val g = graphics(12f)
    cache.width(g, "12")
    val service = install(CountingFontLayoutService())
    cache.width(g, "12")
    assertThat(service.stringWidthCalls).isEqualTo(1)
  }

  @Test
  fun `clear drops the widths`() {
    val service = install(CountingFontLayoutService())
    val g = graphics(12f)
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

  private fun graphics(size: Float): Graphics2D {
    val g = BufferedImage(10, 10, BufferedImage.TYPE_INT_RGB).createGraphics()
    g.font = font(size)
    return g
  }

  private fun font(size: Float): Font {
    return Font(Font.MONOSPACED, Font.PLAIN, 1).deriveFont(size)
  }

  /**
   * Gives each char a width of 10 and records the calls of [stringWidth].
   */
  private class CountingFontLayoutService : MockFontLayoutService(10, 10, 2) {
    var stringWidthCalls: Int = 0
    val stringWidthTexts: MutableList<String> = mutableListOf()

    override fun stringWidth(fontMetrics: FontMetrics, str: String): Int {
      stringWidthCalls++
      stringWidthTexts.add(str)
      return super.stringWidth(fontMetrics, str)
    }
  }
}
