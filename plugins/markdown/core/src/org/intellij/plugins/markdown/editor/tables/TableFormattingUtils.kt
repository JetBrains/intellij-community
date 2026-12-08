// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package org.intellij.plugins.markdown.editor.tables

import com.intellij.application.options.CodeStyle
import com.intellij.openapi.editor.Caret
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.RangeMarker
import com.intellij.openapi.util.TextRange
import com.intellij.psi.util.startOffset
import com.intellij.util.DocumentUtil
import com.intellij.util.SmartList
import org.intellij.plugins.markdown.editor.tables.TableUtils.columnsCount
import org.intellij.plugins.markdown.editor.tables.TableUtils.getColumnAlignment
import org.intellij.plugins.markdown.editor.tables.TableUtils.getColumnCells
import org.intellij.plugins.markdown.editor.tables.TableUtils.isHeaderRow
import org.intellij.plugins.markdown.editor.tables.TableUtils.separatorRow
import org.intellij.plugins.markdown.lang.formatter.settings.TableStyle
import org.intellij.plugins.markdown.lang.psi.impl.MarkdownTable
import org.intellij.plugins.markdown.lang.psi.impl.MarkdownTableCell
import org.intellij.plugins.markdown.lang.psi.impl.MarkdownTableSeparatorRow
import org.jetbrains.annotations.ApiStatus
import java.lang.Integer.max

@ApiStatus.Internal
object TableFormattingUtils {
  private const val BULK_REFORMAT_CELL_COUNT_THRESHOLD = 100

  private class CellContentState(
    val contentWithCarets: String,
    val startColumn: Int,
    val tabSize: Int,
    val caretsInside: Array<Caret> = emptyArray(),
  ) {
    val trimmedContentWithCarets by lazy { contentWithCarets.trim(' ', '\t') }
    val trimmedContentWithoutCarets: String by lazy { trimmedContentWithCarets.filterNot { it == TableProps.CARET_REPLACE_CHAR } }

    fun displayWidth(content: String, padding: Int = 0): Int =
      TableCharacterWidthUtils.calculateDisplayWidth(content, startColumn + padding, tabSize)
  }

  private fun buildCellState(
    range: TextRange,
    document: Document,
    carets: Iterable<Caret>,
    tabSize: Int,
    startColumn: Int = TableCharacterWidthUtils.calculateStartColumn(document, range.startOffset, tabSize),
  ): CellContentState {
    val caretsInside = carets.filter { range.containsOffset(it.offset) }.sortedBy { it.offset }.toTypedArray()
    val content = document.charsSequence.substring(range.startOffset, range.endOffset)
    if (caretsInside.isEmpty()) {
      return CellContentState(content, startColumn, tabSize)
    }
    val caretsOffsets = caretsInside.map { it.offset - range.startOffset }
    check(caretsOffsets.all { it <= content.length }) {
      "Content indices: ${content.indices}; Carets offsets: $caretsOffsets"
    }
    val contentWithReplacements = buildString {
      var previousOffset = 0
      for (caretOffset in caretsOffsets) {
        append(content.substring(previousOffset, caretOffset))
        append(TableProps.CARET_REPLACE_CHAR)
        previousOffset = caretOffset
      }
      append(content.substring(previousOffset, content.length))
    }
    return CellContentState(contentWithReplacements, startColumn, tabSize, caretsInside)
  }

  private fun MarkdownTableCell.buildCellState(document: Document, carets: Iterable<Caret>, tabSize: Int): CellContentState {
    return buildCellState(textRange, document, carets, tabSize)
  }

  private fun calculateContentsMaxWidth(
    cells: Collection<MarkdownTableCell>,
    cellsContentsWithCarets: Iterable<CellContentState>,
    separatorCellRange: TextRange?,
    trimToMaxContent: Boolean
  ): Int {
    val trimToMaxContent = trimToMaxContent && !cells.all { it.text.isBlank() }
    val contentCellsWidth = when {
      trimToMaxContent -> cellsContentsWithCarets.maxOfOrNull {
        it.displayWidth(it.trimmedContentWithoutCarets, padding = 1) + 2
      }
      else -> cellsContentsWithCarets.maxOfOrNull {
        it.displayWidth(it.contentWithCarets)
      }
    }
    checkNotNull(contentCellsWidth)
    return max(contentCellsWidth, separatorCellRange?.length ?: 1)
  }

  private fun calculateNewCaretsPositions(content: String, cellRange: TextRange): Array<Int> {
    val positions = content.indices
      .filter { content[it] == TableProps.CARET_REPLACE_CHAR }
      .map { it + cellRange.startOffset }
      .toTypedArray()
    for (index in positions.indices) {
      positions[index] -= index
    }
    return positions
  }

  private fun processCell(
    document: Document,
    cell: MarkdownTableCell,
    state: CellContentState,
    maxCellWidth: Int,
    alignment: MarkdownTableSeparatorRow.CellAlignment,
    tableStyle: TableStyle,
    preventExpand: Boolean,
    delayedCaretMoves: DelayedCaretMoves?,
  ) {
    val expectedContent = TableModificationUtils.buildRealignedCellContent(
      state.trimmedContentWithCarets,
      maxCellWidth,
      alignment,
      tableStyle,
      state.startColumn,
      state.tabSize,
    )
    val range = cell.textRange
    val cellContent = document.charsSequence.substring(range.startOffset, range.endOffset)
    val currentWidth = state.displayWidth(cellContent)
    if (tableStyle == TableStyle.ALIGNED && preventExpand && currentWidth < maxCellWidth) {
      return
    }
    val expectedContentWithoutCarets = expectedContent.replace(TableProps.CARET_REPLACE_CHAR.toString(), "")
    if (cellContent != expectedContentWithoutCarets) {
      document.replaceString(range.startOffset, range.endOffset, expectedContentWithoutCarets)
      val caretsPositions = calculateNewCaretsPositions(expectedContent, range)
      check(caretsPositions.size == state.caretsInside.size)
      for ((caret, position) in state.caretsInside.asSequence().zip(caretsPositions.asSequence())) {
        if (delayedCaretMoves != null) {
          delayedCaretMoves.delayMove(caret, position)
        } else {
          caret.moveToOffset(position)
        }
      }
    }
  }

  private fun processSeparator(
    document: Document,
    separatorRow: MarkdownTableSeparatorRow,
    columnIndex: Int,
    maxCellWidth: Int,
    tableStyle: TableStyle,
    preventExpand: Boolean
  ) {
    val range = separatorRow.getCellRange(columnIndex)!!
    val content = document.charsSequence.substring(range.startOffset, range.endOffset)
    if (tableStyle == TableStyle.ALIGNED && preventExpand && content.length < maxCellWidth) {
      return
    }
    val alignment = separatorRow.getCellAlignment(columnIndex)
    val expectedContent = TableModificationUtils.buildSeparatorCellContent(alignment, maxCellWidth, tableStyle)
    if (content != expectedContent) {
      document.replaceString(range.startOffset, range.endOffset, expectedContent)
    }
  }

  fun MarkdownTable.reformatColumnOnChange(
    document: Document,
    carets: Iterable<Caret>,
    columnIndex: Int,
    trimToMaxContent: Boolean,
    tableStyle: TableStyle,
    preventExpand: Boolean = false,
  ) {
    val cells = getColumnCells(columnIndex, withHeader = true).asReversed()
    val tabSize = CodeStyle.getIndentOptions(containingFile).TAB_SIZE
    val cellsStates = cells.map { it.buildCellState(document, carets, tabSize) }
    val separatorRow = checkNotNull(separatorRow)
    val separatorCellRange = separatorRow.getCellRange(columnIndex)!!
    val maxCellWidth = if (tableStyle == TableStyle.ALIGNED) {
      calculateContentsMaxWidth(
        cells,
        cellsStates,
        separatorCellRange.takeIf { carets.any { separatorCellRange.containsOffset(it.offset) } },
        trimToMaxContent
      )
    }
    else {
      0
    }
    val alignment = getColumnAlignment(columnIndex)
    val contentCells = cells.asSequence().zip(cellsStates.asSequence()).takeWhile { (cell, _) -> cell.parentRow?.isHeaderRow == false }
    val useBulkMode = cells.size > BULK_REFORMAT_CELL_COUNT_THRESHOLD
    val delayedCaretMoves = if (useBulkMode) DelayedCaretMoves(document) else null
    DocumentUtil.executeInBulk(document, useBulkMode) {
      for ((cell, state) in contentCells) {
        processCell(document, cell, state, maxCellWidth, alignment, tableStyle, preventExpand, delayedCaretMoves)
      }
      processSeparator(document, separatorRow, columnIndex, maxCellWidth, tableStyle, preventExpand)
      processCell(document, cells.last(), cellsStates.last(), maxCellWidth, alignment, tableStyle, preventExpand, delayedCaretMoves)
    }
    delayedCaretMoves?.moveCarets()
  }

  fun reformatAllColumns(
    table: MarkdownTable,
    document: Document,
    tableStyle: TableStyle,
    trimToMaxContent: Boolean = true,
    carets: Iterable<Caret> = emptyList(),
  ) {
    val separatorRow = table.separatorRow ?: return
    val columnsCount = table.columnsCount
    val tabSize = CodeStyle.getIndentOptions(table.containingFile).TAB_SIZE
    val rows = table.getRows(true).map { it.cells.take(columnsCount) }
    val rowStartColumns = rows.map { cells ->
      val firstCell = cells.firstOrNull() ?: return@map 0
      TableCharacterWidthUtils.calculateStartColumn(document, firstCell.startOffset, tabSize)
    }
    val states = rows.map { arrayOfNulls<CellContentState>(it.size) }
    val widths = IntArray(columnsCount)
    var columnShift = 0
    for (columnIndex in 0 until columnsCount) {
      val cells = ArrayList<MarkdownTableCell>(rows.size)
      val cellsStates = ArrayList<CellContentState>(rows.size)
      for ((rowIndex, rowCells) in rows.withIndex()) {
        val cell = rowCells.getOrNull(columnIndex) ?: continue
        val state = buildCellState(cell.textRange, document, carets, tabSize, rowStartColumns[rowIndex] + columnShift)
        states[rowIndex][columnIndex] = state
        cells.add(cell)
        cellsStates.add(state)
      }
      if (tableStyle == TableStyle.ALIGNED) {
        val separatorCellRange = separatorRow.getCellRange(columnIndex)!!
        val separatorRangeWithCaret = separatorCellRange.takeIf { carets.any { separatorCellRange.containsOffset(it.offset) } }
        widths[columnIndex] = calculateContentsMaxWidth(cells, cellsStates, separatorRangeWithCaret, trimToMaxContent)
      }
      columnShift += widths[columnIndex] + 1
    }
    val alignments = (0 until columnsCount).map { table.getColumnAlignment(it) }
    val useBulkMode = rows.sumOf { it.size } > BULK_REFORMAT_CELL_COUNT_THRESHOLD
    val delayedCaretMoves = if (useBulkMode) DelayedCaretMoves(document) else null
    DocumentUtil.executeInBulk(document, useBulkMode) {
      for (rowIndex in rows.indices.reversed()) {
        if (rowIndex == 0) {
          for (columnIndex in (0 until columnsCount).reversed()) {
            processSeparator(document, separatorRow, columnIndex, widths[columnIndex], tableStyle, preventExpand = false)
          }
        }
        for (columnIndex in rows[rowIndex].indices.reversed()) {
          processCell(
            document,
            rows[rowIndex][columnIndex],
            checkNotNull(states[rowIndex][columnIndex]),
            widths[columnIndex],
            alignments[columnIndex],
            tableStyle,
            preventExpand = false,
            delayedCaretMoves,
          )
        }
      }
    }
    delayedCaretMoves?.moveCarets()
  }

  fun MarkdownTable.isSoftWrapping(editor: Editor): Boolean {
    val range = textRange
    return editor.softWrapModel.getSoftWrapsForRange(range.startOffset, range.endOffset).isNotEmpty()
  }

  /**
   * Caret cannot be moved during document bulk mode
   */
  private class DelayedCaretMoves(
    private val document: Document,
  ) {
    private val moves: SmartList<Pair<Caret, RangeMarker>> = SmartList()

    fun delayMove(caret: Caret, targetPosition: Int) {
      val marker = document.createRangeMarker(targetPosition, targetPosition)
      moves.add(caret to marker)
    }

    fun moveCarets() {
      for ((caret, targetPosition) in moves) {
        try {
          if (targetPosition.isValid) {
            caret.moveToOffset(targetPosition.startOffset)
          }
        } finally {
            targetPosition.dispose()
        }
      }
    }
  }
}
