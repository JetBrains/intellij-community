// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.markdown.frontend.editor.livepreview

import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.openapi.editor.event.DocumentListener
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.editor.impl.EditorImpl
import com.intellij.openapi.editor.markup.FontSizeEm
import com.intellij.openapi.editor.markup.HighlighterLayer
import com.intellij.openapi.editor.markup.HighlighterTargetArea
import com.intellij.openapi.editor.markup.RangeHighlighter
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.openapi.util.TextRange
import com.intellij.util.text.CharArrayUtil
import org.intellij.plugins.markdown.editor.livepreview.MarkdownLivePreviewSpec
import org.intellij.plugins.markdown.editor.livepreview.toTextRange
import java.awt.Font

/**
 * Shows each heading as editor text: bold, in the default foreground, and in the font size of the heading of the JCEF preview.
 * The links of a heading keep their link color. A revealed link has the heading font size too, with its brackets and its destination.
 * The text keeps its font size while a caret reveals the heading, so the line keeps its height.
 * A change of the headings updates the line heights at once, in the same editor update as the folds.
 * Until a caret touches the heading line, folds hide the `#` markers before the text and the closing `#` markers after it.
 * A typed line break leaves the heading text on the heading line at once, so the new line keeps the body font size.
 */
internal class MarkdownLivePreviewHeadingRenderer(private val editor: EditorEx) : MarkdownLivePreviewElementRenderer {
  private var headings = emptyList<List<RangeHighlighter>>() // the highlighters of the text runs of each heading, in the text order

  init {
    editor.document.addDocumentListener(object : DocumentListener {
      override fun documentChanged(event: DocumentEvent) {
        if (!event.document.isInBulkUpdate && event.newFragment.contains('\n')) {
          keepTextRunsOnHeadingLines(event)
        }
      }
    }, this)
  }

  override fun presentation(spec: MarkdownLivePreviewSpec): List<MarkdownLivePreviewFold> {
    val heading = spec as MarkdownLivePreviewSpec.Heading
    return headingMarkers(editor.document.immutableCharSequence, heading.range.toTextRange()).map { MarkdownLivePreviewTextFold(it) }
  }

  override fun documentChanged() = Unit

  override fun reconcile(presentation: MarkdownLivePreviewPresentation?) {
    var changed = false
    val oldRuns = HashMap<TextRange, RangeHighlighter>()
    for (highlighter in headings.flatten()) {
      if (!highlighter.isValid || oldRuns.putIfAbsent(highlighter.textRange, highlighter) != null) {
        highlighter.dispose()
        changed = true
      }
    }
    val newHeadings = ArrayList<List<RangeHighlighter>>()
    val text = editor.document.immutableCharSequence
    for (element in presentation?.elements.orEmpty()) {
      val heading = element.spec as? MarkdownLivePreviewSpec.Heading ?: continue
      val range = headingTextRange(text, heading.range.toTextRange()) ?: continue
      val runs = LinkedHashMap<TextRange, TextAttributes>()
      addTextRuns(heading, range, runs)
      val highlighters = ArrayList<RangeHighlighter>()
      for ([runRange, attributes] in runs) {
        val old = oldRuns.remove(runRange)
        if (old != null && old.getTextAttributes(null) == attributes) {
          highlighters.add(old)
        } else {
          old?.dispose()
          highlighters.add(addTextRun(runRange.startOffset, runRange.endOffset, attributes))
          changed = true
        }
      }
      newHeadings.add(highlighters)
    }
    for (highlighter in oldRuns.values) {
      highlighter.dispose()
      changed = true
    }
    val carets = editor.caretModel.allCarets
    for (highlighter in newHeadings.flatten()) {
      val greedy = carets.any { it.selectionStart <= highlighter.endOffset && highlighter.startOffset <= it.selectionEnd }
      highlighter.isGreedyToLeft = greedy
      highlighter.isGreedyToRight = greedy
    }
    headings = newHeadings
    if (changed) {
      (editor as? EditorImpl)?.applyPendingHighlighterChanges()
    }
  }

  override fun dispose() {
    for (highlighter in headings.flatten()) {
      highlighter.dispose()
    }
    headings = emptyList()
  }

  /**
   * Keeps the text runs of each heading that [event] touches on the heading line.
   * A greedy text run grows over a line break that a caret types at its end, or in it.
   * The heading line is the line of the first character of the heading, so a line break before it moves the heading down.
   * The line heights follow in the same document change.
   */
  private fun keepTextRunsOnHeadingLines(event: DocumentEvent) {
    val changeStart = event.offset
    val changeEnd = event.offset + event.newLength
    val document = event.document
    val newHeadings = ArrayList<List<RangeHighlighter>>()
    var changed = false
    for (heading in headings) {
      val [runs, invalidRuns] = heading.partition { it.isValid }
      invalidRuns.forEach { it.dispose() }
      changed = changed || invalidRuns.isNotEmpty()
      val touched = runs.isNotEmpty() &&
                    runs.first().startOffset <= changeEnd &&
                    changeStart <= runs.last().endOffset
      if (!touched) {
        newHeadings.add(runs)
        continue
      }
      val firstRunStart = runs.first().startOffset
      val headingStart = if (firstRunStart == changeStart) changeEnd else firstRunStart
      val line = document.getLineNumber(headingStart)
      val lineStart = document.getLineStartOffset(line)
      val lineEnd = document.getLineEndOffset(line)
      val keptRuns = runs.mapNotNull { keepTextRunOnLine(it, lineStart, lineEnd) }
      changed = changed || keptRuns != runs
      newHeadings.add(keptRuns)
    }
    headings = newHeadings
    if (changed) {
      (editor as? EditorImpl)?.applyPendingHighlighterChanges()
    }
  }

  /**
   * Gives the part of the text run [run] from [lineStart] to [lineEnd]. A part replaces the run, and an empty part removes it.
   */
  private fun keepTextRunOnLine(run: RangeHighlighter, lineStart: Int, lineEnd: Int): RangeHighlighter? {
    val start = maxOf(run.startOffset, lineStart)
    val end = minOf(run.endOffset, lineEnd)
    if (start == run.startOffset && end == run.endOffset) {
      return run
    }
    val attributes = run.getTextAttributes(null)
    val greedyToLeft = run.isGreedyToLeft
    val greedyToRight = run.isGreedyToRight
    run.dispose()
    if (start >= end || attributes == null) {
      return null
    }
    val part = addTextRun(start, end, attributes)
    part.isGreedyToLeft = greedyToLeft
    part.isGreedyToRight = greedyToRight
    return part
  }

  private fun addTextRun(start: Int, end: Int, attributes: TextAttributes): RangeHighlighter {
    return editor.markupModel.addRangeHighlighter(start, end, HEADING_LAYER, attributes, HighlighterTargetArea.EXACT_RANGE)
  }

  /**
   * Puts the text runs of [heading] in [range] into [runs], with their attributes.
   * A link of the heading is a run of its own, so that it keeps its link color.
   */
  private fun addTextRuns(heading: MarkdownLivePreviewSpec.Heading, range: TextRange, runs: MutableMap<TextRange, TextAttributes>) {
    var start = range.startOffset
    for (link in heading.linkRanges.map { it.toTextRange() }.sortedBy { it.startOffset }) {
      val linkStart = link.startOffset.coerceIn(start, range.endOffset)
      val linkEnd = link.endOffset.coerceIn(linkStart, range.endOffset)
      if (start < linkStart) {
        runs[TextRange(start, linkStart)] = headingAttributes(heading.level, defaultForeground = true)
      }
      if (linkStart < linkEnd) {
        runs[TextRange(linkStart, linkEnd)] = headingAttributes(heading.level, defaultForeground = false)
      }
      start = linkEnd
    }
    if (start < range.endOffset) {
      runs[TextRange(start, range.endOffset)] = headingAttributes(heading.level, defaultForeground = true)
    }
  }

  /**
   * Gives the attributes of a text run of a heading of [level]: bold and in the font size of the heading of the JCEF preview.
   * With [defaultForeground], the run also gets the default foreground of the editor.
   */
  private fun headingAttributes(level: Int, defaultForeground: Boolean): TextAttributes {
    val attributes = TextAttributes()
    attributes.fontType = Font.BOLD
    if (defaultForeground) {
      attributes.foregroundColor = editor.colorsScheme.defaultForeground
    }
    attributes.fontSizeEm = headingFontSize(level)
    return attributes
  }
}

/**
 * Gives the range of the heading on the heading line [line], from its first `#` marker or its first character to the line end.
 * The quote markers before a quoted heading stay outside, so they keep the width of the other quoted lines.
 */
private fun headingTextRange(text: CharSequence, line: TextRange): TextRange? {
  if (line.endOffset > text.length) {
    return null
  }
  val start = CharArrayUtil.shiftForward(text, line.startOffset, line.endOffset, " \t>")
  if (start >= line.endOffset) {
    return null
  }
  return TextRange(start, line.endOffset)
}

/**
 * Gives the ranges of the markers of the ATX heading on the heading line [line]: the opening `#` markers with the spaces after them,
 * and the closing `#` markers with the spaces before them. A Setext heading has no markers on its line.
 * A Setext heading can start with a `#` that is text. No space follows this `#`.
 */
private fun headingMarkers(text: CharSequence, line: TextRange): List<TextRange> {
  val heading = headingTextRange(text, line) ?: return emptyList()
  val start = heading.startOffset
  val end = heading.endOffset
  if (text[start] != '#') {
    return emptyList()
  }
  val openingEnd = CharArrayUtil.shiftForward(text, start, end, "#")
  val contentStart = CharArrayUtil.shiftForward(text, openingEnd, end, " \t")
  if (contentStart >= end || contentStart == openingEnd) {
    return emptyList()
  }
  val markers = ArrayList<TextRange>()
  markers.add(TextRange(start, contentStart))
  val contentEnd = CharArrayUtil.shiftBackward(text, contentStart, end - 1, " \t") + 1
  val closingStart = CharArrayUtil.shiftBackward(text, contentStart, contentEnd - 1, "#") + 1
  if (closingStart in contentStart + 1..<contentEnd && text[closingStart - 1] in " \t") {
    markers.add(TextRange(CharArrayUtil.shiftBackward(text, contentStart, closingStart - 1, " \t") + 1, end))
  }
  return markers
}

/**
 * The layer of the heading text: above the Markdown syntax highlights, so that the default foreground of a heading wins.
 */
private const val HEADING_LAYER = HighlighterLayer.ADDITIONAL_SYNTAX + 1

/**
 * The font sizes in em of the headings of levels 1, 2 and 3: the heading sizes of the JCEF preview style sheet.
 * The other levels have the body font size.
 */
private val HEADING_FONT_SIZES = listOf(FontSizeEm.of(2.2f), FontSizeEm.of(1.8f), FontSizeEm.of(1.3f))

/**
 * Gives the font size in em of a heading of [level], see [HEADING_FONT_SIZES], or null for the body font size.
 */
private fun headingFontSize(level: Int): FontSizeEm? {
  return HEADING_FONT_SIZES.getOrNull(level - 1)
}
