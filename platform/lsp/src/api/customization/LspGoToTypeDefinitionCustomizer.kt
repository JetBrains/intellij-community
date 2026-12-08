// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.lsp.api.customization

import com.intellij.openapi.vfs.VirtualFile

sealed class LspGoToTypeDefinitionCustomizer

open class LspGoToTypeDefinitionSupport : LspGoToTypeDefinitionCustomizer() {
  /**
   * Whether the IDE asks the server for type definitions in [file].
   */
  open fun shouldAskServerForTypeDefinitions(file: VirtualFile): Boolean = true
}

object LspGoToTypeDefinitionDisabled : LspGoToTypeDefinitionCustomizer()
