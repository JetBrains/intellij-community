// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl

import com.intellij.openapi.editor.impl.view.FontLayoutService
import java.awt.Font
import java.awt.Graphics2D
import java.awt.font.FontRenderContext
import java.awt.font.GlyphVector

private const val MAX_TEXTS = 512

/**
 * Keeps the widths and the glyphs of the line number texts that one gutter paints.
 * A layout stays valid while the font, the font render context and the font layout service of the paint stay the same.
 */
internal class LineNumberLayoutCache {
  private var font: Font? = null
  private var fontRenderContext: FontRenderContext? = null
  private var layoutService: FontLayoutService? = null
  private val layouts: MutableMap<String, LineNumberLayout> = object : LinkedHashMap<String, LineNumberLayout>(16, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, LineNumberLayout>): Boolean {
      return size > MAX_TEXTS
    }
  }

  /**
   * Returns the width of [text] in the font of [g], as [FontLayoutService.stringWidth] gives it.
   */
  fun width(g: Graphics2D, text: String): Int {
    return layout(g, text).width
  }

  /**
   * Draws [text] at the baseline point ([x], [y]) with the same pixels as [Graphics2D.drawString].
   */
  fun draw(g: Graphics2D, text: String, x: Int, y: Int) {
    val glyphs = layout(g, text).glyphs
    if (glyphs == null) {
      g.drawString(text, x, y)
    } else {
      g.drawGlyphVector(glyphs, x.toFloat(), y.toFloat())
    }
  }

  /**
   * Drops the layouts of all texts.
   * Call it when the font metrics can change while the font stays equal.
   */
  fun clear() {
    layouts.clear()
  }

  private fun layout(g: Graphics2D, text: String): LineNumberLayout {
    validate(g)
    return layouts.getOrPut(text) {
      createLayout(g, text)
    }
  }

  private fun createLayout(g: Graphics2D, text: String): LineNumberLayout {
    val layoutService = FontLayoutService.getInstance()
    val width = layoutService.stringWidth(g.fontMetrics, text)
    val font = g.font
    if (!font.hasLayoutAttributes() || !isPrintableAscii(text)) {
      return LineNumberLayout(width, null)
    }
    val chars = text.toCharArray()
    val glyphs = layoutService.layoutGlyphVector(font, g.fontRenderContext, chars, 0, chars.size, false)
    return LineNumberLayout(width, glyphs)
  }

  private fun validate(g: Graphics2D) {
    val font = g.font
    val fontRenderContext = g.fontRenderContext
    val layoutService = FontLayoutService.getInstance()
    if (font != this.font || fontRenderContext != this.fontRenderContext || layoutService !== this.layoutService) {
      layouts.clear()
      this.layoutService = layoutService
    }
    this.font = font
    this.fontRenderContext = fontRenderContext
  }

  private fun isPrintableAscii(text: String): Boolean {
    for (c in text) {
      if (c < ' ' || c > '~') {
        return false
      }
    }
    return true
  }
}

/**
 * The width of a line number text and its glyphs.
 * The glyphs are null when the font has no layout attributes or the text is not printable ASCII.
 */
private class LineNumberLayout(val width: Int, val glyphs: GlyphVector?)
