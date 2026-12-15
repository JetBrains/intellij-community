// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.util.ui.html

import org.jetbrains.annotations.ApiStatus
import java.awt.Font
import javax.swing.SizeRequirements
import javax.swing.text.Element
import javax.swing.text.GlyphView
import javax.swing.text.StyleConstants
import javax.swing.text.View
import javax.swing.text.html.CSS
import javax.swing.text.html.HTML
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * The paragraph view of [com.intellij.util.ui.ExtendableHTMLViewFactory.Extensions.WORD_WRAP].
 *
 * The size requirements let Swing wrap long words at character boundaries without imposing their width on the
 * paragraph. A paragraph outside a table cell has no minimum width, so it does not calculate one. A paragraph in a table
 * cell has the width of its widest word as its minimum width, up to [tableCellWordLimit]. The table then never makes a
 * column narrower than its widest word. Only a word wider than the limit can wrap at a character. A word ends at a
 * character of [endsWord], at a `<wbr>`, and at a forced break.
 *
 * Only a paragraph with a CSS size on the axis uses the Swing calculation, because that size replaces the calculated
 * one. The minimum stays 0, so a narrower pane makes the paragraph narrower.
 *
 * The preferred width is the width of the widest line between forced breaks, as in the Swing calculation. Swing asks
 * each child for its break weight over the complete child, and a text child then runs a break iterator over all its
 * text. Only a forced break matters here, and a forced break of text does not depend on the length. So the paragraph
 * asks a text child for its break weight at a zero length, and the text child answers without the break iterator. The
 * paragraph asks each other child at an unlimited length, as Swing does. The minimum width in a cell does not use the
 * break iterator either.
 *
 * The rows align by the alignment of the paragraph, for example by its CSS `text-align`, as in a Swing paragraph.
 */
@ApiStatus.Internal
open class WordWrapParagraphView(element: Element) : ParagraphViewEx(element) {
  /** Gives the alignment to the rows too. The rows of [ParagraphViewEx] align by [justification]. */
  override fun setJustification(j: Int) {
    super.setJustification(j)
    justification = j
  }

  override fun calculateMinorAxisRequirements(axis: Int, r: SizeRequirements?): SizeRequirements {
    val cssSize = if (axis == X_AXIS) CSS.Attribute.WIDTH else CSS.Attribute.HEIGHT
    if (attributes.getAttribute(cssSize) != null) {
      return super.calculateMinorAxisRequirements(axis, r).apply { minimum = 0 }
    }
    val font = paragraphFont()
    fontLineHeight = font?.let(::fontHeight)
    return (r ?: SizeRequirements()).apply {
      preferred = ceil(if (axis == X_AXIS) unwrappedWidth() else layoutPool.getPreferredSpan(axis)).toInt()
      minimum = if (axis == X_AXIS && font != null && isInTableCell(element)) {
        ceil(min(widestWord(), tableCellWordLimit(font).toFloat())).toInt().coerceAtMost(preferred)
      }
      else 0
      maximum = Int.MAX_VALUE
      alignment = 0.5f
    }
  }

  private fun unwrappedWidth(): Float {
    var widest = 0f
    var line = 0f
    for (index in 0 until layoutPool.viewCount) {
      val child = layoutPool.getView(index)
      line += child.getPreferredSpan(X_AXIS)
      if (child.isForcedBreak()) {
        widest = max(widest, line)
        line = 0f
      }
    }
    return max(widest, line)
  }

  /** The width of the widest word, the narrowest width at which no word wraps at a character. */
  private fun widestWord(): Float {
    var widest = 0f
    var word = 0f
    for (index in 0 until layoutPool.viewCount) {
      val child = layoutPool.getView(index)
      if (child is WbrView) {
        widest = max(widest, word)
        word = 0f
        continue
      }
      if (child !is GlyphView) {
        word += child.getPreferredSpan(X_AXIS)
        continue
      }
      val start = child.startOffset
      val end = child.endOffset
      val text = child.getText(start, end)
      var wordStart = start
      for (position in start until end) {
        if (!endsWord(text[position - start])) continue
        if (position > wordStart) word += child.getPartialSpan(wordStart, position)
        widest = max(widest, word)
        word = 0f
        wordStart = position + 1
      }
      word += when (wordStart) {
        // A child without a word end gives its full width, with the padding of an inline code span.
        start -> child.getPreferredSpan(X_AXIS)
        end -> 0f
        else -> child.getPartialSpan(wordStart, end)
      }
      if (child.isForcedBreak()) {
        widest = max(widest, word)
        word = 0f
      }
    }
    return max(widest, word)
  }

  private fun View.isForcedBreak(): Boolean =
    getBreakWeight(X_AXIS, 0f, if (this is GlyphView) 0f else Int.MAX_VALUE.toFloat()) >= ForcedBreakWeight

  companion object {
    /**
     * The widest word that keeps its width in a table cell with [font]. A table cell does not get narrower than its
     * widest word up to this width.
     */
    fun tableCellWordLimit(font: Font): Int = ceil(font.size2D * TABLE_CELL_WORD_LIMIT_EMS).toInt()
  }
}

private const val TABLE_CELL_WORD_LIMIT_EMS = 16

/**
 * `true` when [character] ends a word of a table cell, whose width is the minimum width of the cell.
 *
 * A word of a table cell ends at each white space, and also at a no-break space and at a zero width space. A row does
 * not break at a no-break space. So a word of a table cell can be shorter than the text between two break spots of a
 * row. The difference is on purpose: the row rule here would make some columns wider.
 */
private fun endsWord(character: Char): Boolean =
  Character.isWhitespace(character) || Character.isSpaceChar(character) || character == WORD_BREAK_SPACE

private const val WORD_BREAK_SPACE: Char = '\u200B'

private fun isInTableCell(element: Element): Boolean =
  generateSequence(element.parentElement) { it.parentElement }.any {
    val tag = it.attributes.getAttribute(StyleConstants.NameAttribute)
    tag == HTML.Tag.TD || tag == HTML.Tag.TH
  }
