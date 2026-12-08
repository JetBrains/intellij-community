// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.lsp.api.customization

import com.intellij.openapi.vfs.VirtualFile

sealed class LspDocumentSymbolCustomizer {
  @Deprecated("Override or call LspDocumentSymbolSupport.shouldAskServerForStructureView(file) instead")
  abstract val structureViewSupport: Boolean
  @Deprecated("Override or call LspDocumentSymbolSupport.shouldAskServerForBreadcrumbs(file) instead")
  abstract val breadcrumbsSupport: Boolean
}

/**
 * Handles [textDocument/documentSymbol](https://microsoft.github.io/language-server-protocol/specification/#textDocument_documentSymbol) requests.
 *
 * @see LspSymbolKindCustomizer
 */
open class LspDocumentSymbolSupport : LspDocumentSymbolCustomizer() {
  /**
   * Controls the Structure tool window & File Structure popup.
   */
  @Deprecated("Override or call LspDocumentSymbolSupport.shouldAskServerForStructureView(file) instead")
  override val structureViewSupport: Boolean = true

  /**
   * Controls breadcrumbs, but also sticky lines, diff viewer headers and items in the Recent Locations popup.
   * It also controls the members in the navigation bar when "Show members in navigation bar" is on.
   */
  @Deprecated("Override or call LspDocumentSymbolSupport.shouldAskServerForBreadcrumbs(file) instead")
  override val breadcrumbsSupport: Boolean = true

  /**
   * Whether the IDE asks the server for the document symbols of [file] for the structure view.
   * Returns [structureViewSupport] by default.
   */
  open fun shouldAskServerForStructureView(file: VirtualFile): Boolean =
    @Suppress("DEPRECATION")
    structureViewSupport

  /**
   * Whether the IDE asks the server for the document symbols of [file] for breadcrumbs.
   * Returns [breadcrumbsSupport] by default.
   */
  open fun shouldAskServerForBreadcrumbs(file: VirtualFile): Boolean =
    @Suppress("DEPRECATION")
    breadcrumbsSupport
}

object LspDocumentSymbolDisabled : LspDocumentSymbolCustomizer() {
  @Deprecated("Override or call LspDocumentSymbolSupport.shouldAskServerForStructureView(file) instead")
  override val structureViewSupport: Boolean = false
  @Deprecated("Override or call LspDocumentSymbolSupport.shouldAskServerForBreadcrumbs(file) instead")
  override val breadcrumbsSupport: Boolean = false
}