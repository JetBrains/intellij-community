// Copyright 2000-2021 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package org.intellij.plugins.markdown.editor.lists

import com.intellij.codeInsight.editorActions.AutoHardWrapHandler
import com.intellij.codeInsight.editorActions.enter.EnterHandlerDelegate
import com.intellij.ide.DataManager
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorModificationUtil
import com.intellij.openapi.editor.actionSystem.EditorActionHandler
import com.intellij.openapi.editor.actions.SplitLineAction
import com.intellij.openapi.util.Ref
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiFile
import com.intellij.psi.util.endOffset
import com.intellij.psi.util.isAncestor
import com.intellij.psi.util.parentOfType
import com.intellij.psi.util.siblings
import com.intellij.psi.util.startOffset
import com.intellij.util.text.CharArrayUtil
import org.intellij.plugins.markdown.editor.lists.ListRenumberUtils.obtainMarkerNumber
import org.intellij.plugins.markdown.editor.lists.ListRenumberUtils.renumberInBulk
import org.intellij.plugins.markdown.editor.lists.ListUtils.getLineIndentRange
import org.intellij.plugins.markdown.editor.lists.ListUtils.getLineIndentSpaces
import org.intellij.plugins.markdown.editor.lists.ListUtils.getListItemAt
import org.intellij.plugins.markdown.editor.lists.ListUtils.getListItemAtLineSafely
import org.intellij.plugins.markdown.editor.lists.ListUtils.list
import org.intellij.plugins.markdown.editor.lists.ListUtils.normalizedMarker
import org.intellij.plugins.markdown.lang.supportsMarkdown
import org.intellij.plugins.markdown.lang.psi.impl.MarkdownBlockQuote
import org.intellij.plugins.markdown.lang.psi.impl.MarkdownCodeFence
import org.intellij.plugins.markdown.lang.psi.impl.MarkdownListItem
import org.intellij.plugins.markdown.lang.psi.impl.MarkdownListNumber
import org.intellij.plugins.markdown.settings.MarkdownCodeInsightSettings
import org.intellij.plugins.markdown.util.MarkdownPsiUtil

/**
 * This handler does three things to the current list item:
 *   - if it has no contents and is in a top-level list, it is removed
 *   - if it has no contents and is in a nested list, it's nesting level is decreased (as if it was unindented)
 *   - otherwise, a new list item is created next to the current one
 *
 * This handler will also adjust list item numbers based on the [MarkdownCodeInsightSettings.State.renumberListsOnType] setting.
 */
@ExperimentalStdlibApi
internal class MarkdownListEnterHandlerDelegate: EnterHandlerDelegate {
  private var emptyItem: String? = null

  private val codeInsightSettings
    get() = MarkdownCodeInsightSettings.getInstance().state

  override fun invokeInsideIndent(newLineCharOffset: Int, editor: Editor, dataContext: DataContext): Boolean {
    val project = editor.project ?: return false
    if (!codeInsightSettings.smartEnterAndBackspace) {
      return false
    }
    val file = PsiDocumentManager.getInstance(project).getPsiFile(editor.document)
    return file?.supportsMarkdown(dataContext) == true
  }

  override fun preprocessEnter(
    file: PsiFile,
    editor: Editor,
    caretOffset: Ref<Int>,
    caretAdvance: Ref<Int>,
    dataContext: DataContext,
    originalHandler: EditorActionHandler?
  ): EnterHandlerDelegate.Result {
    emptyItem = null // if last post-processing ended with an exception, clear the state
    if (!codeInsightSettings.smartEnterAndBackspace) {
      return EnterHandlerDelegate.Result.Continue
    }
    if (!file.supportsMarkdown(dataContext)) {
      return EnterHandlerDelegate.Result.Continue
    }

    val document = editor.document
    PsiDocumentManager.getInstance(file.project).commitDocument(document)

    if (isInlineCodeFence(caretOffset.get(), file)) {
      val line = document.getLineNumber(caretOffset.get())
      val lineStart = document.getLineStartOffset(line)
      val lineIndent = document.charsSequence.subSequence(lineStart, caretOffset.get())
        .takeWhile { it == ' ' || it == '\t' }
      val newCaretOffset = caretOffset.get() + lineIndent.length + 1
      EditorModificationUtil.insertStringAtCaret(editor, "\n$lineIndent\n$lineIndent")
      editor.caretModel.moveToOffset(newCaretOffset)
      return EnterHandlerDelegate.Result.Stop
    }

    if (isInCodeFence(caretOffset.get(), file)) {
      return EnterHandlerDelegate.Result.Continue
    }

    if (DataManager.getInstance().loadFromDataContext(dataContext, SplitLineAction.SPLIT_LINE_KEY) == true) {
      return EnterHandlerDelegate.Result.Continue
    }

    if (DataManager.getInstance().loadFromDataContext(dataContext, AutoHardWrapHandler.AUTO_WRAP_LINE_IN_PROGRESS_KEY) == true) {
      editor.putUserData(AutoHardWrapHandler.AUTO_WRAP_LINE_IN_PROGRESS_KEY, true)
      return EnterHandlerDelegate.Result.Continue
    }

    val line = document.getLineNumber(caretOffset.get())
    if (line > 0) {
      val indentRange = document.getLineIndentRange(line)
      val insideIndent = !indentRange.isEmpty && caretOffset.get() <= indentRange.endOffset
      val prevLineBlank = document.getLineIndentRange(line - 1).endOffset == document.getLineEndOffset(line - 1)
      // this also works inside a block quote, since '>' is also treated as an indent for lists
      if (insideIndent && prevLineBlank) {
        // otherwise an item will be created, but it will be too far to be a part of the current list
        return EnterHandlerDelegate.Result.Continue
      }
    }

    val item = file.getListItemAt(caretOffset.get(), document) ?: return EnterHandlerDelegate.Result.Continue
    if (removeEmptyNestedItemLine(item, line, editor, file)) {
      caretOffset.set(editor.caretModel.offset)
      return EnterHandlerDelegate.Result.Stop
    }
    if (item.children.isEmpty()) {
      handleEmptyItem(item, editor, file, originalHandler, dataContext)
      caretOffset.set(editor.caretModel.offset)
      return EnterHandlerDelegate.Result.Stop
    }
    if (isAtMarkdownHardLineBreak(caretOffset.get(), document)) {
      return EnterHandlerDelegate.Result.Continue
    }

    val blockQuote = MarkdownPsiUtil.findNonWhiteSpacePrevSibling(file, caretOffset.get())?.parentOfType<MarkdownBlockQuote>()
    if (blockQuote != null && item.isAncestor(blockQuote)) {
      return EnterHandlerDelegate.Result.Continue
    }

    val itemLine = document.getLineNumber(item.startOffset)
    val markerElement = item.markerElement!!
    if (caretOffset.get() <= markerElement.startOffset) {
      return EnterHandlerDelegate.Result.Continue
    }
    val checkBox = item.checkBox
    val indentWithMarkerRange = document.getLineIndentRange(itemLine).union(markerElement.textRange)
    val itemPrefixRange = checkBox?.textRange?.let(indentWithMarkerRange::union) ?: indentWithMarkerRange

    if (itemPrefixRange.contains(caretOffset.get())) {
      caretOffset.set(itemPrefixRange.endOffset)
    }

    val lineEnd = document.getLineEndOffset(line)
    val isAtLineEnd = CharArrayUtil.shiftForward(document.charsSequence, caretOffset.get(), lineEnd, " \t") == lineEnd
    val nestedItem = if (isAtLineEnd) findNestedItemBelowLine(item, line, document, file) else null
    emptyItem = newItemPrefix(nestedItem ?: item, document, file)
    return EnterHandlerDelegate.Result.Default
  }

  /** Returns the text that starts a new empty item next to [item]: the indent, the marker and an empty check box. */
  private fun newItemPrefix(item: MarkdownListItem, document: Document, file: PsiFile): String {
    val indentSpaces = document.getLineIndentSpaces(document.getLineNumber(item.startOffset), file) ?: ""
    val checkBoxMarker = if (item.checkBox != null) CHECK_BOX_MARKER else ""
    return indentSpaces + item.normalizedMarker + checkBoxMarker
  }

  /**
   * Returns the direct child item of [item] on the line after [line].
   * A new item with the prefix of the returned item keeps that nested list under [item].
   */
  private fun findNestedItemBelowLine(item: MarkdownListItem, line: Int, document: Document, file: PsiFile): MarkdownListItem? {
    val nestedItem = file.getListItemAtLineSafely(line + 1, document) ?: return null
    return nestedItem.takeIf { it.list.parent == item }
  }

  /**
   * Returns `true` when the line [line] holds only the prefix of a new item of the nested list below it.
   * The parser reads such a line as text of [item], not as an empty item.
   */
  private fun isEmptyNestedItemLine(item: MarkdownListItem, line: Int, document: Document, file: PsiFile): Boolean {
    if (document.getLineNumber(item.startOffset) == line) {
      return false
    }
    val nestedItem = findNestedItemBelowLine(item, line, document, file) ?: return false
    val lineText = document.charsSequence.subSequence(document.getLineStartOffset(line), document.getLineEndOffset(line))
    return lineText.trimEnd() == newItemPrefix(nestedItem, document, file).trimEnd()
  }

  private fun removeEmptyNestedItemLine(item: MarkdownListItem, line: Int, editor: Editor, file: PsiFile): Boolean {
    val document = editor.document
    if (!isEmptyNestedItemLine(item, line, document, file)) {
      return false
    }
    val previousLineEnd = document.getLineStartOffset(line) - 1
    runWriteAction {
      document.deleteString(previousLineEnd, document.getLineEndOffset(line))
    }
    editor.caretModel.moveToOffset(previousLineEnd)
    return true
  }

  private fun isInCodeFence(caretOffset: Int, file: PsiFile): Boolean {
    if (caretOffset == 0) {
      return false
    }
    val element = file.findElementAt(caretOffset - 1) ?: return false
    return element.parentOfType<MarkdownCodeFence>(withSelf = true) != null
  }

  private fun isInlineCodeFence(caretOffset: Int, file: PsiFile): Boolean {
    if (caretOffset == 0) {
      return false
    }
    val document = file.viewProvider.document ?: return false
    val line = document.getLineNumber(caretOffset)
    return document.charsSequence.subSequence(document.getLineStartOffset(line), caretOffset).trimStart().startsWith("```") &&
           document.charsSequence.subSequence(caretOffset, document.getLineEndOffset(line)).trimStart().startsWith("```")
  }

  private fun isAtMarkdownHardLineBreak(offset: Int, document: Document): Boolean {
    val line = document.getLineNumber(offset)
    if (offset != document.getLineEndOffset(line)) {
      return false
    }
    val lineStart = document.getLineStartOffset(line)
    val chars = document.charsSequence
    return offset - 2 >= lineStart && chars[offset - 1] == ' ' && chars[offset - 2] == ' '
  }

  private fun handleEmptyItem(item: MarkdownListItem, editor: Editor, file: PsiFile, originalHandler: EditorActionHandler?, dataContext: DataContext) {
    val markerElement = item.markerElement!!
    val document = editor.document

    if (item.parentOfType<MarkdownListItem>(false) == null) {
      val backspaceHandler = MarkdownListMarkerBackspaceHandlerDelegate()
      val markerEnd = markerElement.endOffset
      item.checkBox?.textRange?.let { checkBoxRange ->
        runWriteAction {
          document.deleteString(checkBoxRange.startOffset, checkBoxRange.endOffset)
        }
      }
      editor.caretModel.moveToOffset(markerEnd)
      val char = editor.document.charsSequence[markerEnd - 1]

      backspaceHandler.beforeCharDeleted(char, file, editor)
      runWriteAction {
        document.deleteString(markerEnd - 1, markerEnd)
      }
      backspaceHandler.charDeleted(char, file, editor)
    }
    else {
      val unindentHandler = MarkdownListItemUnindentHandler(originalHandler)
      unindentHandler.execute(editor, editor.caretModel.currentCaret, dataContext)
    }
  }

  override fun postProcessEnter(file: PsiFile, editor: Editor, dataContext: DataContext): EnterHandlerDelegate.Result {
    if (editor.getUserData(AutoHardWrapHandler.AUTO_WRAP_LINE_IN_PROGRESS_KEY) == true) {
      editor.putUserData(AutoHardWrapHandler.AUTO_WRAP_LINE_IN_PROGRESS_KEY, null)
      return EnterHandlerDelegate.Result.Continue
    }
    val emptyItem = emptyItem ?: return EnterHandlerDelegate.Result.Continue // for smart cast

    val document = editor.document
    EditorModificationUtil.insertStringAtCaret(editor, emptyItem)
    PsiDocumentManager.getInstance(file.project).commitDocument(document)
    val item = file.getListItemAt(editor.caretModel.offset, document) ?: run {
      this.emptyItem = null
      return EnterHandlerDelegate.Result.Continue
    }
    val listNumberingType = codeInsightSettings.listNumberingType
    if (isEmptyNestedItemLine(item, document.getLineNumber(editor.caretModel.offset), document, file)) {
      // The parser reads an empty item directly after the text of its parent as a part of that text.
      // So `item` is the parent, and its number must stay.
      this.emptyItem = null
      return EnterHandlerDelegate.Result.Stop
    }
    if (codeInsightSettings.renumberListsOnType && listNumberingType != MarkdownCodeInsightSettings.ListNumberingType.PREVIOUS_NUMBER) {
      // Will fix numbering in a whole list
      item.list.renumberInBulk(document, recursive = false, restart = false, sequentially = listNumberingType == MarkdownCodeInsightSettings.ListNumberingType.SEQUENTIAL)
    } else {
      // Will only fix current item based on previous one
      val previousItem = item.siblings(forward = false, withSelf = false).filterIsInstance<MarkdownListItem>().firstOrNull()
      val previousNumber = previousItem?.obtainMarkerNumber()
      if (previousNumber != null) {
        val marker = item.markerElement as? MarkdownListNumber
        val currentNumber = when (listNumberingType) {
          MarkdownCodeInsightSettings.ListNumberingType.SEQUENTIAL -> previousNumber + 1
          MarkdownCodeInsightSettings.ListNumberingType.ONES -> 1
          MarkdownCodeInsightSettings.ListNumberingType.PREVIOUS_NUMBER -> previousNumber
        }
        marker?.replaceWithOtherNumber(currentNumber)
      }
    }

    // it is possible that there will be no pre-processing before next post-processing, see IDEA-270501 and EnterInLineCommentHandler
    this.emptyItem = null
    return EnterHandlerDelegate.Result.Stop
  }

  companion object {
    private const val CHECK_BOX_MARKER = "[ ] "

    private fun MarkdownListNumber.replaceWithOtherNumber(number: Int): MarkdownListNumber {
      return replaceWithText("${text.takeWhile(Char::isWhitespace)}$number$delimiter ") as MarkdownListNumber
    }
  }
}
