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
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Owns membership resolution and publishes results on EDT. */
internal class TabGroupingController(
  private val scope: CoroutineScope,
  private val resolver: DirectoryGroupResolver,
  private val publish: () -> Unit,
) {
  /** One run of the resolver. A tab waits for one batch at most, so a new request of a tab stops no other tab. */
  private class Batch(val keys: MutableSet<Any>) {
    var job: Job? = null
  }

  private val memberships = HashMap<Any, TabMembership>()
  private val requests = HashMap<Any, Batch>()
  private var tabs: Map<Any, TabFile> = emptyMap()
  private var enabled = false
  @Volatile private var byProject = false
  private var lookup: FrameRootLookup? = null
  private val observedPaths = ObservedPathIndex()
  private var dragActive = false
  private var previewActive = false
  private var pendingPublication = false

  val minimumGroupSize: Int get() = if (byProject) 1 else 2
  val isDragging: Boolean get() = dragActive || previewActive
  internal val retainedFileCount: Int get() = memberships.size
  internal val observedPathCount: Int get() = observedPaths.size

  init {
    ApplicationManager.getApplication().messageBus.connect(scope).subscribe(VirtualFileManager.VFS_CHANGES, object : BulkFileListener {
      override fun after(events: List<VFileEvent>) {
        if (byProject) {
          val paths = events.flatMap(::changedPaths).filter(observedPaths::isObserved)
          if (paths.isNotEmpty()) scope.launch(edt()) { observedPathsChanged(paths) }
          return
        }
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

  private fun changedPaths(event: VFileEvent): List<String> = when (event) {
    is VFileMoveEvent -> listOf(event.oldPath, event.newPath)
    is VFileDeleteEvent -> listOf(event.path)
    is VFilePropertyChangeEvent -> if (event.propertyName == VirtualFile.PROP_NAME) listOf(event.oldPath, event.newPath) else emptyList()
    else -> emptyList()
  }

  private fun edt() = Dispatchers.EDT + ModalityState.defaultModalityState().asContextElement()

  /** Invalidates the folder groups. Project groups follow [frameChanged] and the observed paths. */
  fun scheduleInvalidation(paths: List<String>? = null, owner: Project? = null) {
    scope.launch(edt()) {
      // Paths can change before the callback runs. Invalidate retained descendants using both saved and current paths.
      if (!byProject) invalidate(paths, owner)
    }
  }

  private val resolvedPaths = HashMap<Any, String>()

  fun invalidate(paths: List<String>? = null, owner: Project? = null) {
    if (!enabled) return
    if (byProject) {
      if (request(tabs.values)) publishWhenReady()
      return
    }
    val affected = tabs.values.filter { tab ->
      if (owner != null && tab.project !== owner) return@filter false
      if (paths == null) return@filter true
      val current = tab.file.path
      val previous = resolvedPaths[tab.key]
      paths.any { path ->
        current == path || current.startsWith("$path/") ||
        previous == path || previous?.startsWith("$path/") == true
      }
    }
    if (affected.isEmpty()) return
    for (tab in affected) {
      memberships.remove(tab.key)
      resolvedPaths.remove(tab.key)
    }
    request(affected)
    publishWhenReady()
  }

  /** Takes the folders of the frame, or `null` while they are unknown. */
  fun frameChanged(lookup: FrameRootLookup?) {
    if (this.lookup == lookup) return
    val isFirst = this.lookup == null
    this.lookup = lookup
    if (!enabled || !byProject) return
    // The first lookup also answers for the tabs that stay pending, see [isResolved].
    if (request(tabs.values) || isFirst) publishWhenReady()
  }

  private fun observedPathsChanged(paths: List<String>) {
    if (enabled && byProject && request(observedPaths.keysOf(paths).mapNotNull(tabs::get))) publishWhenReady()
  }

  /**
   * Returns `false` until the first answer for [tab] in this frame. A source can load for a long time, so its tab has an
   * answer too: no group for now.
   */
  fun isResolved(tab: TabFile): Boolean = enabled && when (memberships[tab.key]) {
    null -> false
    TabMembership.Pending -> lookup != null && tab.key !in requests
    TabMembership.Ungrouped, is TabGroup -> true
  }

  @org.jetbrains.annotations.TestOnly
  suspend fun awaitResolution() {
    withContext(Dispatchers.EDT) { requests.values.mapNotNullTo(HashSet()) { it.job } }.joinAll()
  }

  fun group(tab: TabFile): TabGroup? = if (enabled) memberships[tab.key] as? TabGroup else null

  /** Takes the open tabs and requests the group of each new or changed tab. The caller rebuilds the snapshot after it. */
  fun refresh(currentTabs: Collection<TabFile>, configured: Boolean, groupByProject: Boolean = false) {
    if (byProject != groupByProject || !configured) forgetAll()
    byProject = groupByProject
    enabled = configured
    if (!groupByProject || !configured) lookup = null
    val previous = tabs
    tabs = currentTabs.associateBy { it.key }
    for (key in previous.keys) {
      if (key !in tabs) forget(key)
    }
    if (!enabled) return
    request(tabs.values.filter { tab -> previous[tab.key] != tab || tab.key !in memberships && tab.key !in requests })
  }

  /** As [refresh], for a change of the sources of open tabs. It publishes a changed group itself. */
  fun sourcesChanged(currentTabs: Collection<TabFile>) {
    if (!enabled || !byProject) return
    val previous = tabs
    tabs = currentTabs.associateBy { it.key }
    if (request(tabs.values.filter { previous[it.key] != it })) publishWhenReady()
  }

  private fun forgetAll() {
    for (key in requests.keys.toList()) cancelRequest(key)
    memberships.clear()
    resolvedPaths.clear()
    observedPaths.clear()
  }

  private fun forget(key: Any) {
    cancelRequest(key)
    memberships.remove(key)
    resolvedPaths.remove(key)
    observedPaths.remove(key)
  }

  private fun cancelRequest(key: Any) {
    val batch = requests.remove(key) ?: return
    batch.keys.remove(key)
    if (batch.keys.isEmpty()) batch.job?.cancel()
  }

  /**
   * Starts one resolver run for [requested]. A project group stays until the run gives another answer.
   * Returns `true` when a membership changed already, because the tab needs no run.
   */
  private fun request(requested: Collection<TabFile>): Boolean {
    if (requested.isEmpty()) return false
    for (tab in requested) cancelRequest(tab.key)
    if (!byProject) {
      for (tab in requested) resolvedPaths.putIfAbsent(tab.key, tab.file.path)
      start(requested.toList(), frame = null)
      return false
    }
    var changed = false
    val sources = LinkedHashMap<TabFile, TabSourcePaths>()
    for (tab in requested) {
      val paths = tab.sourcePaths()
      observedPaths.observe(tab.key, paths.filePaths)
      val known = when (paths) {
        is TabSourcePaths.Loading -> TabMembership.Pending
        is TabSourcePaths.Unowned -> TabMembership.Ungrouped
        is TabSourcePaths.Ready -> if (lookup == null) TabMembership.Pending else null
      }
      if (known == null) sources[tab] = paths
      else if (memberships.put(tab.key, known) != known) changed = true
    }
    val lookup = lookup
    if (lookup != null && sources.isNotEmpty()) start(sources.keys.toList(), TabFrameSnapshot(lookup, sources))
    return changed
  }

  private fun start(files: List<TabFile>, frame: TabFrameSnapshot?) {
    val batch = Batch(files.mapTo(HashSet()) { it.key })
    for (key in batch.keys) requests[key] = batch
    val context = edt()
    val job = scope.launch(context, start = CoroutineStart.UNDISPATCHED) {
      val resolved = resolver.resolve(files, frame)
      withContext(context) {
        var changed = false
        for (tab in files) {
          if (requests[tab.key] !== batch) continue
          requests.remove(tab.key)
          val membership = resolved.getValue(tab)
          if (memberships.put(tab.key, membership) != membership) changed = true
          if (frame == null) resolvedPaths[tab.key] = tab.file.path
        }
        if (changed) publishWhenReady()
      }
    }
    batch.job = job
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
