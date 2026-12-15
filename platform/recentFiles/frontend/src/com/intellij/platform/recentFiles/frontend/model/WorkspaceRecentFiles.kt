// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.recentFiles.frontend.model

import com.intellij.ide.ui.UISettings
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.history.WorkspaceDocumentHistory
import com.intellij.openapi.fileEditor.history.WorkspaceEditorHistory
import com.intellij.openapi.fileEditor.history.WorkspaceEditorHistory.Entry
import com.intellij.openapi.fileEditor.workspace.WorkspaceFileEditorManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.workspace.Workspace
import com.intellij.platform.recentFiles.frontend.SwitcherVirtualFile
import com.intellij.platform.recentFiles.shared.RecentFileKind
import com.intellij.platform.recentFiles.shared.RecentFileKind.RECENTLY_EDITED
import com.intellij.platform.recentFiles.shared.RecentFileKind.RECENTLY_OPENED
import com.intellij.platform.recentFiles.shared.RecentFileKind.RECENTLY_OPENED_UNPINNED
import com.intellij.platform.recentFiles.shared.SWITCHER_ELEMENTS_LIMIT
import com.intellij.platform.recentFiles.shared.isAllowedInRecentFilesModel
import com.intellij.platform.recentFiles.shared.isFileOfUnloadingPlugin
import com.intellij.platform.recentFiles.shared.withMissingOpenFiles

/**
 * Builds one popup list for the workspace. The newest event goes first, whatever its project.
 * The workspace histories place only the files that no event placed.
 */
internal class WorkspaceRecentFiles(
  private val workspace: Workspace,
  private val sources: Map<Project, FrontendRecentFilesMutableState>,
) {
  private val history by lazy { workspace.service<WorkspaceEditorHistory>().entries().filter { it.project in sources } }
  private val limit = UISettings.getInstance().recentFilesLimit + 1

  fun rows(kind: RecentFileKind): List<SwitcherVirtualFile> = when (kind) {
    RECENTLY_OPENED -> opened()
    RECENTLY_EDITED -> edited()
    RECENTLY_OPENED_UNPINNED -> quick()
  }

  private fun opened(): List<SwitcherVirtualFile> {
    val files = Files(RECENTLY_OPENED)
    val open = sources.keys.flatMap { project ->
      FileEditorManager.getInstance(project).openFiles.map { Entry(project, it) }
    }
    return files.ordered(history.withMissingOpenFiles(open).asReversed())
  }

  private fun edited(): List<SwitcherVirtualFile> {
    val files = Files(RECENTLY_EDITED)
    val documents = workspace.service<WorkspaceDocumentHistory>()
    val places = documents.getChangePlaces().associateBy { it.file }
    val editors = history.associateBy { it.file }
    val local = documents.getChangedFiles().asReversed().mapNotNull { file ->
      val project = places[file]?.project ?: editors[file]?.project ?: files.uniqueOwner(file)
      project?.let { Entry(it, file) }
    }
    return files.ordered(local)
  }

  private fun quick(): List<SwitcherVirtualFile> {
    val files = Files(RECENTLY_OPENED_UNPINNED)
    val showTabs = UISettings.getInstance().editorTabPlacement != UISettings.TABS_NONE
    val selections = WorkspaceFileEditorManager.getInstance(workspace).getTabSelectionHistory()
    val rows = if (selections.isEmpty()) {
      files.byOrder().distinctBy { it.virtualFile }
    }
    else {
      val tabs = selections.asSequence().mapNotNull { (window, composite) ->
        val row = files.row(Entry(composite.project, composite.file)) ?: return@mapNotNull null
        if (showTabs) row.copy(editorWindow = window) else row
      }
      if (showTabs) tabs else tabs.distinctBy { it.virtualFile }
    }
    val quick = rows.take(SWITCHER_ELEMENTS_LIMIT).toList()
    if (quick.size > 1) return quick
    return (quick + opened()).distinctBy { it.virtualFile }.take(SWITCHER_ELEMENTS_LIMIT)
  }

  private inner class Files(private val kind: RecentFileKind) {
    private val snapshots = sources.mapValues { it.value.snapshot(kind) }
    private val entries by lazy { snapshots.values.flatMap { it.entries.values } }

    fun uniqueOwner(file: VirtualFile): Project? {
      return sources.keys.singleOrNull() ?: snapshots.keys.singleOrNull { file in snapshots.getValue(it).entries }
    }

    fun row(entry: Entry): SwitcherVirtualFile? {
      val (project, file) = entry
      val snapshot = snapshots[project] ?: return null
      if (!eligible(project, file)) return null
      return snapshot.row(project, file)
    }

    private fun eligible(project: Project, file: VirtualFile): Boolean =
      !project.isDisposed && !isFileOfUnloadingPlugin(file) && isAllowedInRecentFilesModel(project, kind, file)

    /** The rows of the model, the newest event first. Rows that no event placed come last. */
    fun byOrder(): Sequence<SwitcherVirtualFile> =
      entries.asSequence()
        .sortedByDescending { it.order }
        .map { it.row }
        .filter { eligible(it.project, it.virtualFile) }

    /**
     * The rows that an event placed, the newest first, then the rows of [local] in its order, then the other rows of the model.
     * A file shows once, in its first row.
     */
    fun ordered(local: List<Entry>): List<SwitcherVirtualFile> {
      val (placed, unplaced) = entries.partition { it.order != null }
      val candidates = placed.sortedByDescending { it.order }.map { Entry(it.row.project, it.row.virtualFile) } +
                       local +
                       unplaced.map { Entry(it.row.project, it.row.virtualFile) }
      val seen = HashSet<VirtualFile>()
      val result = ArrayList<SwitcherVirtualFile>()
      for (entry in candidates) {
        if (entry.file in seen) continue
        val row = row(entry) ?: continue
        result.add(row)
        seen.add(entry.file)
        if (result.size == limit) break
      }
      return result
    }
  }
}
