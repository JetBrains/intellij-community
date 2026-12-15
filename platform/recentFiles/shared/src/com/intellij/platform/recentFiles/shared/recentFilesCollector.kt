// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.recentFiles.shared

import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.history.EditorHistoryManager
import com.intellij.openapi.fileEditor.history.IdeDocumentHistory
import com.intellij.openapi.fileEditor.history.WorkspaceEditorHistory
import com.intellij.openapi.fileEditor.impl.EditorTabPresentationUtil
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vcs.FileStatusManager
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.newvfs.VfsPresentationUtil
import com.intellij.openapi.workspace.workspaceOrNull
import com.intellij.problems.WolfTheProblemSolver
import com.intellij.util.IconUtil
import com.intellij.util.concurrency.annotations.RequiresReadLock
import org.jetbrains.annotations.ApiStatus

internal class RecentFile(val file: VirtualFile, val workspaceOrder: Int? = null)

internal fun getFilesToShow(
  project: Project,
  recentFileKind: RecentFileKind,
  filesFromFrontendEditorSelectionHistory: List<VirtualFile>,
): List<RecentFile> {
  return when (recentFileKind) {
    RecentFileKind.RECENTLY_OPENED_UNPINNED -> filesFromFrontendEditorSelectionHistory.distinct().map { RecentFile(it) }
    RecentFileKind.RECENTLY_EDITED -> {
      val history = IdeDocumentHistory.getInstance(project)
      val places = history.changePlaces.associateBy { it.file }
      val workspace = project.workspaceOrNull
      val editors = workspace?.service<WorkspaceEditorHistory>()?.entries().orEmpty().associateBy { it.file }
      val projects = workspace?.projects ?: listOf(project)
      history.changedFiles.mapIndexedNotNull { index, file ->
        val owner = places[file]?.project ?: editors[file]?.project ?: projects.singleOrNull()
                    ?: projects.singleOrNull { !it.isDisposed && ProjectFileIndex.getInstance(it).isInContent(file) }
        if (owner === project) RecentFile(file, index) else null
      }.asReversed()
    }
    RecentFileKind.RECENTLY_OPENED -> {
      val recent = EditorHistoryManager.getInstance(project).fileList
      val open = FileEditorManager.getInstance(project).openFiles.toList()
      val positions = project.workspaceOrNull?.service<WorkspaceEditorHistory>()?.entries().orEmpty()
        .withIndex().filter { it.value.project === project }.associate { it.value.file to it.index }
      recent.withMissingOpenFiles(open).asReversed().map { RecentFile(it, positions[it]) }
    }
  }
}

/** Inserts missing tabs just before the oldest open file in the history. Both lists start with the oldest file. */
@ApiStatus.Internal
fun <T> List<T>.withMissingOpenFiles(open: List<T>): List<T> {
  val known = toHashSet()
  val missing = open.filter { known.add(it) }
  if (missing.isEmpty()) return this
  val tabs = open.toHashSet()
  val index = indexOfFirst { it in tabs }.coerceAtLeast(0)
  return ArrayList(this).apply { addAll(index, missing) }
}

@RequiresReadLock(generateAssertion = false /* IJPL-115548 */)
internal fun createRecentFileViewModel(virtualFile: VirtualFile, project: Project, workspaceOrder: Int? = null): LocalRecentFilePresentation {
  ProgressManager.checkCanceled()
  // The path text needs the file name index, so only a process with a backend supplies it. A light session shows none.
  val pathText = RecentFilePresentationContributor.EP_NAME.extensionList
                   .firstNotNullOfOrNull { it.getPathText(project, virtualFile) } ?: ""

  ProgressManager.checkCanceled()
  return LocalRecentFilePresentation(
    mainText = EditorTabPresentationUtil.getCustomEditorTabTitle(project, virtualFile) ?: virtualFile.presentableName,
    statusText = FileUtil.getLocationRelativeToUserHome(virtualFile.parent?.presentableUrl ?: virtualFile.presentableUrl),
    pathText = pathText,
    hasProblems = WolfTheProblemSolver.getInstance(project).isProblemFile(virtualFile),
    virtualFile = virtualFile,
    workspaceOrder = workspaceOrder,
    icon = IconUtil.getIcon(virtualFile, 0, project),
    backgroundColor = VfsPresentationUtil.getFileBackgroundColor(project, virtualFile),
    foregroundTextColor = FileStatusManager.getInstance(project).getStatus(virtualFile).color
  )
}
