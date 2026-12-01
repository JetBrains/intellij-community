// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.lsp.impl.features.workspaceSymbol

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.openapi.application.readAction
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.backend.navigation.NavigationRequest
import com.intellij.platform.ide.navigation.NavigationOptions
import com.intellij.platform.ide.navigation.NavigationService
import com.intellij.platform.lsp.api.LspClient
import com.intellij.platform.lsp.api.LspClient.Companion.DEFAULT_REQUEST_TIMEOUT_MS
import com.intellij.platform.lsp.api.customization.LspWorkspaceSymbolInternalService
import com.intellij.platform.lsp.impl.LspClientImpl
import com.intellij.platform.lsp.impl.LspCoroutineScopeService
import com.intellij.platform.lsp.impl.supportsWorkspaceSymbolResolve
import com.intellij.platform.lsp.util.getOffsetInDocument
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.WorkspaceSymbol
import kotlin.time.Duration.Companion.milliseconds

internal class LspWorkspaceSymbolInternalServiceImpl : LspWorkspaceSymbolInternalService() {
  override fun navigateToWorkspaceSymbol(lspClient: LspClient, workspaceSymbol: WorkspaceSymbol, requestFocus: Boolean) {
    val project = lspClient.project
    val options = NavigationOptions.defaultOptions().requestFocus(requestFocus)
    LspCoroutineScopeService.getInstance(project).cs.launch {
      NavigationService.getInstance(project).navigateRequests(options) {
        listOfNotNull(createNavigationRequest(lspClient as LspClientImpl, workspaceSymbol))
      }
    }
  }
}

private suspend fun createNavigationRequest(client: LspClientImpl, workspaceSymbol: WorkspaceSymbol): NavigationRequest? {
  val location = workspaceSymbol.location.left
  val uri = if (location != null) location.uri else workspaceSymbol.location.right?.uri
  if (uri == null) return null
  val file = client.descriptor.findFileByUri(uri)
  if (file == null) return null
  val range = if (location != null) location.range else resolveRange(client, workspaceSymbol)
  return readAction {
    NavigationRequest.sourceNavigationRequest(client.project, file, getStartOffset(file, range))
  }
}

private suspend fun resolveRange(client: LspClientImpl, workspaceSymbol: WorkspaceSymbol): Range? {
  if (!client.supportsWorkspaceSymbolResolve()) return null
  try {
    return withTimeoutOrNull(DEFAULT_REQUEST_TIMEOUT_MS.milliseconds) {
      client.requestExecutor.resolveWorkspaceSymbolRangeCaching(workspaceSymbol)
    }
  }
  catch (e: Exception) {
    rethrowControlFlowException(e)
    client.logWarn("Workspace symbol resolve failed for ${workspaceSymbol.name}", e)
    return null
  }
}

/** A negative offset makes a navigation request that opens the file and keeps its caret. */
private fun getStartOffset(file: VirtualFile, range: Range?): Int {
  if (range == null) return -1
  val document = FileDocumentManager.getInstance().getDocument(file)
  if (document == null) return 0
  return getOffsetInDocument(document, range.start) ?: 0
}
