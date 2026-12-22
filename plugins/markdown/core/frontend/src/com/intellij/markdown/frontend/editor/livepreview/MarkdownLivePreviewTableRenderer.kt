// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.markdown.frontend.editor.livepreview

import com.intellij.codeInsight.lookup.LookupManager
import com.intellij.markdown.frontend.editor.tables.ui.alignment.MarkdownTableAlignmentController
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.editor.Caret
import com.intellij.openapi.editor.DefaultLanguageHighlighterColors
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorCustomElementRenderer
import com.intellij.openapi.editor.FoldRegion
import com.intellij.openapi.editor.HighlighterColors
import com.intellij.openapi.editor.Inlay
import com.intellij.openapi.editor.InlayProperties
import com.intellij.openapi.editor.actionSystem.EditorActionHandler
import com.intellij.openapi.editor.event.CaretEvent
import com.intellij.openapi.editor.event.CaretListener
import com.intellij.openapi.editor.event.EditorMouseEvent
import com.intellij.openapi.editor.event.EditorMouseListener
import com.intellij.openapi.editor.event.EditorMouseMotionListener
import com.intellij.openapi.editor.event.VisibleAreaListener
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.editor.ex.util.EditorScrollingPositionKeeper
import com.intellij.openapi.editor.ex.util.EditorUtil
import com.intellij.openapi.editor.impl.FoldingKeys
import com.intellij.openapi.editor.impl.SoftWrapModelImpl
import com.intellij.openapi.editor.markup.HighlighterLayer
import com.intellij.openapi.editor.markup.HighlighterTargetArea
import com.intellij.openapi.editor.markup.RangeHighlighter
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.Key
import com.intellij.openapi.util.TextRange
import org.intellij.plugins.markdown.editor.LIVE_PREVIEW_TABLES_WRAP
import org.intellij.plugins.markdown.editor.findTableLines
import org.intellij.plugins.markdown.editor.livepreview.MarkdownLivePreviewSpec
import org.intellij.plugins.markdown.editor.livepreview.MarkdownLivePreviewSpec.TableRowKind
import org.intellij.plugins.markdown.editor.livepreview.toTextRange
import org.intellij.plugins.markdown.ui.preview.accessor.MarkdownLinkOpener
import java.awt.Cursor
import java.awt.Font
import java.awt.Point
import javax.swing.SwingUtilities

/**
 * Shows each [MarkdownLivePreviewSpec.Table] as a [MarkdownLivePreviewTablePicture].
 * A table with a caret shows its source with gray borders, and a spacer below it keeps the height of the picture.
 * A table without a picture also shows its source with gray borders.
 * This happens before the editor has a size, or when the folding model refuses the fold of the picture.
 */
internal class MarkdownLivePreviewTableRenderer(private val editor: EditorEx) : MarkdownLivePreviewElementRenderer {
  private var grayMarks = emptyList<RangeHighlighter>()
  private var pictures = emptyList<PicturedTable>()
  private val spacers = LinkedHashMap<Inlay<*>, SpacerKey>()
  /** The pictures of the tables by their source text, so an edit outside a table keeps its picture. A picture measures its text once. */
  private var pictureCache = HashMap<PictureKey, MarkdownLivePreviewTablePicture>()
  /** The pictures of the last reconcile by the lines of their tables, while the document stays the same. */
  private var picturesByLines = HashMap<TextRange, MarkdownLivePreviewTablePicture>()
  private var picturesByLinesStamp = -1L
  /** The presentation of [picturesByLines]. New specs of the same document can conceal other ranges. */
  private var picturesByLinesPresentation: MarkdownLivePreviewPresentation? = null
  private val linksByOffset = HashMap<Int, MarkdownLivePreviewSpec.Conceal>()
  /** The state of the editor at the last alignment refresh for the revealed tables. */
  private var alignedState: Any? = null
  /** The folds of the pictured tables that a click or a key reveals. The tables show their source before the caret moves into them. */
  private var revealingFolds = emptySet<FoldRegion>()
  /** The fold ranges of the tables that show their source after Delete or Backspace at their edges, while the caret and the document stay. */
  private var heldReveals = emptySet<TextRange>()
  private var heldRevealsStamp = -1L
  /** True while [moveVertically] moves the carets, so the carets keep their [VERTICAL_X]. */
  private var movingVertically = false
  /** The pictures that [prepareFolds] chose for the next [reconcile]. */
  private var pendingUpdate: PictureUpdate? = null

  init {
    editor.putUserData(TABLE_RENDERER, this)
    editor.addEditorMouseListener(object : EditorMouseListener {
      private var pressedLink: TableHit? = null

      override fun mousePressed(event: EditorMouseEvent) {
        pressedLink = event.singleClickHit()?.takeIf { it.link != null }
        if (pressedLink != null) {
          event.consume()
          return
        }
        val mouse = event.mouseEvent
        if (event.isConsumed || !SwingUtilities.isLeftMouseButton(mouse) || mouse.isShiftDown || event.inlay != null) return
        moveCaretToClickedLineEnd(event)
      }

      override fun mouseReleased(event: EditorMouseEvent) {
        val hit = pressedLink ?: return
        pressedLink = null
        event.consume()
        if (!SwingUtilities.isLeftMouseButton(event.mouseEvent) || event.tableHit() != hit) return
        MarkdownLinkOpener.getInstance().openLink(editor.project, hit.link?.linkDestination ?: return, editor.virtualFile)
      }

      override fun mouseExited(event: EditorMouseEvent) {
        hoveredInlay = null
      }
    }, this)
    editor.addEditorMouseMotionListener(object : EditorMouseMotionListener {
      override fun mouseMoved(event: EditorMouseEvent) {
        hoveredInlay = if (event.tableHit()?.link != null) event.inlay else null
      }
    }, this)
    editor.caretModel.addCaretListener(object : CaretListener {
      override fun caretPositionChanged(event: CaretEvent) {
        heldReveals = emptySet()
        // Only Up and Down keep the x of a caret. A click, another key or an edit drops it.
        if (!movingVertically) event.caret.putUserData(VERTICAL_X, null)
        if (MarkdownLivePreviewReconciler.getExisting(editor)?.isMouseSelecting != true) revealUnderCaret()
      }
    }, this)
    editor.scrollingModel.addVisibleAreaListener(VisibleAreaListener { event ->
      // A new editor reconciles the specs of its first pass, so only a later change of the width needs a reconcile.
      val old = event.oldRectangle ?: return@VisibleAreaListener
      if (old.width == event.newRectangle.width) return@VisibleAreaListener
      MarkdownLivePreviewReconciler.getExisting(editor)?.scheduleReconcile()
    }, this)
  }

  private var hoveredInlay: Inlay<*>? = null
    set(value) {
      if (field === value) return
      field = value
      editor.setCustomCursor(this, if (value != null) Cursor.getPredefinedCursor(Cursor.HAND_CURSOR) else null)
    }

  private fun removeInlay(inlay: Inlay<*>) {
    if (inlay === hoveredInlay) hoveredInlay = null
    Disposer.dispose(inlay)
  }

  private data class TableHit(val fold: FoldRegion, val offset: Int, val link: MarkdownLivePreviewSpec.Conceal?)

  private fun EditorMouseEvent.singleClickHit(): TableHit? {
    val mouse = mouseEvent
    if (isConsumed || !SwingUtilities.isLeftMouseButton(mouse) || mouse.clickCount != 1 || mouse.isShiftDown) return null
    return tableHit()
  }

  private fun EditorMouseEvent.tableHit(): TableHit? {
    val target = inlay ?: return null
    val table = pictures.firstOrNull { it.inlay == target && it.fold.isValid } ?: return null
    val bounds = target.bounds ?: return null
    val hit = table.picture.hitAt(Point(mouseEvent.x - bounds.x, mouseEvent.y - bounds.y))
    val link = hit?.linkOffset?.let { linksByOffset[table.lines.startOffset + it] }
    return TableHit(table.fold, hit?.offset ?: 0, link)
  }

  /**
   * A click outside a link moves the caret to the source of the clicked cell.
   * The table shows its source first, and then the caret moves.
   * The scrolling keeper of the reconciler holds the caret line in place.
   * A caret inside the fold has the y of the line above the table, so a caret that moves first scrolls the editor.
   * The fold follows the edits, so it gives the start of the table lines also before the next spec set.
   */
  fun moveCaretToClickedCell(event: EditorMouseEvent) {
    val hit = event.singleClickHit() ?: return
    if (hit.link != null) return
    event.consume()
    moveCaretToCell(hit.fold, hit.offset)
  }

  /**
   * A click to the right of the line above a pictured table would put the caret past the placeholder of the fold.
   * That is the end of the table. So the caret goes to the end of the line above, and the table keeps its picture.
   * A double or a triple click there selects nothing in the hidden table.
   */
  private fun moveCaretToClickedLineEnd(event: EditorMouseEvent) {
    val position = event.visualPosition
    val offset = editor.visualPositionToOffset(position)
    val fold = pictures.firstOrNull {
      val fold = it.fold
      fold.isValid && !fold.isExpanded && fold.startOffset > 0 && fold.endOffset == offset && editor.offsetToVisualLine(fold.startOffset, false) == position.line
    }?.fold ?: return
    event.consume()
    editor.caretModel.removeSecondaryCarets()
    editor.selectionModel.removeSelection()
    editor.caretModel.moveToOffset(fold.startOffset)
  }

  /**
   * Right at the end of the line above a pictured table would go past the placeholder of the fold, to the end of the table.
   * So the key shows the source of the table first, and the usual move puts the caret at the start of the table.
   */
  fun revealBeforeMoveRight(carets: List<Caret>, withSelection: Boolean) {
    val folds = carets.mapNotNullTo(LinkedHashSet()) { caret ->
      // Right without Shift only removes a selection, so the caret stays.
      if (!withSelection && caret.hasSelection()) return@mapNotNullTo null
      pictures.firstOrNull { it.fold.isValid && !it.fold.isExpanded && it.fold.startOffset > 0 && it.fold.startOffset == caret.offset }?.fold
    }
    if (folds.isNotEmpty()) reveal(folds)
  }

  private fun moveCaretToCell(fold: FoldRegion, offset: Int) {
    val linesStart = foldLines(fold).startOffset
    reveal(fold)
    editor.caretModel.removeSecondaryCarets()
    editor.selectionModel.removeSelection()
    editor.caretModel.moveToOffset(linesStart + offset)
    showCaret(linesStart)
  }

  /** Shows the source of the table under [fold] at once. */
  private fun reveal(fold: FoldRegion) = reveal(setOf(fold))

  /** Shows the sources of the tables under [folds] at once, in one reconcile. */
  private fun reveal(folds: Set<FoldRegion>) {
    revealingFolds = folds
    try {
      MarkdownLivePreviewReconciler.getExisting(editor)?.reconcileNow()
    }
    finally {
      revealingFolds = emptySet()
    }
    folds.forEach(::removePicture)
  }

  /**
   * Removes the picture of [fold] when a reconcile kept it.
   * The reconciler skips the specs of an older document, so right after an edit only this removal shows the source.
   * The next spec set keeps the source, because the caret or a held reveal is in the table.
   */
  private fun removePicture(fold: FoldRegion) {
    val pictured = pictures.firstOrNull { it.fold == fold && fold.isValid } ?: return
    pictures = pictures - pictured
    EditorScrollingPositionKeeper.perform(editor, false) {
      removeInlay(pictured.inlay)
      editor.foldingModel.runBatchFoldingOperation({ editor.foldingModel.removeFoldRegion(fold) }, false, false)
    }
  }

  /**
   * A caret that moves into the lines of a pictured table, for example from Find or Go to Line, shows the source at once.
   * Then the caller scrolls to the caret in the source, and a typed character goes into the visible source.
   */
  private fun revealUnderCaret() {
    if (revealingFolds.isNotEmpty() || editor.document.isInEventsHandling || editor.document.isInBulkUpdate) return
    val offset = editor.caretModel.offset
    val fold = pictures.firstOrNull { it.fold.isValid && offset in foldLines(it.fold) && offset != it.fold.startOffset }?.fold ?: return
    reveal(fold)
  }

  /**
   * Delete at the end of the line above a pictured table, or Backspace at the start of the line below it, would change hidden text.
   * So the key shows the source of the table first and does not change the document. The next key changes the visible source.
   * Each caret without a selection counts. Returns true when the key showed a source.
   */
  fun revealAtEdge(forward: Boolean): Boolean {
    val text = editor.document.immutableCharSequence
    val folds = editor.caretModel.allCarets.filterNot { it.hasSelection() }.mapNotNull { caret ->
      val deleted = if (forward) caret.offset else caret.offset - 1
      pictures.firstOrNull {
        val fold = it.fold
        fold.isValid && (deleted in fold.startOffset until fold.endOffset || deleted == fold.endOffset && deleted < text.length && text[deleted - 1] != '\n')
      }?.fold
    }
    if (folds.isEmpty()) return false
    // Each later reconcile keeps the revealed tables while the caret and the document stay.
    for (fold in folds) {
      heldReveals = heldReveals.plus(fold.textRange)
      heldRevealsStamp = editor.document.modificationStamp
    }
    MarkdownLivePreviewReconciler.getExisting(editor)?.reconcileNow()
    folds.forEach(::removePicture)
    return true
  }

  /**
   * End on the line above a pictured table would go past the placeholder of the fold, to the end of the table.
   * So End stops at the end of the line above, and the table keeps its picture. Shift+End keeps the other end of its selection.
   * Returns true when the caret moved.
   */
  fun moveToLineEndAbovePicture(caret: Caret, withSelection: Boolean): Boolean {
    val lineEnd = editor.document.getLineEndOffset(editor.document.getLineNumber(caret.offset))
    val fold = pictures.firstOrNull { it.fold.isValid && it.fold.startOffset > 0 && it.fold.startOffset == lineEnd }?.fold ?: return false
    val anchor = if (caret.hasSelection()) caret.leadSelectionOffset else caret.offset
    caret.moveToOffset(fold.startOffset)
    if (!withSelection || anchor == fold.startOffset) caret.removeSelection()
    else caret.setSelection(minOf(anchor, fold.startOffset), maxOf(anchor, fold.startOffset))
    return true
  }

  /**
   * Up or Down over a pictured table goes into the table, so the key shows the source of the table first.
   * Then the usual move puts the caret into the last or the first table line, at the same x.
   * The picture goes below the visual line of its fold, or above the first visual line for a table on the first line.
   * A picture under another collapsed fold stays as it is. All [carets] reveal their tables in one reconcile.
   */
  private fun revealBeforeVerticalMove(carets: List<Caret>, down: Boolean) {
    val folds = carets.mapNotNullTo(LinkedHashSet()) { caret ->
      val caretLine = caret.visualPosition.line
      pictures.firstOrNull {
        val fold = it.fold
        if (!fold.isValid || editor.foldingModel.getCollapsedRegionAtOffset(fold.startOffset + 1) != fold) return@firstOrNull false
        val foldLine = editor.offsetToVisualLine(fold.startOffset, false)
        when {
          fold.startOffset == 0 && foldLines(fold).startOffset == 0 -> !down && caretLine == foldLine
          down -> fold.startOffset > 0 && caretLine == foldLine
          else -> caretLine == foldLine + 1
        }
      }?.fold
    }
    if (folds.isNotEmpty()) reveal(folds)
  }

  /**
   * Runs the Up or Down [move] of [carets], see [revealBeforeVerticalMove].
   * Down onto the line above a pictured table can go past the placeholder of the fold, to the end of the table.
   * So such a caret stops at the end of the line above. The next Up or Down puts the caret at the x that it had before the stop.
   * Each caret keeps its x over the Up and Down moves, as the editor does, because a stop drops the x of the editor.
   */
  fun moveVertically(carets: List<Caret>, down: Boolean, move: () -> Unit) {
    val before = carets.associateWith { caret ->
      caret.getUserData(VERTICAL_X)?.takeIf { it.offset == caret.offset } ?: VerticalX(caret.offset, editor.visualPositionToXY(caret.visualPosition).x, stopped = false)
    }
    val lines = carets.associateWith { it.visualPosition.line }
    revealBeforeVerticalMove(carets, down)
    movingVertically = true
    try {
      move()
      for (caret in carets) {
        if (!caret.isValid) continue
        val x = before.getValue(caret)
        val fold = if (down) pictures.firstOrNull { it.fold.isValid && !it.fold.isExpanded && it.fold.startOffset > 0 && it.fold.endOffset == caret.offset }?.fold else null
        if (fold != null) {
          moveKeepingSelection(caret) { caret.moveToOffset(fold.startOffset) }
          caret.putUserData(VERTICAL_X, VerticalX(caret.offset, x.x, stopped = true))
          continue
        }
        if (x.stopped && caret.visualPosition.line != lines[caret]) {
          moveKeepingSelection(caret) { caret.moveToVisualPosition(editor.xyToVisualPosition(Point(x.x, editor.visualLineToY(caret.visualPosition.line)))) }
        }
        caret.putUserData(VERTICAL_X, VerticalX(caret.offset, x.x, stopped = false))
      }
    }
    finally {
      movingVertically = false
    }
  }

  /** Runs the [move] of [caret]. A selection keeps its other end, and an empty selection goes away. */
  private fun moveKeepingSelection(caret: Caret, move: () -> Unit) {
    val anchor = if (caret.hasSelection()) caret.leadSelectionOffset else -1
    move()
    if (anchor < 0 || anchor == caret.offset) caret.removeSelection()
    else caret.setSelection(minOf(anchor, caret.offset), maxOf(anchor, caret.offset))
  }

  /** The lines of the table under a picture [fold]. A fold from the document start covers the first line, or the empty first line above the table. */
  private fun foldLines(fold: FoldRegion): TextRange {
    val document = editor.document
    val start = if (fold.startOffset == 0 && document.getLineEndOffset(0) != 0) 0 else fold.startOffset + 1
    val end = if (fold.startOffset == 0 && start == 0 && fold.endOffset < document.textLength) fold.endOffset - 1 else fold.endOffset
    return TextRange(start, maxOf(start, end))
  }

  /**
   * The source of a table is shorter than its picture, so a caret from a click can go above the visible area.
   * Then the first table line goes below the sticky lines, or the caret line goes to the bottom edge for a tall source.
   * A caret out of the visible width scrolls the editor horizontally, so the whole cell of the caret is visible.
   * One scroll without animation sets both offsets, because the reconciler keeps the scroll position of each later update.
   */
  private fun showCaret(linesStart: Int) {
    val scrolling = editor.scrollingModel
    val visible = scrolling.visibleArea
    if (visible.isEmpty) return
    val top = visible.y + editor.stickyLinesPanelHeight
    val caretOffset = editor.caretModel.offset
    val caret = editor.offsetToXY(caretOffset)
    val caretBottom = caret.y + editor.lineHeight
    val tableTop = editor.offsetToXY(linesStart).y
    val toTop = caret.y < top
    val y = when {
      toTop -> maxOf(tableTop - editor.stickyLinesPanelHeight, caretBottom - visible.height)
      caretBottom > visible.y + visible.height -> caretBottom - visible.height
      else -> visible.y
    }
    val margin = EditorUtil.getPlainSpaceWidth(editor) * 4
    val x = if (caret.x - margin >= visible.x && caret.x + margin <= visible.x + visible.width) visible.x
    else {
      val text = editor.document.immutableCharSequence
      val line = editor.document.getLineNumber(caretOffset)
      val cellStart = text.lastIndexOf('|', caretOffset - 1).coerceAtLeast(editor.document.getLineStartOffset(line))
      val cellEnd = text.indexOf('|', caretOffset).let { if (it < 0) caretOffset else it }.coerceAtMost(editor.document.getLineEndOffset(line))
      val cellX = editor.offsetToXY(cellStart).x
      val cellEndX = editor.offsetToXY(cellEnd).x
      maxOf(0, caret.x + margin - visible.width, minOf(cellX - margin, cellEndX + margin - visible.width))
    }
    if (x == visible.x && y == visible.y) return
    scrolling.disableAnimation()
    try {
      scrolling.scroll(x, y)
      // The sticky lines follow the scroll at once, and their panel can grow or shrink. Then the first table line moves below the panel.
      repeat(2) {
        if (!toTop) return@repeat
        val wanted = maxOf(tableTop - editor.stickyLinesPanelHeight, caretBottom - visible.height)
        if (wanted == scrolling.verticalScrollOffset) return@repeat
        scrolling.scroll(x, wanted)
      }
    }
    finally {
      scrolling.enableAnimation()
    }
  }

  override fun presentation(spec: MarkdownLivePreviewSpec): List<MarkdownLivePreviewFold> = emptyList()

  override fun documentChanged() = Unit

  override fun prepareFolds(presentation: MarkdownLivePreviewPresentation?): (() -> Unit)? {
    val update = preparePictures(presentation)
    pendingUpdate = update
    // The inlays change outside the folding batch, so the inlays of the obsolete pictures go before their folds.
    update.obsolete.forEach { removeInlay(it.inlay) }
    return pictureFoldChanges(update)
  }

  override fun reconcile(presentation: MarkdownLivePreviewPresentation?) {
    val update = pendingUpdate ?: run {
      val changes = prepareFolds(presentation)
      changes?.let { editor.foldingModel.runBatchFoldingOperation(it, false, false) }
      pendingUpdate ?: return
    }
    pendingUpdate = null
    val pictured = mountPictures(update)
    if (presentation != null) setTablesWrap(true)
    val wantedGrayMarks = LinkedHashSet<TextRange>()
    val revealedTables = ArrayList<Pair<MarkdownLivePreviewSpec.Table, MarkdownLivePreviewTablePicture>>()
    for ([table, lines] in update.tableLines) {
      if (lines in pictured) continue
      for (row in table.rows) {
        if (row.kind == TableRowKind.SEPARATOR) wantedGrayMarks.add(row.range.toTextRange())
        else row.borders.forEach { wantedGrayMarks.add(TextRange(it, it + 1)) }
      }
      update.revealedPictures[lines]?.let { revealedTables.add(table to it) }
    }
    reconcileSpacers(revealedSpacers(revealedTables))
    grayMarks = reconcileGrayMarks(wantedGrayMarks)
  }

  /**
   * Chooses the pictures of [presentation] and compares them with the current [pictures]. Changes no fold and no inlay.
   * Without a presentation, the tables stop wrapping before the picture folds go.
   */
  private fun preparePictures(presentation: MarkdownLivePreviewPresentation?): PictureUpdate {
    val document = editor.document
    val availableWidth = pictureAvailableWidth(editor)
    // A caret move keeps the document, so the pictures come by their lines, without a copy of the table text.
    val sameDocument = picturesByLinesStamp == document.modificationStamp && picturesByLinesPresentation === presentation
    picturesByLinesStamp = document.modificationStamp
    picturesByLinesPresentation = presentation
    if (!sameDocument) {
      picturesByLines.clear()
      linksByOffset.clear()
      for (element in presentation?.elements.orEmpty()) {
        val spec = element.spec as? MarkdownLivePreviewSpec.Conceal ?: continue
        if (!spec.linkDestination.isNullOrBlank()) linksByOffset[spec.range.startOffset] = spec
      }
    }
    val tableSpecs = presentation?.elements.orEmpty().mapNotNull { it.spec as? MarkdownLivePreviewSpec.Table }
    val tableLines = tableSpecs.associateWith { table ->
      val start = document.getLineNumber(table.rows.first().range.startOffset)
      val end = document.getLineNumber(table.rows.last().range.endOffset)
      TextRange(document.getLineStartOffset(start), document.getLineEndOffset(end))
    }
    // A caret move keeps the pictures by their lines, so it needs no conceals.
    val conceals by lazy(LazyThreadSafetyMode.NONE) {
      presentation?.elements.orEmpty()
        .flatMap { element -> (element.spec as? MarkdownLivePreviewSpec.Conceal)?.conceals.orEmpty().map { it.toTextRange() } }
        .sortedBy { it.startOffset }
    }
    val held = if (heldRevealsStamp == document.modificationStamp) heldReveals else emptySet()
    val wantedPictures = LinkedHashMap<TextRange, MarkdownLivePreviewTablePicture>()
    val revealedPictures = HashMap<TextRange, MarkdownLivePreviewTablePicture>()
    if (availableWidth > 0) {
      val usedPictures = HashMap<PictureKey, MarkdownLivePreviewTablePicture>()
      val byLines = HashMap<TextRange, MarkdownLivePreviewTablePicture>()
      for ([table, lines] in tableLines) {
        val picture = picturesByLines[lines] ?: run {
          val tableConceals = concealsIn(conceals, lines)
          val key = PictureKey(
            document.immutableCharSequence.subSequence(lines.startOffset, lines.endOffset).toString(),
            tableConceals.map { it.shiftLeft(lines.startOffset) },
          )
          usedPictures.getOrPut(key) {
            pictureCache[key] ?: MarkdownLivePreviewTablePicture(editor, pictureRows(document.immutableCharSequence, table, lines.startOffset, tableConceals))
          }
        }
        byLines[lines] = picture
        val foldRange = pictureFoldRange(lines)
        val revealed = revealingFolds.any { it.textRange == foldRange } || foldRange in held || hasCaret(lines)
        if (revealed) revealedPictures[lines] = picture else wantedPictures[lines] = picture
      }
      // After a document change every picture comes by its source text, so the cache keeps only the tables of the document.
      if (sameDocument) pictureCache.putAll(usedPictures) else pictureCache = usedPictures
      picturesByLines = byLines
    }
    if (presentation == null) setTablesWrap(false)
    // A fold follows the edits, so a picture whose table moved keeps its fold and its inlay.
    val linesByFold = wantedPictures.keys.associateBy(::pictureFoldRange)
    val kept = ArrayList<PicturedTable>()
    for (pictured in pictures) {
      if (!pictured.fold.isValid || !pictured.inlay.isValid || pictured.inlay.offset != pictured.fold.startOffset) continue
      val lines = linesByFold[pictured.fold.textRange] ?: continue
      val picture = wantedPictures[lines] ?: continue
      if (picture !== pictured.picture && picture.rows != pictured.picture.rows) continue
      wantedPictures.remove(lines)
      kept += PicturedTable(lines, pictured.picture, pictured.fold, pictured.inlay)
    }
    val keptFolds = kept.mapTo(HashSet()) { it.fold }
    return PictureUpdate(tableLines, revealedPictures, kept, pictures.filter { it.fold !in keptFolds }, wantedPictures)
  }

  /** Turns the soft wraps of the table lines on or off. A change recalculates the tables without a picture. */
  private fun setTablesWrap(wrap: Boolean) {
    if ((editor.getUserData(LIVE_PREVIEW_TABLES_WRAP) == true) == wrap) return
    editor.putUserData(LIVE_PREVIEW_TABLES_WRAP, wrap)
    val pictured = pictures.mapNotNullTo(HashSet()) { if (it.fold.isValid) foldLines(it.fold) else null }
    val lines = findTableLines(editor).filter { it !in pictured }
    if (lines.isEmpty()) return
    (editor.softWrapModel as? SoftWrapModelImpl)?.applianceManager?.recalculate(lines, "Markdown live preview tables wrap or stop wrapping")
  }

  /** The [conceals] inside [lines]. The [conceals] are sorted by their starts. */
  private fun concealsIn(conceals: List<TextRange>, lines: TextRange): List<TextRange> {
    var index = conceals.binarySearch { it.startOffset.compareTo(lines.startOffset) }.let { if (it < 0) -it - 1 else it }
    while (index > 0 && conceals[index - 1].startOffset == lines.startOffset) index--
    val result = ArrayList<TextRange>()
    while (index < conceals.size && conceals[index].startOffset < lines.endOffset) {
      if (conceals[index].endOffset <= lines.endOffset) result += conceals[index]
      index++
    }
    return result
  }

  /**
   * The spacer of a revealed table takes the height of the picture minus the height of the source.
   * The alignment pads change the soft wraps of the source, so the alignment refreshes before the source is measured.
   * A caret move inside a revealed table keeps the pads, so only a change of the document, the width or the revealed tables refreshes them.
   */
  private fun revealedSpacers(revealed: List<Pair<MarkdownLivePreviewSpec.Table, MarkdownLivePreviewTablePicture>>): MutableSet<SpacerKey> {
    val wanted = LinkedHashSet<SpacerKey>()
    if (revealed.isEmpty()) {
      alignedState = null
      return wanted
    }
    val state = listOf(editor.document.modificationStamp, pictureAvailableWidth(editor), editor.lineHeight, revealed.map { (table, _) -> table.rows.first().range })
    if (state != alignedState) {
      alignedState = state
      MarkdownTableAlignmentController.getExisting(editor)?.performRefresh()
    }
    for ((table, picture) in revealed) {
      val start = table.rows.first().range.startOffset
      val end = table.rows.last().range.endOffset
      val top = editor.visualLineToY(editor.offsetToVisualLine(start, false))
      val bottom = editor.visualLineToY(editor.offsetToVisualLine(end, false)) + editor.lineHeight
      val height = picture.height() - (bottom - top)
      if (height > 0) wanted.add(SpacerKey(end, height))
    }
    return wanted
  }

  /** Tells whether a caret or a selection touches [range]. */
  private fun hasCaret(range: TextRange): Boolean =
    editor.caretModel.allCarets.any { it.selectionStart <= range.endOffset && it.selectionEnd >= range.startOffset }

  /**
   * A picture takes a fold from the end of the line above the table to the end of the table, and a block inlay below that line.
   * A table on the first line takes a fold from the document start, and the inlay goes above the first line.
   * A custom fold can't end where the fold of the heading section ends, so the picture uses a regular fold.
   */
  private fun pictureFoldChanges(update: PictureUpdate): (() -> Unit)? {
    if (update.obsolete.isEmpty() && update.wanted.isEmpty()) return null
    return {
      update.obsolete.filter { it.fold.isValid }.forEach { editor.foldingModel.removeFoldRegion(it.fold) }
      for ((range, picture) in update.wanted) {
        val foldRange = pictureFoldRange(range)
        // A space placeholder keeps the end of the line above apart from the end of the table, so a caret there stays out of the table.
        // A fold from the document start has no line above, and a space would move the text after the table.
        val placeholder = if (foldRange.startOffset == 0) "" else " "
        // The fold cache of the editor restores the picture folds of the last session as zombies, without the pictures.
        // A zombie keeps the range until the code folding pass, so the picture fold takes its place.
        editor.foldingModel.getFoldRegion(foldRange.startOffset, foldRange.endOffset)
          ?.takeIf { FoldingKeys.ZOMBIE_REGION_KEY.isIn(it) }
          ?.let(editor.foldingModel::removeFoldRegion)
        val fold = editor.foldingModel.createFoldRegion(foldRange.startOffset, foldRange.endOffset, placeholder, null, true) ?: continue
        fold.putUserData(TABLE_PICTURE_FOLD, true)
        // The editor paints a usual placeholder on a gray background. The attributes of the text keep the space invisible.
        fold.putUserData(FoldingKeys.PLACEHOLDER_ATTRIBUTES, HighlighterColors.TEXT)
        update.created += CreatedFold(range, picture, fold)
      }
    }
  }

  /**
   * Adds the inlays of the folds that [pictureFoldChanges] created, and returns the lines of the pictured tables.
   * The inlays change outside the folding batch: an inlay change maps the carets, and the fold tree is not consistent inside a batch.
   */
  private fun mountPictures(update: PictureUpdate): Set<TextRange> {
    val outdated = update.kept.filterNot { it.picture.fits(it.inlay) }
    editor.inlayModel.execute(outdated.size > INLAY_BATCH_THRESHOLD) { outdated.forEach { it.inlay.update() } }
    val created = ArrayList<PicturedTable>()
    val failed = ArrayList<FoldRegion>()
    editor.inlayModel.execute(update.created.size > INLAY_BATCH_THRESHOLD) {
      for ((lines, picture, fold) in update.created) {
        // The inlay sits at the start of the fold, and the editor treats that offset as folded.
        val properties = InlayProperties().relatesToPrecedingText(true).showAbove(fold.startOffset == 0).showWhenFolded(true).priority(Int.MAX_VALUE)
        val inlay = editor.inlayModel.addBlockElement(fold.startOffset, properties, picture)
        if (inlay == null) failed += fold else created += PicturedTable(lines, picture, fold, inlay)
      }
    }
    if (failed.isNotEmpty()) {
      editor.foldingModel.runBatchFoldingOperation({ failed.filter { it.isValid }.forEach(editor.foldingModel::removeFoldRegion) }, false, false)
    }
    pictures = update.kept + created
    return pictures.mapTo(HashSet()) { it.lines }
  }

  /** A table that takes the whole document gets a fold of the whole document. Its empty line stays below the picture. */
  private fun pictureFoldRange(lines: TextRange): TextRange = when {
    lines.startOffset > 0 -> TextRange(lines.startOffset - 1, lines.endOffset)
    lines.endOffset < editor.document.textLength -> TextRange(0, lines.endOffset + 1)
    else -> TextRange(0, lines.endOffset)
  }

  private fun reconcileSpacers(wanted: MutableSet<SpacerKey>) {
    val obsolete = spacers.filter { (inlay, key) -> !inlay.isValid || !wanted.remove(SpacerKey(inlay.offset, key.height)) }.keys
    if (obsolete.isEmpty() && wanted.isEmpty()) return
    for (inlay in obsolete) {
      spacers.remove(inlay)
      Disposer.dispose(inlay)
    }
    for (key in wanted) {
      val inlay = editor.inlayModel.addBlockElement(key.offset, InlayProperties().priority(Int.MIN_VALUE), TableSpacer(key.height)) ?: continue
      spacers[inlay] = key
    }
  }

  private fun reconcileGrayMarks(wanted: MutableSet<TextRange>): List<RangeHighlighter> {
    val kept = ArrayList<RangeHighlighter>()
    for (highlighter in grayMarks) {
      if (highlighter.isValid && wanted.remove(highlighter.textRange)) kept.add(highlighter) else highlighter.dispose()
    }
    if (wanted.isEmpty()) return kept
    val scheme = editor.colorsScheme
    val color = scheme.getAttributes(DefaultLanguageHighlighterColors.LINE_COMMENT)?.foregroundColor ?: scheme.defaultForeground
    val attributes = TextAttributes(color, null, null, null, Font.PLAIN)
    wanted.mapTo(kept) {
      editor.markupModel.addRangeHighlighter(it.startOffset, it.endOffset, HighlighterLayer.ADDITIONAL_SYNTAX + 1, attributes, HighlighterTargetArea.EXACT_RANGE)
    }
    return kept
  }

  override fun dispose() {
    if (!editor.isDisposed) hoveredInlay = null
    if (editor.getUserData(TABLE_RENDERER) === this) {
      editor.putUserData(TABLE_RENDERER, null)
      editor.putUserData(LIVE_PREVIEW_TABLES_WRAP, null)
    }
    grayMarks.forEach(RangeHighlighter::dispose)
    grayMarks = emptyList()
    spacers.keys.forEach(Disposer::dispose)
    spacers.clear()
    pictures.forEach { Disposer.dispose(it.inlay) }
    val folds = pictures.map { it.fold }
    pictures = emptyList()
    pictureCache.clear()
    if (folds.isEmpty()) return
    val removal = Runnable {
      val valid = folds.filter { it.isValid }
      if (valid.isNotEmpty() && !editor.isDisposed) {
        editor.foldingModel.runBatchFoldingOperation({ valid.forEach(editor.foldingModel::removeFoldRegion) }, false, false)
      }
    }
    val application = ApplicationManager.getApplication()
    if (application.isDispatchThread) removal.run() else application.invokeLater(removal, ModalityState.any())
  }

  /** A table that shows as a picture: the [fold] hides its [lines], and the [inlay] paints the [picture]. */
  private class PicturedTable(val lines: TextRange, val picture: MarkdownLivePreviewTablePicture, val fold: FoldRegion, val inlay: Inlay<*>)

  /** A fold that [pictureFoldChanges] created for the [picture] of a table on [lines]. The inlay comes after the folding batch. */
  private data class CreatedFold(val lines: TextRange, val picture: MarkdownLivePreviewTablePicture, val fold: FoldRegion)

  /**
   * The pictures of one reconcile, from [prepareFolds] to [reconcile].
   * The [obsolete] pictures lose their folds and the [wanted] pictures get new folds in the folding batch of the reconciler.
   */
  private class PictureUpdate(
    val tableLines: Map<MarkdownLivePreviewSpec.Table, TextRange>,
    val revealedPictures: Map<TextRange, MarkdownLivePreviewTablePicture>,
    val kept: List<PicturedTable>,
    val obsolete: List<PicturedTable>,
    val wanted: Map<TextRange, MarkdownLivePreviewTablePicture>,
  ) {
    val created = ArrayList<CreatedFold>()
  }

  private data class SpacerKey(val offset: Int, val height: Int)

  /** The source of a table and its concealed ranges, relative to the start of the table lines. */
  private data class PictureKey(val source: String, val conceals: List<TextRange>)
}

/** Keeps the height of a picture while its table shows the source. */
private class TableSpacer(val height: Int) : EditorCustomElementRenderer {
  override fun calcWidthInPixels(inlay: Inlay<*>): Int = 0
  override fun calcHeightInPixels(inlay: Inlay<*>): Int = height
}

internal val TABLE_RENDERER = Key.create<MarkdownLivePreviewTableRenderer>("markdown.live.preview.table.renderer")

/** The [x] of a caret at the [offset] where its last Up or Down move ended. A caret that [stopped] above a pictured table goes back to the [x]. */
private class VerticalX(val offset: Int, val x: Int, val stopped: Boolean)

private val VERTICAL_X = Key.create<VerticalX>("markdown.live.preview.table.vertical.x")

/** End and Shift+End on the line above a pictured table stay on that line, see [MarkdownLivePreviewTableRenderer.moveToLineEndAbovePicture]. */
internal abstract class MarkdownLivePreviewTableLineEndBaseHandler(private val original: EditorActionHandler, private val withSelection: Boolean) : EditorActionHandler() {
  override fun doExecute(editor: Editor, caret: Caret?, dataContext: DataContext?) {
    val renderer = editor.getUserData(TABLE_RENDERER)
    if (renderer != null && caret == null && editor.caretModel.caretCount == 1 && renderer.moveToLineEndAbovePicture(editor.caretModel.currentCaret, withSelection)) return
    if (renderer != null && caret != null && renderer.moveToLineEndAbovePicture(caret, withSelection)) return
    original.execute(editor, caret, dataContext)
  }

  override fun isEnabledForCaret(editor: Editor, caret: Caret, dataContext: DataContext?): Boolean = original.isEnabled(editor, caret, dataContext)
}

internal class MarkdownLivePreviewTableLineEndHandler(original: EditorActionHandler) : MarkdownLivePreviewTableLineEndBaseHandler(original, withSelection = false)

internal class MarkdownLivePreviewTableLineEndWithSelectionHandler(original: EditorActionHandler) : MarkdownLivePreviewTableLineEndBaseHandler(original, withSelection = true)

/** Up and Down over a pictured table go into the table, see [MarkdownLivePreviewTableRenderer.moveVertically]. */
internal abstract class MarkdownLivePreviewTableVerticalMoveBaseHandler(private val original: EditorActionHandler, private val down: Boolean) : EditorActionHandler() {
  override fun doExecute(editor: Editor, caret: Caret?, dataContext: DataContext?) {
    val renderer = editor.getUserData(TABLE_RENDERER)
    // The lookup takes Up and Down, so the caret stays.
    if (renderer == null || LookupManager.getActiveLookup(editor) != null) {
      original.execute(editor, caret, dataContext)
      return
    }
    renderer.moveVertically(if (caret != null) listOf(caret) else editor.caretModel.allCarets, down) { original.execute(editor, caret, dataContext) }
  }

  override fun isEnabledForCaret(editor: Editor, caret: Caret, dataContext: DataContext?): Boolean = original.isEnabled(editor, caret, dataContext)
}

internal class MarkdownLivePreviewTableUpHandler(original: EditorActionHandler) : MarkdownLivePreviewTableVerticalMoveBaseHandler(original, down = false)

internal class MarkdownLivePreviewTableDownHandler(original: EditorActionHandler) : MarkdownLivePreviewTableVerticalMoveBaseHandler(original, down = true)

/** Right at the end of the line above a pictured table goes to the start of the table, see [MarkdownLivePreviewTableRenderer.revealBeforeMoveRight]. */
internal abstract class MarkdownLivePreviewTableRightBaseHandler(private val original: EditorActionHandler, private val withSelection: Boolean) : EditorActionHandler() {
  override fun doExecute(editor: Editor, caret: Caret?, dataContext: DataContext?) {
    val renderer = editor.getUserData(TABLE_RENDERER)
    // The lookup can take Right, so the table keeps its picture.
    if (renderer != null && LookupManager.getActiveLookup(editor) == null) {
      renderer.revealBeforeMoveRight(if (caret != null) listOf(caret) else editor.caretModel.allCarets, withSelection)
    }
    original.execute(editor, caret, dataContext)
  }

  override fun isEnabledForCaret(editor: Editor, caret: Caret, dataContext: DataContext?): Boolean = original.isEnabled(editor, caret, dataContext)
}

internal class MarkdownLivePreviewTableRightHandler(original: EditorActionHandler) : MarkdownLivePreviewTableRightBaseHandler(original, withSelection = false)

internal class MarkdownLivePreviewTableRightWithSelectionHandler(original: EditorActionHandler) : MarkdownLivePreviewTableRightBaseHandler(original, withSelection = true)
