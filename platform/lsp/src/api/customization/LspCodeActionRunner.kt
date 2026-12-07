// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.lsp.api.customization

import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.util.NlsContexts
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.lsp.api.LspClient
import com.intellij.util.concurrency.annotations.RequiresEdt
import org.jetbrains.annotations.ApiStatus

/**
 * Runs the code actions of one kind at the caret or at the selection, the way the Inline and Extract refactorings do.
 * A plugin uses it for an IDE action that the server serves with a code action kind, for example a Generate action.
 *
 * The [CodeAction](https://microsoft.github.io/language-server-protocol/specification#codeAction) objects go through
 * [LspCodeActionsSupport.createIntentionAction]. [LspCodeActionsSupport.showInIntentionPopup] does not filter them.
 */
@ApiStatus.Experimental
abstract class LspCodeActionRunner {
  /**
   * Whether the server of [lspClient] lists [kind] or a child kind of [kind] for [file].
   * The static capabilities and the dynamic `textDocument/codeAction` registrations count.
   * A capability without `codeActionKinds` counts for each kind.
   */
  abstract fun supportsCodeActionKind(lspClient: LspClient, file: VirtualFile, kind: String): Boolean

  /**
   * Requests the code actions of [kinds] at the caret or at the selection of [editor], and applies the result.
   *
   * [kinds] is a preference order: the actions come from the first kind that gives an enabled action.
   * An action of a child kind counts, unless [exactKind] is `true`.
   * One action applies at once, and more actions open a chooser with [popupTitle].
   * No action shows [noActionsMessage] as an error hint, or the reason of a disabled action.
   */
  @RequiresEdt
  abstract fun requestAndApply(
    lspClients: List<LspClient>,
    editor: Editor,
    file: VirtualFile,
    kinds: List<String>,
    progressTitle: @NlsContexts.ModalProgressTitle String,
    noActionsMessage: @NlsContexts.HintText String,
    popupTitle: @NlsContexts.PopupTitle String,
    exactKind: Boolean = false,
  )

  companion object {
    @JvmStatic
    fun getInstance(): LspCodeActionRunner = service()
  }
}
