// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.editorTabGrouping.impl

import com.intellij.ide.scratch.RootType
import com.intellij.ide.scratch.ScratchFileService
import com.intellij.openapi.application.readAction
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectNameListener
import com.intellij.openapi.roots.ModuleRootEvent
import com.intellij.openapi.roots.ModuleRootListener
import com.intellij.openapi.roots.ProjectRootManager
import com.intellij.openapi.util.io.toNioPathOrNull
import com.intellij.openapi.workspace.Workspace
import com.intellij.openapi.workspace.WorkspaceMembersListener
import com.intellij.openapi.workspace.workspace
import com.intellij.serviceContainer.AlreadyDisposedException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import java.nio.file.Path

/** Shares one [FrameRootLookup] between the editor windows of the frame of [project]. */
@Service(Service.Level.PROJECT)
internal class FrameRootLookupService(project: Project, coroutineScope: CoroutineScope) {
  /**
   * The folders of the frame, or `null` until they are known.
   * The lookup holds projects, so the state forgets it when no window groups its tabs by project.
   */
  val lookups: StateFlow<FrameRootLookup?> = frameRootLookups(project.workspace)
    .flowOn(Dispatchers.Default)
    .stateIn(coroutineScope, SharingStarted.WhileSubscribed(replayExpirationMillis = 0), null)

  companion object {
    fun getInstance(project: Project): FrameRootLookupService = project.service()
  }
}

/** The folders of the open projects of [workspace] now and after each change. */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun frameRootLookups(workspace: Workspace): Flow<FrameRootLookup> = workspace.memberChanges()
  .map { workspace.projects }
  .distinctUntilChanged()
  .flatMapLatest { members ->
    rootChanges(members).map { FrameRootLookup.of(readAction { frameRoots(members) }, scratchFolders()) }
  }
  .distinctUntilChanged()

/** Emits at once and after each change of [Workspace.projects]. */
private fun Workspace.memberChanges(): Flow<Unit> = callbackFlow {
  messageBus.connect(this).subscribe(WorkspaceMembersListener.TOPIC, object : WorkspaceMembersListener {
    override fun memberAdded(project: Project) {
      trySend(Unit)
    }

    override fun memberRemoved(project: Project) {
      trySend(Unit)
    }
  })
  trySend(Unit)
  awaitClose()
}.conflate()

/** Emits at once and after each change of the name or of the content roots of [projects]. */
private fun rootChanges(projects: List<Project>): Flow<Unit> = callbackFlow {
  for (project in projects) {
    if (project.isDisposed) continue
    try {
      val connection = project.messageBus.connect(this)
      connection.subscribe(ProjectNameListener.TOPIC, object : ProjectNameListener {
        override fun nameChanged(newName: String?) {
          trySend(Unit)
        }
      })
      connection.subscribe(ModuleRootListener.TOPIC, object : ModuleRootListener {
        override fun rootsChanged(event: ModuleRootEvent) {
          trySend(Unit)
        }
      })
    }
    catch (_: AlreadyDisposedException) {
      // The member closed after the check. This exception is a cancellation, so it would end the shared lookup of the frame.
    }
  }
  trySend(Unit)
  awaitClose()
}.conflate()

/** The base folder and the content roots of each project. A content root that is the base folder of another project belongs to that project. */
private fun frameRoots(projects: List<Project>): List<FrameRoot> {
  val open = projects.filterNot { it.isDisposed }
  val baseFolders = open.mapNotNull { project -> project.basePath?.toRootPath()?.let { FrameRoot(it, project) } }
  val basePaths = baseFolders.mapTo(HashSet()) { it.path }
  val contentRoots = open.flatMap { project ->
    ProjectRootManager.getInstance(project).contentRoots.mapNotNull { root -> root.path.toRootPath()?.let { FrameRoot(it, project) } }
  }
  return baseFolders + contentRoots.filter { it.path !in basePaths }
}

private fun String.toRootPath(): Path? = toNioPathOrNull()?.normalize()

/** The folders of all root types, also of the hidden type that holds the Untitled files. */
private fun scratchFolders(): Set<Path> {
  val service = ScratchFileService.getInstance()
  return RootType.getAllRootTypes().mapNotNullTo(HashSet()) { service.getRootPath(it).toRootPath() }
}
