// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.lsp.api.customization

import com.intellij.navigation.ItemPresentation
import com.intellij.navigation.NavigationItem
import com.intellij.openapi.components.service
import com.intellij.platform.lsp.api.LspClient
import com.intellij.platform.lsp.api.LspServer
import com.intellij.util.PathUtil
import org.eclipse.lsp4j.WorkspaceSymbol
import javax.swing.Icon

/**
 * Navigation item for LSP Workspace Symbol. Construct with server and original WorkspaceSymbol.
 */
data class LspWorkspaceSymbolNavigationItem(
  /** The client of the server that sent [workspaceSymbol]. */
  val lspClient: LspClient,
  /** The symbol from the `workspace/symbol` response. Do not change it. */
  val workspaceSymbol: WorkspaceSymbol,
) : NavigationItem {

  @Deprecated("Use the LspClient constructor")
  @Suppress("DEPRECATION")
  constructor(lspServer: LspServer, workspaceSymbol: WorkspaceSymbol) : this(lspServer as LspClient, workspaceSymbol)

  override fun getName(): String = workspaceSymbol.name

  /**
   * The dot-joined container and symbol name, from the `containerName` of the `workspace/symbol` response.
   * The name alone when the server sends no container.
   */
  val qualifiedName: String
    get() {
      val containerName = workspaceSymbol.containerName
      return if (containerName.isNullOrEmpty()) name else "$containerName.$name"
    }

  override fun getPresentation(): ItemPresentation {
    val symbolKindCustomizer = lspClient.descriptor.lspCustomization.symbolKindCustomizer
    val icon: Icon? = symbolKindCustomizer.getIcon(workspaceSymbol.kind)
    return object : ItemPresentation {
      override fun getPresentableText(): String = name
      override fun getLocationString(): String = PathUtil.getFileName(workspaceSymbol.location.left?.uri
                                                                      ?: workspaceSymbol.location.right?.uri ?: "")

      override fun getIcon(unused: Boolean): Icon? = icon
    }
  }

  override fun navigate(requestFocus: Boolean) {
    service<LspWorkspaceSymbolInternalService>().navigateToWorkspaceSymbol(lspClient, workspaceSymbol, requestFocus)
  }

  override fun canNavigate(): Boolean = true

  override fun canNavigateToSource(): Boolean = canNavigate()
}