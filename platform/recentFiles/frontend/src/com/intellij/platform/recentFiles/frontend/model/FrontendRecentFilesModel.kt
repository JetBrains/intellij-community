// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.recentFiles.frontend.model

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.components.serviceAsync
import com.intellij.openapi.fileEditor.history.PlaceInfo
import com.intellij.openapi.fileEditor.history.RecentPlacesListener
import com.intellij.openapi.fileEditor.impl.EditorWindow
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectCloseListener
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.workspace.Workspace
import com.intellij.openapi.workspace.WorkspaceMembersListener
import com.intellij.openapi.workspace.workspace
import com.intellij.platform.project.projectId
import com.intellij.platform.recentFiles.frontend.SwitcherVirtualFile
import com.intellij.platform.recentFiles.frontend.createFilesUpdateRequest
import com.intellij.platform.recentFiles.frontend.createHideFilesRequest
import com.intellij.platform.recentFiles.shared.FileChangeKind
import com.intellij.platform.recentFiles.shared.FileSwitcherApi
import com.intellij.platform.recentFiles.shared.RecentFileKind
import com.intellij.platform.recentFiles.shared.RecentFilesBackendRequest
import com.intellij.platform.recentFiles.shared.isAllowedInRecentFilesModel
import com.intellij.platform.util.coroutines.childScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.TestOnly
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicInteger

@Suppress("NonDefaultConstructor", "MismatchedLightServiceLevelAndCtor")
@Service(Service.Level.WORKSPACE)
@ApiStatus.Internal
class FrontendRecentFilesModel(private val workspace: Workspace, private val scope: CoroutineScope) {
  private class Source(val project: Project, parent: CoroutineScope, newestOrder: AtomicInteger) {
    val scope = parent.childScope("Recent files of ${project.name}")
    val state = FrontendRecentFilesMutableState(project, newestOrder)

    fun synchronize() {
      scope.launch { synchronizeRecentFiles(project, state) }
    }
  }

  private val newestOrder = AtomicInteger()
  private val sources = LinkedHashMap<Project, Source>()
  private val detached = Collections.newSetFromMap(WeakHashMap<Project, Boolean>())
  private var synchronizing = false
  private var typing: Job? = null

  init {
    val changes = Channel<() -> Unit>(Channel.UNLIMITED)
    workspace.messageBus.connect(scope).subscribe(WorkspaceMembersListener.TOPIC, object : WorkspaceMembersListener {
      override fun memberAdded(project: Project) {
        changes.trySend { register(project) }
      }

      override fun memberRemoved(project: Project) {
        changes.trySend { unregister(project) }
      }
    })
    ApplicationManager.getApplication().messageBus.connect(scope).subscribe(ProjectCloseListener.TOPIC, object : ProjectCloseListener {
      override fun projectClosing(project: Project) {
        changes.trySend { unregister(project) }
      }
    })
    workspace.projects.forEach(::register)
    scope.launch {
      for (change in changes) change()
    }
  }

  @Synchronized
  internal fun startSynchronization() {
    if (synchronizing) return
    synchronizing = true
    sources.values.forEach { it.synchronize() }
  }

  @Synchronized
  private fun register(project: Project) {
    detached.remove(project)
    sourceForEditor(project)
  }

  @Synchronized
  private fun sourceForEditor(project: Project): Source? {
    if (project.isDisposed || project in detached) return null
    return sources.getOrPut(project) {
      Source(project, scope, newestOrder).also {
        showChangedFiles(it)
        if (synchronizing) it.synchronize()
      }
    }
  }

  /** Shows a hidden edited file of [source] again after the next change of the file. */
  private fun showChangedFiles(source: Source) {
    source.project.messageBus.connect(source.scope).subscribe(RecentPlacesListener.TOPIC, object : RecentPlacesListener {
      override fun recentPlaceAdded(place: PlaceInfo, isChanged: Boolean, groupId: Any?) {
        if (isChanged && source.state.isHidden(RecentFileKind.RECENTLY_EDITED, place.file)) {
          source.update(RecentFileKind.RECENTLY_EDITED, listOf(place.file), FileChangeKind.ADDED)
        }
      }
    })
  }

  private fun unregister(project: Project) {
    val source = synchronized(this) {
      val source = sources.remove(project) ?: return
      detached.add(project)
      source
    }
    source.scope.cancel()
  }

  @Synchronized
  private fun liveSources(): List<Source> = sources.values.filterNot { it.project.isDisposed }

  fun getRecentFiles(fileKind: RecentFileKind): List<SwitcherVirtualFile> {
    val states = liveSources().associate { it.project to it.state }
    return WorkspaceRecentFiles(workspace, states).rows(shownKind(fileKind))
  }

  /** The kind of the rows that the popup shows for [kind]. With a tab limit of 1, the quick popup shows the opened files. */
  private fun shownKind(kind: RecentFileKind): RecentFileKind = when (kind) {
    RecentFileKind.RECENTLY_OPENED_UNPINNED -> if (EditorWindow.tabLimit > 1) kind else RecentFileKind.RECENTLY_OPENED
    RecentFileKind.RECENTLY_OPENED, RecentFileKind.RECENTLY_EDITED -> kind
  }

  internal fun scheduleRehighlighting() {
    for (source in liveSources()) {
      source.scope.launch {
        FileSwitcherApi.getInstance().updateRecentFilesBackendState(RecentFilesBackendRequest.ScheduleRehighlighting(source.project.projectId()))
      }
    }
  }

  internal fun hideFiles(kind: RecentFileKind, rows: List<SwitcherVirtualFile>) {
    val shown = shownKind(kind)
    for ((project, files) in rows.groupBy({ it.project }, { it.virtualFile })) {
      applyFrontendChanges(shown, files, FileChangeKind.REMOVED, project)
    }
  }

  @Synchronized
  internal fun fileTyped(project: Project, file: VirtualFile, interval: Int) {
    val source = sourceForEditor(project) ?: return
    typing?.cancel()
    typing = source.scope.launch {
      delay(interval.toLong())
      source.update(RecentFileKind.RECENTLY_EDITED, listOf(file), FileChangeKind.ADDED)
    }
  }

  @TestOnly
  fun applyFrontendChanges(filesKind: RecentFileKind, files: List<VirtualFile>, changeKind: FileChangeKind) {
    applyFrontendChanges(filesKind, files, changeKind, workspace.projects.single())
  }

  internal fun applyFrontendChanges(
    filesKind: RecentFileKind,
    files: List<VirtualFile>,
    changeKind: FileChangeKind,
    project: Project,
  ) {
    if (files.isEmpty()) return
    sourceForEditor(project)?.update(filesKind, files, changeKind)
  }

  private fun Source.update(kind: RecentFileKind, files: List<VirtualFile>, change: FileChangeKind) {
    val (added, removed) = when (change) {
      FileChangeKind.REMOVED -> emptyList<VirtualFile>() to files
      FileChangeKind.ADDED, FileChangeKind.UPDATED, FileChangeKind.UPDATED_AND_PUT_ON_TOP ->
        files.partition { isAllowedInRecentFilesModel(project, kind, it) }
    }
    if (removed.isNotEmpty()) {
      state.remove(kind, removed)
      scope.launch { FileSwitcherApi.getInstance().updateRecentFilesBackendState(createHideFilesRequest(kind, removed, project)) }
    }
    if (added.isNotEmpty()) {
      state.add(kind, added, awaitsEcho = true)
      scope.launch { FileSwitcherApi.getInstance().updateRecentFilesBackendState(createFilesUpdateRequest(kind, added, true, project)) }
    }
  }

  fun removeFilesOfUnloadingPlugins() {
    liveSources().forEach { it.state.removeFilesOfUnloadingPlugins() }
  }

  @TestOnly
  suspend fun subscribeToBackendRecentFilesUpdates(targetFilesKind: RecentFileKind) {
    val project = workspace.projects.single()
    val state = sourceForEditor(project)?.state ?: return
    FileSwitcherApi.getInstance().getRecentFileEvents(targetFilesKind, project.projectId()).collect { state.applyEvent(targetFilesKind, it) }
  }

  companion object {
    fun getInstance(project: Project): FrontendRecentFilesModel = project.workspace.service()

    suspend fun getInstanceAsync(project: Project): FrontendRecentFilesModel = project.workspace.serviceAsync()
  }
}
