// Copyright 2000-2021 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package org.intellij.plugins.markdown.editor.lists

import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.editor.Caret
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.actionSystem.EditorActionHandler
import com.intellij.openapi.editor.actionSystem.EditorWriteActionHandler
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiFile
import com.intellij.psi.util.endOffset
import com.intellij.psi.util.parentsOfType
import com.intellij.psi.util.startOffset
import org.intellij.plugins.markdown.editor.lists.ListUtils.getLineIndentInnerSpacesLength
import org.intellij.plugins.markdown.editor.lists.ListUtils.getLineIndentRange
import org.intellij.plugins.markdown.editor.lists.ListUtils.getLineIndentSpaces
import org.intellij.plugins.markdown.editor.lists.ListUtils.getListItemAtLine
import org.intellij.plugins.markdown.editor.lists.Replacement.Companion.replaceSafelyIn
import org.intellij.plugins.markdown.editor.tables.TableUtils
import org.intellij.plugins.markdown.lang.psi.impl.MarkdownBlockQuote
import org.intellij.plugins.markdown.lang.psi.impl.MarkdownCodeBlock
import org.intellij.plugins.markdown.lang.psi.impl.MarkdownCodeFence
import org.intellij.plugins.markdown.lang.supportsMarkdown
import org.intellij.plugins.markdown.lang.psi.impl.MarkdownListItem
import org.intellij.plugins.markdown.settings.MarkdownCodeInsightSettings

/**
 * This is a base class for classes, handling indenting/unindenting of list items.
 * It collects selected items (or the ones the carets are inside) and calls [doIndentUnindent] and [updateNumbering] on them one by one.
 */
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
    val firstLinesOfSelectedItems = getFirstLinesOfSelectedItems(caret, document, file)
    if (firstLinesOfSelectedItems.isEmpty() && caret.hasSelection()) {
      return handleLinesBelowListItem(caret, file, document)
    }

    if (isCaretInsideNestedContentOfListItem(caret, file)) return false

    // use lines instead of items, because items may become invalid before used
    var indentPerformed = false
    for (line in firstLinesOfSelectedItems) {
      psiDocumentManager.commitDocument(document)
      val item = file.getListItemAtLine(line, document)!!
      if (!doIndentUnindent(item, file, document, caret)) {
        continue
      }
      indentPerformed = true
      if (MarkdownCodeInsightSettings.getInstance().state.renumberListsOnType) {
        psiDocumentManager.commitDocument(document)
        @Suppress("name_shadowing") // item is not valid anymore, but line didn't change
        val item = file.getListItemAtLine(line, document) ?: continue
        updateNumbering(item, file, document)
      }
    }
    return firstLinesOfSelectedItems.isNotEmpty() && indentPerformed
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


  private fun getFirstLinesOfSelectedItems(caret: Caret, document: Document, file: PsiFile): List<Int> {
    var line = document.getLineNumber(caret.selectionStart)
    val lastLine = if (caret.hasSelection()) document.getLineNumber(caret.selectionEnd - 1) else line

    val lines = mutableListOf<Int>()
    while (line <= lastLine) {
      val item = file.getListItemAtLine(line, document)
      // an item starting before the selection is not considered selected, its inner lines are handled as plain text
      if (item == null || caret.hasSelection() && document.getLineNumber(item.startOffset) < line) {
        line++
        continue
      }

      lines.add(line)
      line = document.getLineNumber(item.endOffset) + 1
    }
    return lines
  }

  private fun handleLinesBelowListItem(caret: Caret, file: PsiFile, document: Document): Boolean {
    val firstLine = document.getLineNumber(caret.selectionStart)
    val lineAbove = (firstLine - 1 downTo 0).firstOrNull { !document.isBlankLine(it) } ?: return false
    val itemAbove = file.getListItemAtLine(lineAbove, document) ?: return false

    val lines = firstLine..document.getLineNumber(caret.selectionEnd - 1)
    val textLines = lines.filterNot { document.isBlankLine(it) }
    if (textLines.any { document.getQuotePrefix(it, file) != document.getQuotePrefix(lineAbove, file) }) return false
    val indent = textLines.minOfOrNull { document.getLineIndentInnerSpacesLength(it, file)!! } ?: return false

    val contentColumns = itemAbove.parentsOfType<MarkdownListItem>(withSelf = true).map { ListItemInfo(it, document).indentInfo.subItemIndent() }
    val newIndent = getIndentBelowListItem(indent, contentColumns) ?: return false

    lines.mapNotNull { ListItemIndentInfo(indent, 0).changeLineIndent(it, newIndent, document, file) }.replaceSafelyIn(document)
    return true
  }

  /** Returns the new indent of the selected lines below a list item, or `null` to give the action to the base handler */
  protected open fun getIndentBelowListItem(indent: Int, contentColumns: Sequence<Int>): Int? = null

  /** If this method returns `true`, then the document is committed and [updateNumbering] is called */
  protected abstract fun doIndentUnindent(item: MarkdownListItem, file: PsiFile, document: Document, caret: Caret): Boolean

  protected abstract fun updateNumbering(item: MarkdownListItem, file: PsiFile, document: Document)

  private fun Document.isBlankLine(line: Int): Boolean = getLineIndentRange(line).endOffset == getLineEndOffset(line)

  private fun Document.getQuotePrefix(line: Int, file: PsiFile): String = getLineIndentSpaces(line, file)!!.trimEnd()
}
