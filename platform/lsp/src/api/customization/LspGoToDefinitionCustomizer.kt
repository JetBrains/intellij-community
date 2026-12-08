// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.lsp.api.customization

import com.intellij.openapi.vfs.VirtualFile

sealed class LspGoToDefinitionCustomizer

open class LspGoToDefinitionSupport : LspGoToDefinitionCustomizer() {
  /**
   * Whether the IDE asks the server for definitions in [file].
   */
  open fun shouldAskServerForDefinitions(file: VirtualFile): Boolean = true
}

object LspGoToDefinitionDisabled : LspGoToDefinitionCustomizer()
