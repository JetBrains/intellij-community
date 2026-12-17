// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.editorTabGrouping.impl

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.newvfs.BulkFileListener
import com.intellij.openapi.vfs.newvfs.events.VFileDeleteEvent
import com.intellij.openapi.vfs.newvfs.events.VFileEvent
import com.intellij.openapi.vfs.newvfs.events.VFileMoveEvent
import com.intellij.openapi.vfs.newvfs.events.VFilePropertyChangeEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Owns membership resolution and publishes results on EDT. */
internal class TabGroupingController(
  private val scope: CoroutineScope,
  private val resolver: DirectoryGroupResolver,
  private val publish: () -> Unit,
) {
  private val groups = HashMap<TabFile, TabGroup?>()
  private var files: Set<TabFile> = emptySet()
  private var enabled = false
  @Volatile private var byProject = false
  private var generation = 0L
  private var job: Job? = null
  private var dragActive = false
  private var previewActive = false
  private var pendingPublication = false

  val minimumGroupSize: Int get() = if (byProject) 1 else 2
  val isDragging: Boolean get() = dragActive || previewActive
  internal val retainedFileCount: Int get() = groups.size

  init {
    ApplicationManager.getApplication().messageBus.connect(scope).subscribe(VirtualFileManager.VFS_CHANGES, object : BulkFileListener {
      override fun after(events: List<VFileEvent>) {
        if (byProject) return
        val paths = events.mapNotNull { event ->
          when (event) {
            is VFileMoveEvent, is VFileDeleteEvent -> event.path
            is VFilePropertyChangeEvent -> event.path.takeIf { event.propertyName == VirtualFile.PROP_NAME }
            else -> null
          }
        }
        if (paths.isNotEmpty()) scheduleInvalidation(paths)
      }
    })
  }

  fun scheduleInvalidation(paths: List<String>? = null, owner: Project? = null, projectNameChanged: Boolean = false) {
    scope.launch(Dispatchers.EDT + ModalityState.defaultModalityState().asContextElement()) {
      // Paths can change before the callback runs. Invalidate retained descendants using both saved and current paths.
      if (projectNameChanged == byProject) invalidate(paths, owner)
    }
  }

  private val resolvedPaths = HashMap<TabFile, String>()

  fun invalidate(paths: List<String>? = null, owner: Project? = null) {
    if (!enabled || (byProject && paths != null)) return
    val affected = files.filter { tab ->
      if (owner != null && tab.groupingProject !== owner) return@filter false
      if (paths == null) return@filter true
      val current = tab.file.path
      val previous = resolvedPaths[tab]
      paths.any { path ->
        current == path || current.startsWith("$path/") ||
        previous == path || previous?.startsWith("$path/") == true
      }
    }
    if (affected.isEmpty()) return
    for (file in affected) {
      groups.remove(file)
      resolvedPaths.remove(file)
    }
    refresh(files, enabled, byProject, force = true)
    publishWhenReady()
  }

  fun isResolved(file: TabFile): Boolean = enabled && groups.containsKey(file)

  @org.jetbrains.annotations.TestOnly
  suspend fun awaitResolution() {
    withContext(Dispatchers.EDT) { job }?.join()
  }

  fun group(file: TabFile): TabGroup? = if (enabled) groups[file] else null

  fun refresh(currentFiles: Set<TabFile>, configured: Boolean, groupByProject: Boolean = false, force: Boolean = false) {
    if (!force && files == currentFiles && enabled == configured && byProject == groupByProject) return
    if (byProject != groupByProject) groups.clear()
    byProject = groupByProject
    files = currentFiles.toSet()
    enabled = configured
    generation++
    job?.cancel()
    groups.keys.retainAll(if (enabled) files else emptySet())
    resolvedPaths.keys.retainAll(if (enabled && !byProject) files else emptySet())
    if (!enabled || files.isEmpty()) return
    val missing = files.filter { !groups.containsKey(it) }
    if (missing.isEmpty()) return
    if (!byProject) {
      for (tab in missing) resolvedPaths.putIfAbsent(tab, tab.file.path)
    }
    val expectedGeneration = generation
    val modality = ModalityState.defaultModalityState()
    job = scope.launch(Dispatchers.EDT + modality.asContextElement(), start = CoroutineStart.UNDISPATCHED) {
      val resolved = resolver.resolve(missing, groupByProject)
      withContext(Dispatchers.EDT + modality.asContextElement()) {
        if (!isActive || generation != expectedGeneration) return@withContext
        for (tab in missing) {
          groups[tab] = resolved[tab]
          if (!groupByProject) resolvedPaths[tab] = tab.file.path
        }
        publishWhenReady()
      }
    }
  }

  fun dragStateChanged(active: Boolean) {
    dragActive = active
    flushPublication()
  }

  fun previewStateChanged(active: Boolean) {
    previewActive = active
    flushPublication()
  }

  private fun publishWhenReady() {
    if (isDragging) pendingPublication = true else publish()
  }

  private fun flushPublication() {
    if (!isDragging && pendingPublication) {
      pendingPublication = false
      publish()
    }
  }
}
