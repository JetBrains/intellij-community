// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl

import com.intellij.openapi.editor.impl.view.FontLayoutService
import java.awt.Font
import java.awt.Graphics2D
import java.awt.font.FontRenderContext

private const val MAX_TEXTS = 512

/**
 * Keeps the widths of the line number texts that one gutter paints.
 * A width stays valid while the font, the font render context and the font layout service of the paint stay the same.
 */
internal class LineNumberLayoutCache {
  private var font: Font? = null
  private var fontRenderContext: FontRenderContext? = null
  private var layoutService: FontLayoutService? = null
  private val widths: MutableMap<String, Int> = object : LinkedHashMap<String, Int>(16, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Int>): Boolean {
      return size > MAX_TEXTS
    }
  }

  /**
   * Returns the width of [text] in the font of [g], as [FontLayoutService.stringWidth] gives it.
   */
  fun width(g: Graphics2D, text: String): Int {
    validate(g)
    return widths.getOrPut(text) {
      FontLayoutService.getInstance().stringWidth(g.fontMetrics, text)
    }
  }

  /**
   * Drops the widths of all texts.
   * Call it when the font metrics can change while the font stays equal.
   */
  fun clear() {
    widths.clear()
  }

  private fun validate(g: Graphics2D) {
    val font = g.font
    val fontRenderContext = g.fontRenderContext
    val layoutService = FontLayoutService.getInstance()
    if (font != this.font || fontRenderContext != this.fontRenderContext || layoutService !== this.layoutService) {
      widths.clear()
      this.layoutService = layoutService
    }
    this.font = font
    this.fontRenderContext = fontRenderContext
  }
}
