// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.lsp.api.customization

import com.intellij.openapi.vfs.VirtualFile

sealed class LspHoverCustomizer

open class LspHoverSupport : LspHoverCustomizer() {
  /**
   * Whether the IDE asks the server for hover information in [file].
   * When false, Ctrl+hover doesn't ask the server either.
   */
  open fun shouldAskServerForHover(file: VirtualFile): Boolean = true
}

object LspHoverDisabled : LspHoverCustomizer()
