// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl

import com.intellij.openapi.editor.CustomFoldRegion
import com.intellij.openapi.editor.FoldRegion
import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.openapi.editor.ex.DocumentText
import com.intellij.openapi.editor.ex.MarkupModelEx
import com.intellij.openapi.editor.ex.util.EditorUtil
import com.intellij.openapi.editor.impl.view.LineFontSizes
import com.intellij.openapi.editor.impl.view.LineRooms
import com.intellij.openapi.editor.impl.view.LineRooms.LineRoom
import com.intellij.openapi.editor.impl.view.LineRooms.VisualLineMapping
import com.intellij.openapi.util.text.StringUtil
import com.intellij.util.DocumentEventUtil
import com.intellij.util.concurrency.annotations.RequiresEdt
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.TestOnly
import java.util.TreeMap
import kotlin.math.roundToInt

/**
 * Computes the headroom and the footroom of the tall lines of one editor, and publishes them in the view snapshot, see [LineRooms].
 * They are the part of the padding above and below a visual line that larger text adds,
 * see [com.intellij.openapi.editor.Editor.visualLineToYRange].
 *
 * A highlighter with a [com.intellij.openapi.editor.markup.FontSizeEm] above 1 em makes the logical lines of its text taller.
 * Each visual line of these logical lines gets the headroom and the footroom.
 * The headroom is the glyph ascent of the editor font times the font size in em, minus the ascent of the text row.
 * The footroom is the same for the descent.
 * The largest font size in em that a highlighter forces on a logical line gives its headroom and footroom.
 * A higher highlighter with a smaller size on the same text does not reduce them, see [com.intellij.openapi.editor.markup.FontSizeEm].
 * When the font families are off, the text keeps the editor font size, and the lines keep their height.
 *
 * The editor computes the rooms on an event and publishes them before the event ends, so a reader only looks them up.
 * The editor keeps the largest font size in em of each logical line, and the rooms keep the visual lines of these logical lines.
 * A highlighter change reads the font sizes in em of its lines again when it can change them, see [rebuild].
 * A document change updates only the tall lines of the text that the change and its soft wraps touch, see [documentChanged].
 * A fold batch updates only the tall lines of the text that its changed fold regions and their soft wraps touch, see [foldProcessingEnded].
 * A soft wrap recalculation outside these events updates only the tall lines of the text that it touches, see [softWrapRecalculationEnded].
 * A settings change marks the rooms as outdated, see [invalidate]. The end of the settings change builds them, see [update].
 * A soft wrap change without a recalculated text also marks them as outdated. The end of the soft wrap recalculation builds them.
 *
 * Not thread-safe. Use it only on the EDT.
 */
@ApiStatus.Internal
class EditorLineMetrics(private val editor: EditorImpl) {
  private var fontSizes: LineFontSizes? = null // the largest font size in em of each tall line, or null until a read of all highlighters
  private var outdated = false // whether an event changed the rooms that the view snapshot holds, so that they wait for a build
  private var changeStartOffset = 0 // the start of the text that the current document change or fold batch and its soft wraps touch
  private var changeEndOffset = NO_CHANGE // the end of that text, or NO_CHANGE outside a document change and a fold batch
  private var foldBatch = false // whether the changed text belongs to a fold batch, see foldRegionChanged
  private var softWrapChangeStartOffset = 0 // the start of the text that a soft wrap recalculation outside these events touches
  private var softWrapChangeEndOffset = NO_CHANGE // the end of that text, or NO_CHANGE outside such a recalculation
  private var softWrapReparse = false // whether a soft wrap recalculation runs now
  private var buildCount = 0
  private var fontSizeReadCount = 0

  /**
   * Marks the rooms as outdated. The end of the current event builds them, see [update].
   */
  @RequiresEdt
  fun invalidate() {
    outdated = true
  }

  /**
   * Starts to collect the text that a document change touches, see [documentChanged].
   */
  @RequiresEdt
  fun beforeDocumentChange(event: DocumentEvent) {
    softWrapReparse = false
    foldBatch = false
    dropSoftWrapChange()
    if (event.document.isInBulkUpdate || DocumentEventUtil.isMoveInsertion(event)) {
      outdated = true
      changeEndOffset = NO_CHANGE
      return
    }
    changeStartOffset = event.offset
    changeEndOffset = event.offset + event.newLength
  }

  /**
   * Tells that a soft wrap recalculation starts.
   */
  @RequiresEdt
  fun softWrapReparseStarted() {
    softWrapReparse = true
  }

  /**
   * Tells that a soft wrap recalculation of the text from [startOffset] to [endOffset] ends.
   * In a document change or a fold batch, the text joins the changed text.
   * Outside these events, the text joins the text of the soft wrap recalculation, see [softWrapRecalculationEnded].
   */
  @RequiresEdt
  fun softWrapReparseEnded(startOffset: Int, endOffset: Int) {
    softWrapReparse = false
    if (changeEndOffset != NO_CHANGE) {
      changeStartOffset = minOf(changeStartOffset, startOffset)
      changeEndOffset = maxOf(changeEndOffset, endOffset)
      return
    }
    if (softWrapChangeEndOffset == NO_CHANGE) {
      softWrapChangeStartOffset = startOffset
      softWrapChangeEndOffset = endOffset
      return
    }
    softWrapChangeStartOffset = minOf(softWrapChangeStartOffset, startOffset)
    softWrapChangeEndOffset = maxOf(softWrapChangeEndOffset, endOffset)
  }

  /**
   * Tells that the soft wraps changed. The rooms become outdated, and the end of the soft wrap recalculation builds them.
   * A change inside a soft wrap recalculation keeps them, because the recalculation gives the changed text, see [softWrapReparseEnded].
   */
  @RequiresEdt
  fun softWrapsChanged() {
    if (!softWrapReparse) {
      outdated = true
    }
  }

  /**
   * Tells that all soft wrap recalculations end.
   * After a recalculation outside a document change and a fold batch, the tall lines of its text get their visual lines again.
   * The tall lines after that text move by the change of the visual line count.
   * Outdated rooms get a build.
   * In a document change or a fold batch, the end of that event updates the tall lines instead.
   */
  @RequiresEdt
  fun softWrapRecalculationEnded() {
    if (editor.document.isInBulkUpdate || editor.inlayModel.isInBatchMode) {
      dropSoftWrapChange()
      return
    }
    if (softWrapChangeEndOffset == NO_CHANGE) {
      update()
      return
    }
    // a soft wrap recalculation that waits for the next mapping runs now, so its text joins the text of this recalculation
    editor.softWrapModel.prepareToMapping()
    val text = editor.document.documentText
    val changeStart = softWrapChangeStartOffset
    val changeEnd = softWrapChangeEndOffset
    softWrapChangeEndOffset = NO_CHANGE
    val oldRooms = currentRooms()
    val oldFontSizes = fontSizes
    if (changeEnd == NO_CHANGE) {
      return
    }
    if (oldRooms == null || oldFontSizes == null) {
      update()
      return
    }
    updateVisualLines(text, oldRooms, oldFontSizes, changeStart, changeEnd)
  }

  /**
   * Tells that [region] changes its state in a fold batch.
   * Outside a document change, the text of the region joins the changed text of the fold batch, see [foldProcessingEnded].
   * In a document change, and for an invalid region, the rooms become outdated.
   */
  @RequiresEdt
  fun foldRegionChanged(region: FoldRegion) {
    if (!region.isValid || (changeEndOffset != NO_CHANGE && !foldBatch)) {
      outdated = true
      return
    }
    if (foldBatch) {
      changeStartOffset = minOf(changeStartOffset, region.startOffset)
      changeEndOffset = maxOf(changeEndOffset, region.endOffset)
      return
    }
    dropSoftWrapChange()
    foldBatch = true
    changeStartOffset = region.startOffset
    changeEndOffset = region.endOffset
  }

  /**
   * Tells that a fold batch ends.
   * After a fold batch outside a document change, the tall lines of the changed text get their visual lines again.
   * The tall lines after that text move by the change of the visual line count.
   * A fold batch without a changed fold region keeps the rooms, and builds them only when an event marked them as outdated.
   * In a document change or a bulk update, the rooms become outdated, and the end of that event builds them.
   */
  @RequiresEdt
  fun foldProcessingEnded(documentChangeInProgress: Boolean) {
    if (documentChangeInProgress || editor.document.isInBulkUpdate) {
      endFoldBatch()
      outdated = true
      return
    }
    // a soft wrap recalculation that waits for the next mapping runs now, so its text joins the changed text of the fold batch
    editor.softWrapModel.prepareToMapping()
    val text = editor.document.documentText
    val changeStart = changeStartOffset
    val changeEnd = changeEndOffset
    val changedFolds = endFoldBatch()
    val oldRooms = currentRooms()
    val oldFontSizes = fontSizes
    if (!changedFolds || oldRooms == null || oldFontSizes == null) {
      update()
      return
    }
    updateVisualLines(text, oldRooms, oldFontSizes, changeStart, changeEnd)
  }

  /**
   * Applies a document change to the font sizes in em of the logical lines and to the visual lines of the tall lines.
   * The lines after the change keep their font sizes in em.
   * The highlighters of the changed lines give the font sizes in em of these lines.
   * The tall lines of the text that the change and its soft wraps touch get their visual lines again.
   * The tall lines before that text keep their visual lines, and the tall lines after it move by the change of the visual line count.
   * A change in a bulk update, a move of text and a soft wrap change without a range mark the rooms as outdated instead.
   */
  @RequiresEdt
  fun documentChanged(event: DocumentEvent) {
    val changeStart = changeStartOffset
    val changeEnd = changeEndOffset
    changeEndOffset = NO_CHANGE
    val oldFontSizes = fontSizes
    val oldRooms = currentRooms()
    outdated = true
    val document = event.document
    if (document.isInBulkUpdate) {
      fontSizes = null
      return
    }
    if (oldFontSizes == null) {
      return
    }
    val text = editor.document.documentText
    val firstLine = text.lineNumber(event.offset)
    val oldLastLine = firstLine + StringUtil.countNewLines(event.oldFragment)
    val newLastLine = firstLine + StringUtil.countNewLines(event.newFragment)
    val lineDelta = newLastLine - oldLastLine
    val newFontSizes = oldFontSizes.replace(firstLine, oldLastLine, lineDelta, readFontSizes(text, firstLine, newLastLine))
    fontSizes = newFontSizes
    if (oldRooms == null || changeEnd == NO_CHANGE) {
      return
    }
    val textLength = text.length()
    val dirtyFirstLine = minOf(firstLine, text.lineNumber(minOf(changeStart, textLength)))
    val dirtyLastLine = maxOf(newLastLine, text.lineNumber(minOf(changeEnd, textLength)))
    val newRooms = oldRooms.update(
      mapping = EditorVisualLineMapping(editor, text),
      fontSizes = newFontSizes,
      dirtyFirstLine = dirtyFirstLine,
      dirtyLastLine = dirtyLastLine,
      oldLastLine = oldLastLine,
      lineDelta = lineDelta,
      roomOf = ::roomFor,
    )
    publish(newRooms)
  }

  /**
   * Builds and publishes the rooms when an event marked them as outdated.
   * In a document change, a fold batch, a bulk update or an inlay batch, it does nothing, and the end of that event builds them.
   */
  @RequiresEdt
  fun update() {
    if (!outdated || !canBuildNow()) {
      return
    }
    // a soft wrap recalculation that waits for the next mapping runs now, and its end can build the rooms first
    editor.softWrapModel.prepareToMapping()
    if (outdated) {
      publish(build())
    }
  }

  /**
   * Reads the font sizes in em of all highlighters again, and builds the rooms now.
   *
   * @return whether the rooms differ from the published rooms
   */
  @RequiresEdt
  fun rebuild(): Boolean {
    fontSizes = null
    return buildAgain()
  }

  /**
   * Reads the font sizes in em of the logical lines from [startOffset] to [endOffset] again.
   * Then it updates the tall lines of these logical lines.
   * The range must hold the whole range of each changed highlighter.
   * Without [resizingHighlighterChanged], only a tall line of the range can change its font size in em.
   * So a range without a tall line keeps its font sizes in em, and the editor reads no highlighters for it.
   * When the font sizes in em stay the same, the rooms stay too.
   *
   * @param resizingHighlighterChanged whether a changed highlighter has a font size in em
   * @return whether the rooms differ from the published rooms
   */
  @RequiresEdt
  fun rebuild(startOffset: Int, endOffset: Int, resizingHighlighterChanged: Boolean): Boolean {
    val oldFontSizes = fontSizes ?: return buildAgain()
    val text = editor.document.documentText
    val firstLine = text.lineNumber(startOffset)
    val lastLine = text.lineNumber(maxOf(startOffset, endOffset))
    val newFontSizes = if (resizingHighlighterChanged || oldFontSizes.hasLineIn(firstLine, lastLine)) {
      oldFontSizes.replace(firstLine, lastLine, 0, readFontSizes(text, firstLine, lastLine))
    } else {
      oldFontSizes
    }
    val oldRooms = currentRooms()
    if (newFontSizes === oldFontSizes && oldRooms != null) {
      return false
    }
    fontSizes = newFontSizes
    val mapping = EditorVisualLineMapping(editor, text)
    if (oldRooms == null || oldRooms.visibleLineCount != mapping.visibleLineCount) {
      return buildAgain()
    }
    val newRooms = oldRooms.update(
      mapping = mapping,
      fontSizes = newFontSizes,
      dirtyFirstLine = firstLine,
      dirtyLastLine = lastLine,
      oldLastLine = lastLine,
      lineDelta = 0,
      roomOf = ::roomFor,
    )
    publish(newRooms)
    return newRooms != oldRooms
  }

  /**
   * Gives how many times the editor built the rooms of all tall lines.
   * An update of the tall lines of a change does not count, see [documentChanged].
   */
  @TestOnly
  fun getBuildCount(): Int {
    return buildCount
  }

  /**
   * Gives how many times the editor read the font sizes in em of some logical lines from the highlighters.
   * A build of all tall lines does not count, see [getBuildCount].
   */
  @TestOnly
  fun getFontSizeReadCount(): Int {
    return fontSizeReadCount
  }

  /**
   * Gives the published rooms, or null when an event marked them as outdated.
   */
  private fun currentRooms(): LineRooms? {
    if (outdated) {
      return null
    }
    return editor.view.lineRooms
  }

  /**
   * Tells whether a build can map offsets to visual lines now.
   * In a document change and a fold batch, the changed text is not known yet.
   * In a bulk update and an inlay batch, the editor maps no offsets.
   */
  private fun canBuildNow(): Boolean {
    return changeEndOffset == NO_CHANGE &&
           !editor.isDocumentChangeInProgress &&
           !editor.document.isInBulkUpdate &&
           !editor.inlayModel.isInBatchMode
  }

  private fun buildAgain(): Boolean {
    val oldRooms = editor.view.lineRooms
    val newRooms = build()
    publish(newRooms)
    return newRooms != oldRooms
  }

  private fun publish(newRooms: LineRooms) {
    outdated = false
    editor.view.publishLineRooms(newRooms)
  }

  /**
   * Gives the tall lines of [text] from [startOffset] to [endOffset] their visual lines again.
   * The change of that text must keep the logical lines. The tall lines after that text move by the change of the visual line count.
   */
  private fun updateVisualLines(
    text: DocumentText,
    oldRooms: LineRooms,
    oldFontSizes: LineFontSizes,
    startOffset: Int,
    endOffset: Int,
  ) {
    val textLength = text.length()
    val firstLine = text.lineNumber(minOf(startOffset, textLength))
    val lastLine = text.lineNumber(minOf(endOffset, textLength))
    val newRooms = oldRooms.update(
      mapping = EditorVisualLineMapping(editor, text),
      fontSizes = oldFontSizes,
      dirtyFirstLine = firstLine,
      dirtyLastLine = lastLine,
      oldLastLine = lastLine,
      lineDelta = 0,
      roomOf = ::roomFor,
    )
    publish(newRooms)
  }

  /**
   * Ends the fold batch, see [foldRegionChanged].
   *
   * @return whether the fold batch changed a fold region
   */
  private fun endFoldBatch(): Boolean {
    if (!foldBatch) {
      return false
    }
    foldBatch = false
    changeEndOffset = NO_CHANGE
    return true
  }

  /**
   * Marks the rooms as outdated when a soft wrap recalculation outside a document change and a fold batch did not end.
   */
  private fun dropSoftWrapChange() {
    if (softWrapChangeEndOffset == NO_CHANGE) {
      return
    }
    softWrapChangeEndOffset = NO_CHANGE
    outdated = true
  }

  private fun build(): LineRooms {
    buildCount++
    editor.softWrapModel.prepareToMapping()
    val text = editor.document.documentText
    val lineFontSizes = fontSizes ?: readAllFontSizes(text).also { fontSizes = it }
    val roomByEm = HashMap<Float, LineRoom>()
    return LineRooms.create(EditorVisualLineMapping(editor, text), lineFontSizes) { em ->
      roomByEm.getOrPut(em) { roomFor(em) }
    }
  }

  /**
   * Gives the room that glyphs of [em] em need beyond the text row on each side.
   * When the editor shows no font size in em, the glyphs need no room.
   * See [com.intellij.openapi.editor.impl.view.EditorView.resizesText].
   */
  private fun roomFor(em: Float): LineRoom {
    if (!editor.view.resizesText()) {
      return LineRoom(0, 0)
    }
    val glyphAscent = editor.view.glyphAscent
    val glyphDescent = editor.view.glyphDescent
    val ascent = editor.ascent
    val descent = editor.lineHeight - ascent
    val resizedAscent = (glyphAscent * em).roundToInt()
    val resizedDescent = ((glyphAscent + glyphDescent) * em).roundToInt() - resizedAscent
    return LineRoom(maxOf(0, resizedAscent - ascent), maxOf(0, resizedDescent - descent))
  }

  private fun readAllFontSizes(text: DocumentText): LineFontSizes {
    val ems = TreeMap<Int, Float>()
    addResizingHighlighters(text, editor.markupModel, 0, text.length(), 0, Int.MAX_VALUE, ems)
    addResizingHighlighters(text, editor.filteredDocumentMarkupModel, 0, text.length(), 0, Int.MAX_VALUE, ems)
    return LineFontSizes.of(ems)
  }

  /**
   * Gives the largest font size in em of each logical line of [text] from [firstLine] to [lastLine] that a highlighter sets.
   */
  private fun readFontSizes(text: DocumentText, firstLine: Int, lastLine: Int): TreeMap<Int, Float> {
    fontSizeReadCount++
    val ems = TreeMap<Int, Float>()
    val lineCount = text.lineCount()
    if (lineCount == 0) {
      return ems
    }
    val startOffset = text.lineStartOffset(minOf(firstLine, lineCount - 1))
    val endOffset = text.lineEndOffset(minOf(lastLine, lineCount - 1))
    addResizingHighlighters(text, editor.markupModel, startOffset, endOffset, firstLine, lastLine, ems)
    addResizingHighlighters(text, editor.filteredDocumentMarkupModel, startOffset, endOffset, firstLine, lastLine, ems)
    return ems
  }

  /**
   * Puts the largest font size in em of each logical line of [text] from [firstLine] to [lastLine] into [ems].
   * It reads the highlighters of [markupModel] that overlap the range from [startOffset] to [endOffset].
   * A highlighter makes taller the lines of the text that the paint resizes with it: the lines of its affected area,
   * see [com.intellij.openapi.editor.ex.RangeHighlighterEx.getAffectedAreaStartOffset].
   * A highlighter after the line end and an empty highlighter resize no text, so they make no line taller.
   */
  private fun addResizingHighlighters(
    text: DocumentText,
    markupModel: MarkupModelEx,
    startOffset: Int,
    endOffset: Int,
    firstLine: Int,
    lastLine: Int,
    ems: TreeMap<Int, Float>,
  ) {
    markupModel.overlappingTextFontsIterator(startOffset, endOffset).use { iterator ->
      for (highlighter in iterator) {
        val em = highlighter.forcedFontSizeEm?.value() ?: continue
        if (em <= 1f || !highlighter.isValid || highlighter.isAfterEndOfLine) {
          continue
        }
        val textStart = highlighter.affectedAreaStartOffset
        val textEnd = highlighter.affectedAreaEndOffset
        if (textStart >= textEnd) {
          continue
        }
        val highlighterFirstLine = maxOf(firstLine, text.lineNumber(textStart))
        val highlighterLastLine = minOf(lastLine, text.lineNumber(textEnd - 1))
        for (line in highlighterFirstLine..highlighterLastLine) {
          ems.merge(line, em) { old, other -> maxOf(old, other) }
        }
      }
    }
  }

  /**
   * The visual lines of the logical lines of [text], the current text of the document of [editor].
   * One computation of the rooms reads one text, so all its lines and offsets belong to that text.
   */
  private class EditorVisualLineMapping(private val editor: EditorImpl, private val text: DocumentText) : VisualLineMapping {
    override val lineCount: Int
      get() = text.lineCount()

    override val visibleLineCount: Int
      get() = editor.view.getVisibleLineCount(text)

    /**
     * A custom fold region hides the line. A region that starts before the line hides it when the region also covers the line end.
     * A region that starts at the line start shows its placeholder on the line.
     */
    override fun isHidden(line: Int): Boolean {
      val start = text.lineStartOffset(line)
      val collapsed = editor.foldingModel.getCollapsedRegionAtOffset(start) ?: return false
      if (collapsed is CustomFoldRegion) {
        return true
      }
      return collapsed.startOffset < start && collapsed.endOffset >= text.lineEndOffset(line)
    }

    override fun firstVisualLine(line: Int): Int {
      return editor.view.offsetToVisualLine(text, text.lineStartOffset(line), line, false)
    }

    override fun lastVisualLine(line: Int): Int {
      return editor.view.offsetToVisualLine(text, text.lineEndOffset(line), line, false)
    }

    override fun firstJoinedLine(line: Int): Int {
      val start = EditorUtil.getNotFoldedLineStartOffset(text, editor.foldingModel, text.lineStartOffset(line), false)
      return text.lineNumber(start)
    }

    override fun lastJoinedLine(line: Int): Int {
      val end = EditorUtil.getNotFoldedLineEndOffset(text, editor.foldingModel, text.lineEndOffset(line), false)
      return text.lineNumber(end)
    }
  }

  private companion object {
    const val NO_CHANGE = -1
  }
}
