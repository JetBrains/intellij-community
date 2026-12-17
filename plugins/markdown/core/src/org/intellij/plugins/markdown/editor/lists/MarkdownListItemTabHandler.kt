// Copyright 2000-2021 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package org.intellij.plugins.markdown.editor.lists

import com.intellij.openapi.editor.Caret
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.actionSystem.EditorActionHandler
import com.intellij.psi.PsiFile
import com.intellij.psi.util.startOffset
import org.intellij.plugins.markdown.lang.psi.impl.MarkdownListItem

/**
 * This handler increases nesting of the current/selected list item(s) by a single level.
 * When the caret is inside the indent before the item marker (and there is no selection),
 * only the item's own line is indented; otherwise the children (paragraphs and lists) are indented as well.
 * With a selection, only the selected lines are indented.
 * The indentation width follows the fixed sublist indent setting, but is never smaller than the item's marker width.
 * Selected lines below a list item move to the next content column of that item or of its parent items.
 */
internal class MarkdownListItemTabHandler(baseHandler: EditorActionHandler?) : ListItemIndentUnindentHandlerBase(baseHandler) {

  override fun getIndentReplacements(item: MarkdownListItem, file: PsiFile, document: Document, caret: Caret): List<Replacement> {
    val itemInfo = ListItemInfo(item, document)
    val newIndent = itemInfo.indentInfo.subItemIndent(file)

    if (!caret.hasSelection() && caret.offset <= item.startOffset) {
      return listOfNotNull(itemInfo.indentInfo.changeLineIndent(itemInfo.lines.first, newIndent, document, file))
    }
    val lastLine = if (caret.hasSelection()) document.getLineNumber(caret.selectionEnd - 1) else itemInfo.lines.last
    return itemInfo.changeIndent(newIndent).filter { document.getLineNumber(it.range.startOffset) <= lastLine }
  }

  override fun getIndentBelowListItem(indent: Int, contentColumns: Sequence<Int>): Int? =
    contentColumns.filter { it > indent }.minOrNull()
}
