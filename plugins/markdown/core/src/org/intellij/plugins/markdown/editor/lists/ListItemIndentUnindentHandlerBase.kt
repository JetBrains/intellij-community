// Copyright 2000-2021 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package org.intellij.plugins.markdown.editor.lists

import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.editor.Caret
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.actionSystem.EditorActionHandler
import com.intellij.openapi.editor.actionSystem.EditorWriteActionHandler
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.util.endOffset
import com.intellij.psi.util.parentsOfType
import com.intellij.psi.util.startOffset
import org.intellij.plugins.markdown.editor.lists.ListUtils.getLineIndentInnerSpacesLength
import org.intellij.plugins.markdown.editor.lists.ListUtils.getLineIndentRange
import org.intellij.plugins.markdown.editor.lists.ListUtils.getLineIndentSpaces
import org.intellij.plugins.markdown.editor.lists.ListUtils.getListItemAtLine
import org.intellij.plugins.markdown.editor.lists.ListUtils.itemsOnSameLine
import org.intellij.plugins.markdown.editor.tables.TableUtils
import org.intellij.plugins.markdown.lang.psi.impl.MarkdownBlockQuote
import org.intellij.plugins.markdown.lang.psi.impl.MarkdownCodeBlock
import org.intellij.plugins.markdown.lang.psi.impl.MarkdownCodeFence
import org.intellij.plugins.markdown.lang.psi.impl.MarkdownListItem
import org.intellij.plugins.markdown.lang.supportsMarkdown
import org.intellij.plugins.markdown.settings.MarkdownCodeInsightSettings

/** Changes the indentation of the selected items before it updates their numbers. */
internal abstract class ListItemIndentUnindentHandlerBase(private val baseHandler: EditorActionHandler?) : EditorWriteActionHandler.ForEachCaret() {

  override fun isEnabledForCaret(editor: Editor, caret: Caret, dataContext: DataContext?): Boolean =
    baseHandler?.isEnabled(editor, caret, dataContext) == true

  override fun executeWriteAction(editor: Editor, caret: Caret?, dataContext: DataContext?) {
    val enabled = MarkdownCodeInsightSettings.getInstance().state.adjustListIndentation
    if (caret == null || !enabled || !doExecuteAction(editor, caret, dataContext)) {
      baseHandler?.execute(editor, caret, dataContext)
    }
  }

  private fun doExecuteAction(editor: Editor, caret: Caret, dataContext: DataContext?): Boolean {
    val project = editor.project ?: return false
    val psiDocumentManager = PsiDocumentManager.getInstance(project)

    val document = editor.document
    val file = psiDocumentManager.getPsiFile(document) ?: return false
    if (!file.supportsMarkdown(dataContext)) {
      return false
    }

    psiDocumentManager.commitDocument(document)
    val firstLine = document.getLineNumber(caret.selectionStart)
    val lastLine = if (caret.hasSelection()) document.getLineNumber(caret.selectionEnd - 1) else firstLine
    val selectedLines = firstLine..lastLine
    val items = getSelectedItems(selectedLines, caret.hasSelection(), document, file)
    val replacements = if (items.isEmpty() && caret.hasSelection()) {
      getReplacementsBelowListItem(selectedLines, file, document)
    }
    else {
      if (isCaretInsideNestedContentOfListItem(caret, file)) return false
      items.flatMap { getIndentReplacements(it, file, document, caret) }
    }
    if (replacements.isEmpty()) return false

    // Without a selection, the caret can be below the first line of the item. The first replacement is on the first line that moves.
    val movedLines = if (caret.hasSelection()) selectedLines else document.getLineNumber(replacements.first().range.startOffset).let { it..it }
    ListRenumberUtils.applyIndentAndRenumber(file, document, movedLines, replacements)
    return true
  }

  private fun isCaretInsideNestedContentOfListItem(caret: Caret, file: PsiFile): Boolean {
    val element = file.findElementAt(caret.offset) ?: return false
    val document = file.viewProvider.document
    val insideTableCell = document != null && TableUtils.isProbablyInsideTableCell(document, caret.offset)
    var current: PsiElement? = element
    while (current != null) {
      when (current) {
        is MarkdownCodeFence, is MarkdownCodeBlock, is MarkdownBlockQuote -> return true
        is MarkdownListItem -> return insideTableCell
      }
      current = current.parent
    }
    return false
  }

  private fun getSelectedItems(selection: IntRange, hasSelection: Boolean, document: Document, file: PsiFile): List<MarkdownListItem> {
    var line = selection.first
    val items = mutableListOf<MarkdownListItem>()
    while (line <= selection.last) {
      val item = file.getListItemAtLine(line, document)
      // an item starting before the selection is not considered selected, its inner lines are handled as plain text
      if (item == null || hasSelection && document.getLineNumber(item.startOffset) < line) {
        line++
        continue
      }

      val start = document.getLineStartOffset(document.getLineNumber(item.startOffset))
      val outermost = item.itemsOnSameLine(start).last()
      items.add(outermost)
      line = document.getLineNumber(outermost.endOffset) + 1
    }
    return items
  }

  private fun getReplacementsBelowListItem(lines: IntRange, file: PsiFile, document: Document): List<Replacement> {
    val lineAbove = (lines.first - 1 downTo 0).firstOrNull { !document.isBlankLine(it) } ?: return emptyList()
    val itemAbove = file.getListItemAtLine(lineAbove, document) ?: return emptyList()

    val textLines = lines.filterNot { document.isBlankLine(it) }
    if (textLines.any { document.getQuotePrefix(it, file) != document.getQuotePrefix(lineAbove, file) }) return emptyList()
    val indent = textLines.minOfOrNull { document.getLineIndentInnerSpacesLength(it, file)!! } ?: return emptyList()

    val contentColumns = itemAbove.parentsOfType<MarkdownListItem>(withSelf = true).map { ListItemInfo(it, document).indentInfo.subItemIndent() }
    val newIndent = getIndentBelowListItem(indent, contentColumns) ?: return emptyList()

    return lines.mapNotNull { ListItemIndentInfo(indent, 0).changeLineIndent(it, newIndent, document, file) }
  }

  /** Returns the new indent of the selected lines below a list item, or `null` to give the action to the base handler */
  protected open fun getIndentBelowListItem(indent: Int, contentColumns: Sequence<Int>): Int? = null

  protected abstract fun getIndentReplacements(item: MarkdownListItem, file: PsiFile, document: Document, caret: Caret): List<Replacement>

  private fun Document.isBlankLine(line: Int): Boolean = getLineIndentRange(line).endOffset == getLineEndOffset(line)

  private fun Document.getQuotePrefix(line: Int, file: PsiFile): String = getLineIndentSpaces(line, file)!!.trimEnd()
}
