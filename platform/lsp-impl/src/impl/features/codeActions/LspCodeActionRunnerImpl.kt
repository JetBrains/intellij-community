// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.lsp.impl.features.codeActions

import com.intellij.openapi.editor.Editor
import com.intellij.openapi.util.NlsContexts
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.lsp.api.LspClient
import com.intellij.platform.lsp.api.customization.LspCodeActionRunner
import com.intellij.platform.lsp.impl.LspClientImpl
import com.intellij.platform.lsp.impl.supportsCodeActionsOfKind

internal class LspCodeActionRunnerImpl : LspCodeActionRunner() {
  override fun supportsCodeActionKind(lspClient: LspClient, file: VirtualFile, kind: String): Boolean =
    (lspClient as LspClientImpl).supportsCodeActionsOfKind(file, kind)

  override fun requestAndApply(
    lspClients: List<LspClient>,
    editor: Editor,
    file: VirtualFile,
    kinds: List<String>,
    progressTitle: @NlsContexts.ModalProgressTitle String,
    noActionsMessage: @NlsContexts.HintText String,
    popupTitle: @NlsContexts.PopupTitle String,
    exactKind: Boolean,
  ) {
    requestAndApplyCodeActions(
      lspClients.map { it as LspClientImpl }, editor, file, kinds, progressTitle, noActionsMessage, popupTitle, exactKind = exactKind,
    )
  }
}
