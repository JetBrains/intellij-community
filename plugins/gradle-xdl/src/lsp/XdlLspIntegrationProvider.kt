// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.gradle.xdl.lsp

import com.intellij.gradle.xdl.XdlFileTypes
import com.intellij.gradle.xdl.XdlIcons
import com.intellij.gradle.xdl.settings.XdlConfigurable
import com.intellij.gradle.xdl.sync.XdlBuildLayout
import com.intellij.gradle.xdl.sync.XdlSyncReason
import com.intellij.gradle.xdl.sync.XdlSyncService
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.guessProjectDir
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.lsp.api.LspClient
import com.intellij.platform.lsp.api.LspIntegrationProvider
import com.intellij.platform.lsp.api.lsWidget.LspClientWidgetItem
import java.nio.file.Path

/**
 * Starts an `xdl-lsp` client when an XDL file is opened.
 *
 * A standalone `.xdsl`/`.xdl` pair outside any Gradle build is supported too: the server's zero-config mode
 * scans the workspace for `*.xdsl`, so we fall back to the project directory as the root. Only a
 * `.gradle.xdl` script genuinely needs a synced manifest.
 */
internal class XdlLspIntegrationProvider : LspIntegrationProvider {

  override fun fileOpened(project: Project, file: VirtualFile, clientStarter: LspIntegrationProvider.LspClientStarter) {
    if (!XdlFileTypes.isXdlFile(file)) return

    val serverExecutable = XdlLspClientDescriptor.resolveServerExecutable(project) ?: return
    val rootPath = resolveRoot(project, file) ?: return
    val root = LocalFileSystem.getInstance().findFileByNioFile(rootPath) ?: return

    // A Gradle script resolves against nothing until the build has been synced at least once. Kick that off
    // now rather than letting the user stare at `'settings' is not a valid template`.
    if (XdlFileTypes.isGradleScript(file) && XdlBuildLayout.isXdlBuild(rootPath)) {
      val syncService = XdlSyncService.getInstance(project)
      if (!XdlBuildLayout.hasManifest(rootPath)) {
        syncService.scheduleSync(rootPath, XdlSyncReason.MISSING_MANIFEST)
      }
    }

    clientStarter.ensureClientStarted(XdlLspClientDescriptor(project, root, serverExecutable))
  }

  override fun createWidgetItem(lspClient: LspClient, currentFile: VirtualFile?): LspClientWidgetItem =
    LspClientWidgetItem(lspClient, currentFile, XdlIcons.Widget, XdlConfigurable::class.java)

  private fun resolveRoot(project: Project, file: VirtualFile): Path? =
    XdlBuildLayout.findBuildRoot(file)
    ?: runCatching { project.guessProjectDir()?.toNioPath() }.getOrNull()
}
