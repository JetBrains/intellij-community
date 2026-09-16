// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.gradle.xdl.sync

import com.intellij.gradle.xdl.XdlBundle
import com.intellij.gradle.xdl.XdlFileTypes
import com.intellij.gradle.xdl.settings.XdlConfigurable
import com.intellij.gradle.xdl.settings.XdlSettings
import com.intellij.gradle.xdl.toolkit.XdlToolkit
import com.intellij.gradle.xdl.toolkit.XdlToolkitProblem
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.options.ShowSettingsUtil
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.EditorNotificationPanel
import com.intellij.ui.EditorNotificationProvider
import java.util.function.Function

/**
 * Explains, in the editor, the two things that silently break XDL support: a missing toolkit and a
 * missing or stale schema manifest.
 *
 * Both otherwise present as the same confusing symptom — `'settings' is not a valid template` on a script that
 * is perfectly correct — so naming the real cause here saves the user a long detour.
 */
internal class XdlEditorNotificationProvider : EditorNotificationProvider {

  override fun collectNotificationData(
    project: Project,
    file: VirtualFile,
  ): Function<in FileEditor, out EditorNotificationPanel?>? {
    if (!XdlFileTypes.isXdlFile(file)) return null

    val settings = XdlSettings.getInstance(project)
    val paths = XdlToolkit.resolvePaths(settings.toolkitHome)
    if (!paths.isLanguageServerAvailable) {
      return Function { editor -> toolkitMissingPanel(project, editor, paths.problem) }
    }

    // Only Gradle scripts need a manifest; a standalone .xdsl/.xdl pair resolves in zero-config mode.
    if (!XdlFileTypes.isGradleScript(file)) return null

    val buildRoot = XdlBuildLayout.findBuildRoot(file) ?: return null
    val syncService = XdlSyncService.getInstance(project)
    if (!syncService.isStale(buildRoot)) return null
    // An automatic sync for this staleness is scheduled or running; a banner would only flicker. If that sync
    // fails, it requests a notification update, and the banner appears then as the manual fallback.
    if (syncService.isAutoSyncScheduled(buildRoot)) return null

    val hasManifest = XdlBuildLayout.hasManifest(buildRoot)
    if (!paths.isGradleSyncAvailable) {
      return Function { editor -> toolkitMissingPanel(project, editor, XdlToolkitProblem.GRADLE_SYNC_MISSING) }
    }
    return Function { editor -> stalePanel(project, editor, buildRoot, hasManifest) }
  }

  private fun toolkitMissingPanel(
    project: Project,
    editor: FileEditor,
    problem: XdlToolkitProblem?,
  ): EditorNotificationPanel {
    val panel = EditorNotificationPanel(editor, EditorNotificationPanel.Status.Warning)
    panel.text = when (problem) {
      XdlToolkitProblem.BAD_TOOLKIT_HOME -> XdlBundle.message("xdl.notification.toolkit.bad.home")
      XdlToolkitProblem.GRADLE_SYNC_MISSING -> XdlBundle.message("xdl.notification.toolkit.sync.missing")
      XdlToolkitProblem.LSP_MISSING -> XdlBundle.message("xdl.notification.toolkit.lsp.missing")
      else -> XdlBundle.message("xdl.notification.toolkit.not.found")
    }
    panel.createActionLabel(XdlBundle.message("xdl.notification.action.configure")) {
      ShowSettingsUtil.getInstance().showSettingsDialog(project, XdlConfigurable::class.java)
    }
    return panel
  }

  private fun stalePanel(
    project: Project,
    editor: FileEditor,
    buildRoot: java.nio.file.Path,
    hasManifest: Boolean,
  ): EditorNotificationPanel {
    val panel = EditorNotificationPanel(editor, EditorNotificationPanel.Status.Info)
    panel.text =
      if (hasManifest) XdlBundle.message("xdl.notification.manifest.stale")
      else XdlBundle.message("xdl.notification.manifest.missing")
    panel.createActionLabel(XdlBundle.message("xdl.notification.action.sync")) {
      XdlSyncService.getInstance(project).scheduleSync(
        buildRoot,
        if (hasManifest) XdlSyncReason.STALE_MANIFEST else XdlSyncReason.MISSING_MANIFEST,
      )
    }
    return panel
  }
}
