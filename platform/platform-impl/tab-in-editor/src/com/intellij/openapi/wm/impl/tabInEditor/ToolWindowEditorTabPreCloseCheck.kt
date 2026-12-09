// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.wm.impl.tabInEditor

import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFilePreCloseCheck
import org.jdom.Element
import java.util.IdentityHashMap

internal class ToolWindowEditorTabPreCloseCheck : VirtualFilePreCloseCheck {
  override fun canCloseFile(file: VirtualFile): Boolean = canCloseFiles(listOf(file))

  override fun canCloseFiles(files: Collection<VirtualFile>): Boolean = filterFilesToClose(files).size == files.size

  override fun filterFilesToClose(files: Collection<VirtualFile>): Collection<VirtualFile> {
    // A file repeats once for each of its tabs that the request closes, and a support gets its content once.
    val toolWindowTabFiles = files.filterIsInstanceTo(LinkedHashSet<ToolWindowEditorTabFile>())
    if (toolWindowTabFiles.isEmpty()) {
      return files
    }

    val closableToolWindowTabFiles = collectClosableFiles(toolWindowTabFiles)

    return files.filter { file ->
      file !is ToolWindowEditorTabFile || file in closableToolWindowTabFiles
    }
  }

  private fun collectClosableFiles(
    files: Collection<ToolWindowEditorTabFile>,
  ): Set<ToolWindowEditorTabFile> {
    val closableFiles = mutableSetOf<ToolWindowEditorTabFile>()
    val sessionsByGroup = LinkedHashMap<SessionGroup, MutableList<ToolWindowEditorTabSession>>()
    val filesWithoutSession = mutableListOf<ToolWindowEditorTabFile>()

    for (file in files) {
      val session = findSession(file)
      if (session == null) {
        filesWithoutSession += file
        continue
      }
      val support = ToolWindowEditorTabSupportUtil.getSupport(file.toolWindowId)
      if (support == null) {
        closableFiles += file
        continue
      }

      val group = SessionGroup(project = session.project, support = support)

      sessionsByGroup.getOrPut(group) { mutableListOf() } += session
    }

    for ((group, sessions) in sessionsByGroup) {
      val closableContents = group.support
        .filterTabsToClose(group.project, sessions.map { it.content })
        .toSet()

      sessions
        .filter { it.content in closableContents }
        .mapTo(closableFiles) { it.file }
    }

    closableFiles += filterPendingFilesToClose(filesWithoutSession)
    return closableFiles
  }

  /** A file with a pending state closes only when the persistence provider of its tool window allows it. */
  private fun filterPendingFilesToClose(files: List<ToolWindowEditorTabFile>): List<ToolWindowEditorTabFile> {
    val closableFiles = mutableListOf<ToolWindowEditorTabFile>()
    // An identity map: the provider returns the same elements.
    val filesByGroup = LinkedHashMap<PendingGroup, IdentityHashMap<Element, ToolWindowEditorTabFile>>()

    for (file in files) {
      val pending = findPendingState(file)
      val provider = ToolWindowEditorTabPersistenceProviderUtil.getProvider(file.toolWindowId)
      if (pending == null || provider == null) {
        closableFiles += file
        continue
      }
      val (project, state) = pending
      filesByGroup.getOrPut(PendingGroup(project, provider)) { IdentityHashMap() }[state.contentState] = file
    }

    for ((group, fileByState) in filesByGroup) {
      group.provider.filterPendingStatesToClose(group.project, fileByState.keys.toList()).mapNotNullTo(closableFiles) { fileByState[it] }
    }
    return closableFiles
  }

  private fun findSession(file: ToolWindowEditorTabFile): ToolWindowEditorTabSession? {
    return ProjectManager.getInstance().openProjects
      .asSequence()
      .filterNot { it.isDisposed }
      .firstNotNullOfOrNull { project ->
        ToolWindowEditorTabManager.getInstance(project).getSession(file)
      }
  }

  private fun findPendingState(file: ToolWindowEditorTabFile): Pair<Project, ToolWindowEditorTabState>? {
    return ProjectManager.getInstance().openProjects
      .asSequence()
      .filterNot { it.isDisposed }
      .firstNotNullOfOrNull { project ->
        ToolWindowEditorTabManager.getInstance(project).getPendingState(file)?.let { project to it }
      }
  }

  private data class PendingGroup(
    val project: Project,
    val provider: ToolWindowEditorTabPersistenceProvider,
  )

  private data class SessionGroup(
    val project: Project,
    val support: ToolWindowEditorTabSupport,
  )
}
