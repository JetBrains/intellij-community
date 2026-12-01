// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.lsp.api.customization

import com.intellij.platform.lsp.api.LspClient
import org.eclipse.lsp4j.WorkspaceSymbol
import org.jetbrains.annotations.ApiStatus

/**
 * Lets [LspWorkspaceSymbolNavigationItem] navigate to a [WorkspaceSymbol] through the implementation module.
 * The implementation module knows the static and the dynamic server capabilities.
 */
@ApiStatus.Internal
abstract class LspWorkspaceSymbolInternalService {
  /**
   * Starts a navigation to [workspaceSymbol] and returns before the navigation completes.
   * A newer navigation in the project cancels this navigation.
   *
   * If [workspaceSymbol] has a URI and no range, sends the
   * [workspaceSymbol/resolve](https://microsoft.github.io/language-server-protocol/specification/#workspace_symbolResolve)
   * request in the background if the server supports it at the time of the call.
   * Navigates to the start of the range.
   * Opens the file and keeps its caret if the server does not support the request or the request fails.
   */
  abstract fun navigateToWorkspaceSymbol(lspClient: LspClient, workspaceSymbol: WorkspaceSymbol, requestFocus: Boolean)
}
