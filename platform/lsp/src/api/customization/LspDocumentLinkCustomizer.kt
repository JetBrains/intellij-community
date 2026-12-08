// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.lsp.api.customization

import com.intellij.openapi.vfs.VirtualFile

sealed class LspDocumentLinkCustomizer

open class LspDocumentLinkSupport : LspDocumentLinkCustomizer() {
  /**
   * Whether the IDE asks the server for document links in [file].
   */
  open fun shouldAskServerForDocumentLinks(file: VirtualFile): Boolean = true
}

object LspDocumentLinkDisabled : LspDocumentLinkCustomizer()
