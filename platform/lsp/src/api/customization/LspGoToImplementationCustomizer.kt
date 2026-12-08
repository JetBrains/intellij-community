// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.lsp.api.customization

import com.intellij.openapi.vfs.VirtualFile

sealed class LspGoToImplementationCustomizer

open class LspGoToImplementationSupport : LspGoToImplementationCustomizer() {
  /**
   * Whether the IDE asks the server for implementations in [file].
   * The inheritance markers respect it too.
   */
  open fun shouldAskServerForImplementations(file: VirtualFile): Boolean = true
}

object LspGoToImplementationDisabled : LspGoToImplementationCustomizer()
