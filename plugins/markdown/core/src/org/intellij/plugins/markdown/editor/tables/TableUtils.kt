// Copyright 2000-2021 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package org.intellij.plugins.markdown.editor.tables

import com.intellij.application.options.CodeStyle
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.util.PsiUtilCore
import com.intellij.psi.util.parentOfType
import com.intellij.psi.util.parents
import com.intellij.psi.util.siblings
import com.intellij.psi.util.startOffset
import it.unimi.dsi.fastutil.ints.IntArrayList
import org.intellij.plugins.markdown.editor.tables.TableModificationUtils.hasCorrectBorders
import org.intellij.plugins.markdown.editor.tables.ui.alignment.MarkdownTableAlignmentModel
import org.intellij.plugins.markdown.editor.tables.ui.alignment.isMarkdownTableVisualAlignmentEnabled
import org.intellij.plugins.markdown.lang.MarkdownElementTypes
import org.intellij.plugins.markdown.lang.MarkdownTokenTypes
import org.intellij.plugins.markdown.lang.formatter.settings.MarkdownCustomCodeStyleSettings
import org.intellij.plugins.markdown.lang.formatter.settings.TableStyle
import org.intellij.plugins.markdown.lang.psi.impl.MarkdownTable
import org.intellij.plugins.markdown.lang.psi.impl.MarkdownTableCell
import org.intellij.plugins.markdown.lang.psi.impl.MarkdownTableRow
import org.intellij.plugins.markdown.lang.psi.impl.MarkdownTableSeparatorRow
import org.intellij.plugins.markdown.lang.psi.util.hasType
import org.intellij.plugins.markdown.lang.supportsMarkdown
import org.intellij.plugins.markdown.settings.MarkdownCodeInsightSettings
import org.jetbrains.annotations.ApiStatus

@ApiStatus.Experimental
object TableUtils {
  @JvmStatic
  fun findCell(file: PsiFile, offset: Int): MarkdownTableCell? {
    val element = PsiUtilCore.getElementAtOffset(file, offset)
    if (element.hasType(MarkdownTokenTypes.TABLE_SEPARATOR) && element !is MarkdownTableSeparatorRow &&
        element.text == TableProps.SEPARATOR_CHAR.toString()) {
      return element.prevSibling as? MarkdownTableCell
    }
    return findCell(element)
  }

  @JvmStatic
  fun findCell(element: PsiElement): MarkdownTableCell? {
    return element.parentOfType(withSelf = true)
  }

  @JvmStatic
  fun findTable(file: PsiFile, offset: Int): MarkdownTable? {
    val element = PsiUtilCore.getElementAtOffset(file, offset)
    return findTable(element)
  }

  @JvmStatic
  fun findTable(element: PsiElement): MarkdownTable? {
    return element.parentOfType(withSelf = true)
  }

  @JvmStatic
  fun findSeparatorRow(file: PsiFile, offset: Int): MarkdownTableSeparatorRow? {
    val element = PsiUtilCore.getElementAtOffset(file, offset)
    return findSeparatorRow(element)
  }

  @JvmStatic
  fun findSeparatorRow(element: PsiElement): MarkdownTableSeparatorRow? {
    return element.parentOfType(withSelf = true)
  }

  @JvmStatic
  fun findRow(file: PsiFile, offset: Int): MarkdownTableRow? {
    val element = PsiUtilCore.getElementAtOffset(file, offset)
    return findRow(element)
  }

  @JvmStatic
  fun findRow(element: PsiElement): MarkdownTableRow? {
    return element.parentOfType(withSelf = true)
  }

  @JvmStatic
  fun findRowOrSeparator(file: PsiFile, offset: Int): PsiElement? {
    val row = findRow(file, offset)
    return row ?: findSeparatorRow(file, offset)
  }

  @JvmStatic
  fun findRowOrSeparator(element: PsiElement): PsiElement? {
    return findRow(element) ?: findSeparatorRow(element)
  }

  /**
   * Find cell index for content or separator cells.
   */
  @JvmStatic
  fun findCellIndex(file: PsiFile, offset: Int): Int? {
    val element = PsiUtilCore.getElementAtOffset(file, offset)
    if (element.hasType(MarkdownTokenTypes.TABLE_SEPARATOR) && element !is MarkdownTableSeparatorRow &&
        element.text == TableProps.SEPARATOR_CHAR.toString()) {
      return (element.prevSibling as? MarkdownTableCell)?.columnIndex
    }
    val parent = element.parents(withSelf = true).find {
      it.hasType(MarkdownElementTypes.TABLE_CELL) || it is MarkdownTableSeparatorRow
    }
    return when (parent) {
      is MarkdownTableSeparatorRow -> parent.getColumnIndexFromOffset(offset)
      is MarkdownTableCell -> parent.columnIndex
      else -> null
    }
  }

  fun MarkdownTable.getColumnCells(index: Int, withHeader: Boolean = true): List<MarkdownTableCell> {
    return getRows(withHeader).mapNotNull { it.getCell(index) }
  }

  fun MarkdownTable.getColumnTextRanges(index: Int): List<TextRange> {
    val cells = getColumnCells(index, withHeader = true).map { it.textRange }
    val result = ArrayList<TextRange>(cells.size + 1)
    result.addAll(cells)
    separatorRow?.let { result.add(it.textRange) }
    return result
  }

  val MarkdownTable.separatorRow: MarkdownTableSeparatorRow?
    get() = firstChild.siblings(forward = true, withSelf = true).filterIsInstance<MarkdownTableSeparatorRow>().firstOrNull()

  val MarkdownTableRow.isHeaderRow
    get() = siblings(forward = false, withSelf = false).find { it is MarkdownTableRow } == null

  val MarkdownTableRow.isLast
    get() = siblings(forward = true, withSelf = false).find { it is MarkdownTableRow } == null

  val MarkdownTableRow.columnsCount
    get() = firstChild?.siblings(forward = true, withSelf = true)?.count { it is MarkdownTableCell } ?: 0

  val MarkdownTable.columnsCount
    get() = headerRow?.columnsCount ?: 0

  val MarkdownTable.columnsIndices
    get() = 0 until columnsCount

  val MarkdownTableRow.columnsIndices
    get() = 0 until columnsCount

  fun MarkdownTable.getColumnAlignment(columnIndex: Int): MarkdownTableSeparatorRow.CellAlignment {
    return separatorRow?.getCellAlignment(columnIndex)!!
  }

  fun getTableStyle(file: PsiFile): TableStyle {
    return CodeStyle.getCustomSettings(file, MarkdownCustomCodeStyleSettings::class.java).tableStyle
  }

  val MarkdownTableCell.firstNonWhitespaceOffset
    get() = startOffset + text.indexOfFirst { it != ' ' }.coerceAtLeast(0)

  val MarkdownTableCell.lastNonWhitespaceOffset
    get() = startOffset + text.indexOfLast { it != ' ' }.coerceAtLeast(0)

  @JvmStatic
  fun isProbablyInsideTableCell(document: Document, caretOffset: Int): Boolean {
    if (caretOffset == 0) {
      return false
    }
    val text = document.charsSequence
    val lineNumber = document.getLineNumber(caretOffset)
    val lineStartOffset = document.getLineStartOffset(lineNumber)
    val lineEndOffset = document.getLineEndOffset(lineNumber)
    var leftBarFound = false
    for (offset in (caretOffset - 1) downTo lineStartOffset) {
      if (text[offset] == TableProps.SEPARATOR_CHAR) {
        leftBarFound = true
        break
      }
    }
    for (offset in caretOffset until lineEndOffset) {
      if (text[offset] == TableProps.SEPARATOR_CHAR) {
        return leftBarFound
      }
    }
    return false
  }

  @ApiStatus.Internal
  fun isFormattingOnTypeEnabledForTables(file: PsiFile): Boolean {
    if (!file.supportsMarkdown()) {
      return false
    }
    val settings = CodeStyle.getSettings(file)
    return MarkdownCodeInsightSettings.getInstance().state.reformatTablesOnType
           && file !in settings.excludedFiles
           && settings.getCustomSettings(MarkdownCustomCodeStyleSettings::class.java).FORMAT_TABLES
  }

  /**
   * This is a quick fix for calculating the correct text range of table separator row.
   * Currently, if the table is indented, the table separator element will contain line indentation as well.
   * The problem only occurs with table separator row - regular rows elements don't include leading indents.
   */
  @ApiStatus.Internal
  fun MarkdownTableSeparatorRow.calculateActualTextRange(): TextRange {
    val text = text
    val first = text.indexOfFirst { !it.isWhitespace() && it != '>'}
    val last = text.indexOfLast { !it.isWhitespace() }
    val end = when (last) {
      -1 -> this.textLength
      else -> last + 1
    }
    return TextRange(first.coerceAtLeast(0), end).shiftRight(startOffset)
  }

  /**
   * Tells whether live preview can paint this table as a grid.
   * The grid lines need aligned cells: the visual alignment must be on, and the table must fit in its row limit.
   * The table also needs the outer borders.
   */
  @ApiStatus.Internal
  @JvmStatic
  fun MarkdownTable.hasGrid(editor: Editor): Boolean =
    isMarkdownTableVisualAlignmentEnabled(editor) && hasCorrectBorders() && getRows(true).size < MarkdownTableAlignmentModel.MAX_ALIGNED_ROWS

  /**
   * The offsets of the `|` borders of a table row or a separator row, in document order.
   * Returns null for another element, or for a row with fewer than two borders.
   */
  @ApiStatus.Internal
  @JvmStatic
  fun findBorderOffsets(row: PsiElement, text: CharSequence): IntArray? {
    val offsets = IntArrayList()
    when (row) {
      is MarkdownTableRow -> row.firstChild
        ?.siblings(forward = true, withSelf = true)
        // The parser also gives the whitespace after the closing border the separator type.
        ?.filter { it.hasType(MarkdownTokenTypes.TABLE_SEPARATOR) && it !is MarkdownTableSeparatorRow && text[it.startOffset] == TableProps.SEPARATOR_CHAR }
        ?.forEach { offsets.add(it.startOffset) }
      is MarkdownTableSeparatorRow -> {
        val range = row.calculateActualTextRange()
        for (offset in range.startOffset until range.endOffset) {
          if (text[offset] == TableProps.SEPARATOR_CHAR) offsets.add(offset)
        }
      }
      else -> return null
    }
    return offsets.takeIf { it.size >= 2 }?.toIntArray()
  }
}