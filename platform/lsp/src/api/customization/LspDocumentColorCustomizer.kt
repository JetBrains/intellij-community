// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.lsp.api.customization

import com.intellij.openapi.vfs.VirtualFile

sealed class LspDocumentColorCustomizer

open class LspDocumentColorSupport : LspDocumentColorCustomizer() {
  /**
   * Whether the IDE asks the server for colors in [file].
   */
  open fun shouldAskServerForDocumentColors(file: VirtualFile): Boolean = true
}

object LspDocumentColorDisabled : LspDocumentColorCustomizer()
