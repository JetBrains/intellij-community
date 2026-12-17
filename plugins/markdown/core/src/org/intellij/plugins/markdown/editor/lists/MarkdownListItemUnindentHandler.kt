// Copyright 2000-2021 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package org.intellij.plugins.markdown.editor.lists

import com.intellij.openapi.editor.Caret
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.actionSystem.EditorActionHandler
import com.intellij.psi.PsiFile
import com.intellij.psi.util.parentOfType
import org.intellij.plugins.markdown.editor.lists.ListUtils.getLineIndentInnerSpacesLength
import org.intellij.plugins.markdown.editor.lists.ListUtils.getLineIndentRange
import org.intellij.plugins.markdown.lang.psi.impl.MarkdownListItem

/**
 * This handler decreases nesting of the current/selected list item(s), if it is nested at all.
 * Without a selection, an item indented deeper than the standard sub-item indent of its parent is first aligned to that indent.
 * The children (paragraphs and lists) are unindented as well.
 */
internal class MarkdownListItemUnindentHandler(baseHandler: EditorActionHandler?) : ListItemIndentUnindentHandlerBase(baseHandler) {

  override fun getIndentReplacements(item: MarkdownListItem, file: PsiFile, document: Document, caret: Caret): List<Replacement> {
    val itemInfo = ListItemInfo(item, document)
    val line = document.getLineNumber(caret.offset)
    if (!caret.hasSelection() && line > itemInfo.lines.first && line == itemInfo.lines.last) {
      // Tab on an empty numbered item gives a line that the parser includes in the paragraph of the parent.
      val content = document.charsSequence.subSequence(document.getLineIndentRange(line).endOffset, document.getLineEndOffset(line))
      val indent = document.getLineIndentInnerSpacesLength(line, file) ?: return emptyList()
      if (indent >= itemInfo.indentInfo.subItemIndent() && EMPTY_NESTED_ITEM.matches(content)) {
        return listOfNotNull(ListItemIndentInfo(indent, 0).changeLineIndent(line, itemInfo.indentInfo.indent, document, file))
      }
    }

    val outerItem = item.parentOfType<MarkdownListItem>()
    if (outerItem == null) {
      if (document.getLineIndentRange(itemInfo.lines.first).isEmpty) return emptyList()
      return itemInfo.changeIndent(0)
    }

    val outerInfo = ListItemInfo(outerItem, document)

    // without a selection, an item indented deeper than the standard sub-item indent is first aligned to that indent
    // The sub-item indent follows the fixed-indent setting or the marker width, just like Tab
    val subItemIndent = outerInfo.indentInfo.subItemIndent(file)
    val newIndent = if (!caret.hasSelection() && itemInfo.indentInfo.indent > subItemIndent) subItemIndent else outerInfo.indentInfo.indent

    return itemInfo.changeIndent(newIndent)
  }
}

/** A sublist that follows paragraph text starts with 1, so a line with another number is text. */
private val EMPTY_NESTED_ITEM = Regex("""1[.)][ \t]*""")
