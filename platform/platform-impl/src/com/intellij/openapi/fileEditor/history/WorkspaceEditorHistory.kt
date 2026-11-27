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
import com.intellij.openapi.fileEditor.impl.EditorWindow
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.pointers.VirtualFilePointer
import com.intellij.openapi.vfs.pointers.VirtualFilePointerManager
import com.intellij.openapi.workspace.Workspace
import com.intellij.openapi.workspace.WorkspaceMembersListener
import com.intellij.openapi.workspace.impl.memberKey
import com.intellij.util.asDisposable
import kotlinx.coroutines.CoroutineScope
import kotlinx.serialization.Serializable
import org.jetbrains.annotations.ApiStatus

/**
 * The order of the recent files of all members. This order is the source of truth. The order registers each member
 * itself: it reads [Workspace.projects] and listens to [WorkspaceMembersListener]. [EditorHistoryManager] of a member
 * then gives its files, and a file with no record goes to the oldest end.
 *
 * The list is oldest first, as the entries of [EditorHistoryManager]. The order holds no editor state.
 * Each record keeps the key of its project and a [VirtualFilePointer] to its file, as a [HistoryEntry] does.
 * A record of a member that is not registered has no project.
 *
 * The workspace keeps its own order, because the order of one project has no value that compares with the order of
 * another project. [EditorHistoryManager] stays the service of one project for the editor state. It sends its events
 * here, and its order members answer from this order with a filter by its project. The close order of the tab limit
 * and the selection after a close in [EditorWindow] read this order.
 */
@ApiStatus.Internal
@Suppress("NonDefaultConstructor", "MismatchedLightServiceLevelAndCtor")
@Service(Service.Level.WORKSPACE)
@State(name = "WorkspaceEditorHistory", storages = [Storage(StoragePathMacros.PRODUCT_WORKSPACE_FILE)])
class WorkspaceEditorHistory(private val workspace: Workspace, private val coroutineScope: CoroutineScope)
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
   * Registers each member after the store loaded the saved order, so that a saved record gets its project.
   * A member that joins or leaves later gives a [WorkspaceMembersListener] event.
   */
  override fun initializeComponent() {
    workspace.messageBus.connect(coroutineScope).subscribe(WorkspaceMembersListener.TOPIC, object : WorkspaceMembersListener {
      override fun memberAdded(project: Project) {
        register(project, emptyList())
      }

      override fun memberRemoved(project: Project) {
        unregister(project)
      }
    })
    registerMembers()
  }

  /** Registers each project of [Workspace.projects]. A registered project stays as it is. */
  private fun registerMembers() {
    for (project in workspace.projects) {
      register(project, emptyList())
    }
  }

  /**
   * Joins the order of [project]. Each saved record of [project] keeps its position.
   *
   * [seed] is the order of the project, oldest first. A file of [seed] with no record goes to the oldest end, so the trim
   * of the join removes these files first. A file that the order dropped thus stays dropped, and no saved record leaves.
   */
  @Synchronized
  fun register(project: Project, seed: List<VirtualFile>) {
    val key = workspace.memberKey(project)
    for (record in records) {
      if (record.key == key && (record.project == null || record.project === project)) {
        record.project = project
      }
    }
    val urls = records.filter { it.project === project }.mapTo(HashSet()) { it.pointer.url }
    val added = seed.filter { urls.add(it.url) }.map { file -> newRecord(key, file, project) }
    records.addAll(0, added)
    trim()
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

  /**
   * Moves [file] of [project] to the newest end. A file with no record gets a new record there.
   * A saved record of [project] gets its project here, when the event comes before the registration.
   */
  @Synchronized
  fun moveToTop(project: Project, file: VirtualFile) {
    val url = file.url
    val key = workspace.memberKey(project)
    val index = records.indexOfFirst { it.pointer.url == url && (it.project === project || it.project == null && it.key == key) }
    val record = if (index < 0) newRecord(key, file, project) else records.removeAt(index)
    record.project = project
    records.add(record)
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
    registerMembers()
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
   */
  @Synchronized
  private fun trim() {
    val limit = UISettings.getInstance().recentFilesLimit + 1
    while (records.size > limit) {
      Disposer.dispose(records.removeAt(0).disposable)
    }
  }
}
