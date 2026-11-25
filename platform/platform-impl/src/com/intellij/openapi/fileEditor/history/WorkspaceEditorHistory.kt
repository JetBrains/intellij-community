// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.history

import com.intellij.ide.ui.UISettings
import com.intellij.ide.ui.UISettingsListener
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.StoragePathMacros
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.pointers.VirtualFilePointer
import com.intellij.openapi.vfs.pointers.VirtualFilePointerManager
import com.intellij.openapi.workspace.LegacyWorkspaceHostApi
import com.intellij.openapi.workspace.Workspace
import com.intellij.util.asDisposable
import kotlinx.coroutines.CoroutineScope
import kotlinx.serialization.Serializable
import org.jetbrains.annotations.ApiStatus

/**
 * The order of the recent files of all members. A member gives its own order when it registers.
 *
 * The list is oldest first, as the entries of [EditorHistoryManager]. The order holds no editor state.
 * A record of a member that is not registered keeps only the key of its project and the URL of its file.
 */
@ApiStatus.Internal
@Suppress("NonDefaultConstructor", "MismatchedLightServiceLevelAndCtor")
@Service(Service.Level.WORKSPACE)
@State(name = "WorkspaceEditorHistory", storages = [Storage(StoragePathMacros.PRODUCT_WORKSPACE_FILE)])
class WorkspaceEditorHistory(private val workspace: Workspace, coroutineScope: CoroutineScope)
  : PersistentStateComponent<WorkspaceEditorHistory.State> {
  /** The saved order. */
  @Serializable
  data class State(val entries: List<Item> = emptyList())

  /** One saved record. [project] is the key of the project of the record, `null` for the host project. */
  @Serializable
  data class Item(val project: String? = null, val url: String)

  /** One record of a registered member. */
  data class Entry(val project: Project, val file: VirtualFile)

  /**
   * One record. [pointer] lives until [disposable] is disposed. A record of a registered member holds the project.
   * [isPersisted] is `false` for a file that must not go into the saved order.
   */
  private class Record(
    val key: String?,
    val pointer: VirtualFilePointer,
    val disposable: Disposable,
    var project: Project?,
    val isPersisted: Boolean,
  )

  /** The parent of the pointers of all records. */
  private val disposable = coroutineScope.asDisposable()

  /** The records, oldest first. */
  private val records = ArrayList<Record>()

  init {
    ApplicationManager.getApplication().messageBus.connect(coroutineScope)
      .subscribe(UISettingsListener.TOPIC, UISettingsListener { trim() })
  }

  /**
   * Joins the order of [project]. A saved record keeps its position, a new file goes to the oldest end.
   * The trim of the join removes the other records first, so a member that joins a full order keeps its new files.
   *
   * [order] is the order of the project, oldest first. A saved record of [project] with a file that is not in [order] leaves.
   */
  fun register(project: Project, order: List<VirtualFile>) {
    val key = keyOf(project)
    val files = order.associateByTo(LinkedHashMap()) { it.url }
    val iterator = records.iterator()
    while (iterator.hasNext()) {
      val record = iterator.next()
      if (record.key != key || (record.project != null && record.project !== project)) {
        continue
      }
      if (files.remove(record.pointer.url) != null) {
        record.project = project
      }
      else {
        iterator.remove()
        Disposer.dispose(record.disposable)
      }
    }
    val added = files.values.map { file -> newRecord(key, file, project) }
    records.addAll(0, added)
    trim(keep = added.toSet())
  }

  /**
   * Leaves the order. Each saved record of [project] keeps its key and its pointer for the next registration.
   * The other records of [project] leave, because the pointer of a light file keeps the file and its project.
   */
  @Synchronized
  fun unregister(project: Project) {
    val iterator = records.iterator()
    while (iterator.hasNext()) {
      val record = iterator.next()
      if (record.project !== project) {
        continue
      }
      if (isSaved(record)) {
        record.project = null
      }
      else {
        iterator.remove()
        Disposer.dispose(record.disposable)
      }
    }
  }

  /** Moves [file] of [project] to the newest end. A file with no record gets a new record there. */
  @Synchronized
  fun moveToTop(project: Project, file: VirtualFile) {
    val url = file.url
    val index = records.indexOfFirst { it.project === project && it.pointer.url == url }
    records.add(if (index < 0) newRecord(keyOf(project), file, project) else records.removeAt(index))
    trim()
  }

  @Synchronized
  fun remove(project: Project, file: VirtualFile) {
    val url = file.url
    removeRecords { it.project === project && it.pointer.url == url }
  }

  @Synchronized
  fun removeAll(project: Project) {
    removeRecords { it.project === project }
  }

  /** The records of the registered members with a valid file, oldest first. */
  @Synchronized
  fun entries(): List<Entry> {
    return records.mapNotNull { record ->
      val project = record.project ?: return@mapNotNull null
      val file = record.pointer.file?.takeIf { it.isValid } ?: return@mapNotNull null
      Entry(project, file)
    }
  }

  /** The files of [project] in the workspace order, oldest first. */
  @Synchronized
  fun fileList(project: Project): List<VirtualFile> = entries().filter { it.project === project }.map { it.file }

  @Synchronized
  fun hasBeenOpen(project: Project, file: VirtualFile): Boolean = entries().any { it.project === project && it.file == file }

  @Synchronized
  override fun getState(): State {
    return State(records.filter(::isSaved).map { Item(it.key, it.pointer.url) })
  }

  @Synchronized
  override fun loadState(state: State) {
    removeRecords { true }
    state.entries.filter { hasFileSystem(it.url) }.mapTo(records) { newRecord(it) }
    trim()
  }

  /** The record of [file] of a registered member. The pointer comes from the file, so a light file keeps its file. */
  private fun newRecord(key: String?, file: VirtualFile, project: Project): Record {
    val recordDisposable = Disposer.newDisposable(disposable)
    val pointer = VirtualFilePointerManager.getInstance().create(file, recordDisposable, null)
    val isPersisted = file !is EditorHistoryManager.OptionallyIncluded || file.isPersistedInEditorHistory()
    return Record(key, pointer, recordDisposable, project, isPersisted)
  }

  /** The record of a saved [item]. No member holds it until the project of the item registers. */
  private fun newRecord(item: Item): Record {
    val recordDisposable = Disposer.newDisposable(disposable)
    val pointer = VirtualFilePointerManager.getInstance().create(item.url, recordDisposable, null)
    return Record(item.project, pointer, recordDisposable, project = null, isPersisted = true)
  }

  /** `true` when [record] goes into the saved order. Only such a record can match the order of a later registration. */
  private fun isSaved(record: Record): Boolean = record.isPersisted && hasFileSystem(record.pointer.url)

  /** `true` when a registered file system has the protocol of [url]. A pointer of another URL never finds its file. */
  private fun hasFileSystem(url: String): Boolean {
    val protocol = VirtualFileManager.extractProtocol(url) ?: return false
    return VirtualFileManager.getInstance().getFileSystem(protocol) != null
  }

  private inline fun removeRecords(predicate: (Record) -> Boolean) {
    val iterator = records.iterator()
    while (iterator.hasNext()) {
      val record = iterator.next()
      if (predicate(record)) {
        iterator.remove()
        Disposer.dispose(record.disposable)
      }
    }
  }

  /**
   * Keeps at most `recentFilesLimit + 1` records over all members. The oldest leave. No editor state changes.
   * The records in [keep] leave only when no other record is left to remove.
   */
  @Synchronized
  private fun trim(keep: Set<Record> = emptySet()) {
    val limit = UISettings.getInstance().recentFilesLimit + 1
    var excess = records.size - limit
    if (excess > 0 && keep.isNotEmpty()) {
      val iterator = records.iterator()
      while (excess > 0 && iterator.hasNext()) {
        val record = iterator.next()
        if (record !in keep) {
          iterator.remove()
          Disposer.dispose(record.disposable)
          excess--
        }
      }
    }
    while (records.size > limit) {
      Disposer.dispose(records.removeAt(0).disposable)
    }
  }

  /** The key of [project] in this order: `null` for the host project of [workspace], the system-independent `basePath` else. */
  @OptIn(LegacyWorkspaceHostApi::class)
  private fun keyOf(project: Project): String? {
    return if (project === workspace.hostProject) null else project.basePath?.let(FileUtil::toSystemIndependentName)
  }
}
