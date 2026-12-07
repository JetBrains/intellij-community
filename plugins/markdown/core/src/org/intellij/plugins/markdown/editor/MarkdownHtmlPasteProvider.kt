// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.intellij.plugins.markdown.editor

import com.intellij.ide.PasteProvider
import com.intellij.markdown.utils.ClipboardHtmlMarkdown
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.actionSystem.EditorAction
import com.intellij.openapi.editor.actionSystem.EditorTextInsertHandler
import com.intellij.openapi.editor.actions.PasteAction
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.util.TextRange
import com.intellij.psi.util.PsiEditorUtil
import org.intellij.plugins.markdown.lang.isAirPrompt
import org.intellij.plugins.markdown.lang.isMarkdownType
import java.awt.datatransfer.StringSelection
import java.awt.datatransfer.Transferable

internal class MarkdownHtmlPasteProvider : PasteProvider {
  override fun performPaste(dataContext: DataContext) {
    val editor = dataContext.getData(CommonDataKeys.EDITOR) ?: return
    val transferable = dataContext.getData(PasteAction.TRANSFERABLE_PROVIDER)?.produce() ?: return
    val pasteAction = ActionManager.getInstance().getAction(IdeActions.ACTION_EDITOR_PASTE) as? EditorAction
    val handler = pasteAction?.getHandlerOfType(EditorTextInsertHandler::class.java) ?: return
    val markdown = markdown(editor, transferable)
    val paste = if (markdown != null) StringSelection(markdown) else PlainTextPaste(transferable)
    handler.execute(editor, dataContext) { paste }
  }

  override fun isPasteEnabled(dataContext: DataContext): Boolean {
    val editor = dataContext.getData(CommonDataKeys.EDITOR) ?: return false
    val file = FileDocumentManager.getInstance().getFile(editor.document) ?: return false
    if (!file.fileType.isMarkdownType() || file.isAirPrompt()) return false
    val transferable = dataContext.getData(PasteAction.TRANSFERABLE_PROVIDER)?.produce() ?: return false
    return transferable !is PlainTextPaste && ClipboardHtmlMarkdown.hasHtml(transferable)
  }

  override fun isPastePossible(dataContext: DataContext): Boolean = true

  override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

  private fun markdown(editor: Editor, transferable: Transferable): String? {
    val file = PsiEditorUtil.getPsiFile(editor)
    val selection = TextRange(editor.selectionModel.selectionStart, editor.selectionModel.selectionEnd)
    if (isInIgnoredContext(file, selection)) return null
    return ClipboardHtmlMarkdown.of(transferable)
  }
}

private class PlainTextPaste(transferable: Transferable) : Transferable by transferable
