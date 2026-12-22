// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.recentFiles.frontend.model

import com.intellij.icons.AllIcons
import com.intellij.ide.ui.UISettings
import com.intellij.ide.vfs.virtualFile
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.registry.Registry
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.recentFiles.frontend.SwitcherVirtualFile
import com.intellij.platform.recentFiles.shared.RecentFileKind
import com.intellij.platform.recentFiles.shared.RecentFilesEvent
import com.intellij.platform.recentFiles.shared.SwitcherRpcDto
import com.intellij.platform.recentFiles.shared.isFileOfUnloadingPlugin
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * The presentations of one project and the order of their last events. Each subscription writes only to the state that started it.
 * [newestOrder] is the newest order of the workspace. The states of one workspace share it.
 */
internal class FrontendRecentFilesMutableState(private val project: Project, private val newestOrder: AtomicInteger = AtomicInteger()) {
  private val minCapacity = Registry.intValue("editor.navigation.history.stack.size").coerceIn(100, 1000)
  private val lists = RecentFileKind.entries.associateWith { FileList(minCapacity) }

  /** For each kind, the files whose local add still waits for the `ItemsAdded` echo of the model, with the count of the adds. */
  private val echoes = RecentFileKind.entries.associateWith { HashMap<VirtualFile, Int>() }

  /**
   * One file of a list. [order] is the position of the last event of the file in the workspace, `null` when no event placed it.
   * [isLocal] is `true` when the frontend added the file itself. A reset of the model keeps such an entry.
   */
  internal class Entry(val row: SwitcherVirtualFile, val order: Int? = null, val isLocal: Boolean = false)

  private enum class Removal { LOCAL, BACKEND }

  private class FileList(private val minCapacity: Int) {
    val entries = LinkedHashMap<VirtualFile, Entry>()
    val removed = WeakHashMap<VirtualFile, Removal>()
    var reset = false

    fun put(file: VirtualFile, entry: Entry) {
      removed.remove(file)
      entries[file] = entry
      // The full popup lists `recentFilesLimit + 1` files, and a file with no entry gets a row with no presentation.
      // The user can change the limit while the project is open.
      val capacity = maxOf(minCapacity, UISettings.getInstance().recentFilesLimit + 1)
      while (entries.size > capacity) entries.pollFirstEntry()
    }

    fun remove(file: VirtualFile, origin: Removal) {
      entries.remove(file)
      if (removed[file] != Removal.LOCAL) removed[file] = origin
    }
  }

  class Snapshot(
    val entries: Map<VirtualFile, Entry>,
    private val removed: Set<VirtualFile>,
    private val reset: Boolean,
  ) {
    fun row(project: Project, file: VirtualFile): SwitcherVirtualFile? {
      entries[file]?.let { return it.row }
      if (reset || file in removed) return null
      return localRow(project, file)
    }
  }

  @Synchronized
  fun snapshot(kind: RecentFileKind): Snapshot {
    val list = lists.getValue(kind)
    return Snapshot(list.entries.toMap(), list.removed.keys.toSet(), list.reset)
  }

  /**
   * Puts [files] on top of the list of [kind], the first file newest.
   * With [awaitsEcho], the model answers the add with an `ItemsAdded` of the same files. That echo keeps the order of the add.
   */
  @Synchronized
  fun add(kind: RecentFileKind, files: List<VirtualFile>, awaitsEcho: Boolean = false) {
    val list = lists.getValue(kind)
    for (file in files.asReversed()) {
      if (isFileOfUnloadingPlugin(file)) continue
      val previous = list.entries.remove(file)
      list.put(file, Entry(previous?.row ?: localRow(project, file), newestOrder.incrementAndGet(), isLocal = true))
      if (awaitsEcho) echoes.getValue(kind).merge(file, 1, Int::plus)
    }
  }

  /** `true` when the user hid [file] from the list of [kind], and no local add showed it again. */
  @Synchronized
  fun isHidden(kind: RecentFileKind, file: VirtualFile): Boolean = lists.getValue(kind).removed[file] == Removal.LOCAL

  @Synchronized
  fun remove(kind: RecentFileKind, files: List<VirtualFile>) {
    val list = lists.getValue(kind)
    files.forEach { list.remove(it, Removal.LOCAL) }
  }

  fun applyEvent(kind: RecentFileKind, event: RecentFilesEvent) {
    when (event) {
      is RecentFilesEvent.ItemsAdded -> update(kind, event.batch, add = true, putOnTop = false)
      is RecentFilesEvent.ItemsUpdated -> update(kind, event.batch, add = false, putOnTop = event.putOnTop)
      is RecentFilesEvent.ItemsRemoved -> {
        val files = event.batch.mapNotNull { it.virtualFile() }
        synchronized(this) {
          val list = lists.getValue(kind)
          files.forEach { list.remove(it, Removal.BACKEND) }
        }
      }
      is RecentFilesEvent.AllItemsRemoved -> synchronized(this) {
        lists.getValue(kind).apply {
          entries.filterValues { !it.isLocal }.keys.forEach { remove(it, Removal.BACKEND) }
          reset = true
        }
      }
    }
  }

  private fun update(kind: RecentFileKind, batch: List<SwitcherRpcDto>, add: Boolean, putOnTop: Boolean) {
    val rows = batch.mapNotNull { dto ->
      when (dto) {
        is SwitcherRpcDto.File -> {
          val file = dto.virtualFileId.virtualFile() ?: return@mapNotNull null
          Entry(SwitcherVirtualFile(project, file, dto), dto.workspaceOrder)
        }
      }
    }
    synchronized(this) {
      val list = lists.getValue(kind)
      // the reply to `FetchFiles` comes right after its reset
      val isLive = !(add && list.reset)
      if (add) list.reset = false
      for (entry in rows.asReversed()) {
        val file = entry.row.virtualFile
        val isEcho = add && isLive && consumeEcho(kind, file)
        if (isFileOfUnloadingPlugin(file) || list.removed[file] == Removal.LOCAL) continue
        val previous = list.entries[file]
        if (previous == null && !add) continue
        if (putOnTop) list.entries.remove(file)
        val order = entry.order?.also { known -> newestOrder.accumulateAndGet(known) { a, b -> maxOf(a, b) } } ?: when {
          isEcho -> previous?.order ?: newestOrder.incrementAndGet()
          isLive && (add || putOnTop) -> newestOrder.incrementAndGet()
          else -> previous?.order
        }
        list.put(file, Entry(entry.row, order, previous?.isLocal == true))
      }
    }
  }

  private fun consumeEcho(kind: RecentFileKind, file: VirtualFile): Boolean {
    val pending = echoes.getValue(kind)
    val count = pending[file] ?: return false
    if (count > 1) pending[file] = count - 1 else pending.remove(file)
    return true
  }

  @Synchronized
  fun removeFilesOfUnloadingPlugins() {
    for (list in lists.values) {
      list.entries.keys.removeIf(::isFileOfUnloadingPlugin)
      list.removed.keys.removeIf(::isFileOfUnloadingPlugin)
    }
    echoes.values.forEach { it.keys.removeIf(::isFileOfUnloadingPlugin) }
  }
}

private fun localRow(project: Project, file: VirtualFile): SwitcherVirtualFile =
  SwitcherVirtualFile(project, file, file.name, AllIcons.FileTypes.Unknown)
