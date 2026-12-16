// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.lsp.util

import com.intellij.CommonBundle
import com.intellij.codeInsight.hint.HintManager
import com.intellij.openapi.application.readAndEdtWriteAction
import com.intellij.openapi.command.CommandProcessor
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.util.NlsSafe
import com.intellij.platform.ide.progress.runWithModalProgressBlocking
import com.intellij.platform.lsp.api.Lsp4jServer
import com.intellij.platform.lsp.api.LspBundle
import com.intellij.platform.lsp.api.LspClient
import com.intellij.platform.lsp.api.customization.LspIntentionAction
import org.eclipse.lsp4j.CodeAction
import org.eclipse.lsp4j.RenameParams
import org.eclipse.lsp4j.WorkspaceEdit
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException
import org.jetbrains.annotations.ApiStatus
import java.util.concurrent.CompletableFuture

/**
 * Sends `textDocument/rename` with [params] under a modal progress and applies the answer of the server, as the LSP rename handler does.
 * A client that sends more fields passes a subclass of [RenameParams].
 */
@ApiStatus.Internal
fun performLspRename(editor: Editor?, lspClient: LspClient, params: RenameParams) {
  performLspRename(editor, lspClient) { it.textDocumentService.rename(params) }
}

/**
 * Sends the rename [request] under a modal progress and applies the answer of the server, as the LSP rename handler does.
 * An error of the server shows as a hint at the caret of [editor], or in a dialog with no editor, such as a rename in the project view.
 *
 * For example, a client asks the server for the form of a file rename with `workspace/willRenameFiles` and the same old and new URI.
 */
@ApiStatus.Experimental
fun performLspRename(editor: Editor?, lspClient: LspClient, request: (Lsp4jServer) -> CompletableFuture<WorkspaceEdit?>) {
  try {
    runWithModalProgressBlocking(lspClient.project, LspBundle.message("lsp.rename.progress.title")) {
      val workspaceEdit = lspClient.sendRequest(request) ?: return@runWithModalProgressBlocking
      readAndEdtWriteAction {
        val action = LspIntentionAction(lspClient, CodeAction().apply { edit = workspaceEdit })
        if (!action.isAvailable()) return@readAndEdtWriteAction value(Unit)
        // A caller can run outside a command, such as "More options" of an inline rename, and a document changes only in a command.
        writeAction {
          CommandProcessor.getInstance().executeCommand(lspClient.project, { action.invoke(null) },
                                                        LspBundle.message("lsp.rename.action.text"), null)
        }
      }
    }
  }
  catch (e: ResponseErrorException) {
    e.responseError?.message?.let { message: @NlsSafe String ->
      if (editor == null) {
        Messages.showErrorDialog(lspClient.project, message, CommonBundle.getErrorTitle())
        return
      }
      val offset = editor.caretModel.offset
      HintManager.getInstance().showErrorHint(
        editor, message, offset, offset, HintManager.ABOVE,
        HintManager.HIDE_BY_ANY_KEY or HintManager.HIDE_BY_TEXT_CHANGE or HintManager.UPDATE_BY_SCROLLING,
        3000
      )
    }
  }
}
