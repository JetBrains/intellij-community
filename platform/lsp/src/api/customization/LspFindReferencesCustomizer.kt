// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.lsp.api.customization

import com.intellij.openapi.vfs.VirtualFile

sealed class LspFindReferencesCustomizer

open class LspFindReferencesSupport : LspFindReferencesCustomizer() {
  /**
   * Whether the IDE asks the server for references in [file].
   */
  open fun shouldAskServerForReferences(file: VirtualFile): Boolean = true
}

object LspFindReferencesDisabled : LspFindReferencesCustomizer()
