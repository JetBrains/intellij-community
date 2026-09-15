// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.gradle.xdl.lsp

import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.lsp.api.LspClient
import com.intellij.platform.lsp.api.LspClientManager
import com.intellij.util.concurrency.annotations.RequiresBackgroundThread
import org.eclipse.lsp4j.ExecuteCommandParams

/**
 * The three commands `xdl-lsp` exposes beyond stock LSP.
 *
 * These are the features LSP4IJ cannot reach: it offers no way to invoke an arbitrary server command from a
 * Settings-configured server, which is why the toolkit documents IntelliJ as "lens-only" and tells users to
 * click a pinned code lens. The platform LSP client has [LspClient.sendRequestSync], so the plugin binds them
 * to real, keymappable actions instead.
 */
object XdlLspCommands {
  const val EXPLAIN_VALUE: String = "xdl.explainValue"
  const val SHOW_EFFECTIVE_DEFINITION: String = "xdl.showEffectiveDefinition"
  const val REFRESH_SCHEMAS: String = "xdl.refreshSchemas"

  private val LOG = Logger.getInstance(XdlLspCommands::class.java)

  /** Running XDL clients, if any. Empty when the toolkit is absent or no XDL file has been opened yet. */
  fun clients(project: Project): Collection<LspClient> =
    if (project.isDefault) emptyList()
    else LspClientManager.getInstance(project).getClients(XdlLspIntegrationProvider::class.java)

  /** The client serving [file], preferring one whose roots actually contain it. */
  fun clientFor(project: Project, file: VirtualFile): LspClient? {
    val candidates = clients(project)
    if (candidates.isEmpty()) return null
    return candidates.firstOrNull { client ->
      client.descriptor.roots.any { root -> com.intellij.openapi.vfs.VfsUtilCore.isAncestor(root, file, false) }
    } ?: candidates.firstOrNull()
  }

  /**
   * `xdl.explainValue` takes the document URI plus a **zero-based** line and character — the LSP convention,
   * not the 1-based positions the CLI's JSON diagnostics use.
   */
  @RequiresBackgroundThread
  fun explainValue(project: Project, file: VirtualFile, line: Int, character: Int): Boolean {
    val client = clientFor(project, file) ?: return false
    val uri = client.descriptor.getFileUri(file)
    return execute(client, EXPLAIN_VALUE, listOf(uri, line, character))
  }

  @RequiresBackgroundThread
  fun showEffectiveDefinition(project: Project, file: VirtualFile): Boolean {
    val client = clientFor(project, file) ?: return false
    val uri = client.descriptor.getFileUri(file)
    return execute(client, SHOW_EFFECTIVE_DEFINITION, listOf(uri))
  }

  /**
   * Forces a schema-registry reload. The server watches `.gradle/xdl/lsp` itself, but we call this after a
   * sync to close the window where a fresh manifest has landed and the watch has not fired yet.
   */
  fun refreshSchemas(project: Project) {
    for (client in clients(project)) {
      execute(client, REFRESH_SCHEMAS, emptyList())
    }
  }

  private fun execute(client: LspClient, command: String, arguments: List<Any>): Boolean {
    val params = ExecuteCommandParams(command, arguments)
    return try {
      client.sendRequestSync { server -> server.workspaceService.executeCommand(params) }
      true
    }
    catch (e: Exception) {
      LOG.warn("XDL command '$command' failed", e)
      false
    }
  }
}
