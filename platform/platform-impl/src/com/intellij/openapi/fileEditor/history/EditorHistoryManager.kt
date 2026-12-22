// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("ReplacePutWithAssignment", "ReplaceGetOrSet")

package com.intellij.openapi.fileEditor.history

import com.intellij.ide.ui.UISettings
import com.intellij.ide.ui.UISettingsListener
import com.intellij.openapi.Disposable
import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.StoragePathMacros
import com.intellij.openapi.components.service
import com.intellij.openapi.components.serviceAsync
import com.intellij.openapi.components.serviceIfCreated
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.extensions.ExtensionNotApplicableException
import com.intellij.openapi.extensions.ExtensionPointListener
import com.intellij.openapi.extensions.PluginDescriptor
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileEditorManagerEvent
import com.intellij.openapi.fileEditor.FileEditorManagerListener
import com.intellij.openapi.fileEditor.FileEditorProvider
import com.intellij.openapi.fileEditor.FileEditorProviderBean
import com.intellij.openapi.fileEditor.FileEditorState
import com.intellij.openapi.fileEditor.FileEditorStateLevel
import com.intellij.openapi.fileEditor.ex.FileEditorManagerEx
import com.intellij.openapi.fileEditor.ex.FileEditorWithProvider
import com.intellij.openapi.fileEditor.impl.EditorComposite
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.project.Project
import com.intellij.openapi.startup.ProjectActivity
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.pointers.VirtualFilePointerManager
import com.intellij.openapi.workspace.workspaceOrNull
import com.intellij.platform.diagnostic.telemetry.impl.span
import com.intellij.psi.PsiDocumentManager
import com.intellij.util.PlatformUtils
import com.intellij.util.SlowOperations
import com.intellij.util.application
import com.intellij.util.concurrency.ThreadingAssertions
import com.intellij.util.concurrency.annotations.RequiresBackgroundThread
import org.jdom.Element
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.VisibleForTesting

@Service(Service.Level.PROJECT)
@State(name = "editorHistoryManager", storages = [Storage(StoragePathMacros.PRODUCT_WORKSPACE_FILE)], getStateRequiresEdt = true)
class EditorHistoryManager internal constructor(private val project: Project) : PersistentStateComponent<Element?>, Disposable {
  /**
   * State corresponding to the most recent file is the last
   */
  private val entries = ArrayList<HistoryEntry>()

  /** The order of the workspace, or `null` in an environment with no workspace. Guarded by this manager. */
  private var workspaceOrder: WorkspaceEditorHistory? = null

  /** `true` after the first call of [workspaceOrder]. Guarded by this manager. */
  private var isWorkspaceOrderResolved = false

  init {
    val connection = project.messageBus.simpleConnect()
    connection.subscribe(UISettingsListener.TOPIC, UISettingsListener { trimToSize() })
    connection.subscribe(FileEditorManagerListener.Before.FILE_EDITOR_MANAGER, object : FileEditorManagerListener.Before {
      override fun beforeFileClosed(source: FileEditorManager, file: VirtualFile) {
        updateHistoryEntry(
          fileEditorManager = source,
          file = file,
          fallback = null,
          changeEntryOrderOnly = false,
        )
      }
    })
    FileEditorProviderBean.EP_NAME.addExtensionPointListener(object : ExtensionPointListener<FileEditorProviderBean> {
      override fun extensionRemoved(extension: FileEditorProviderBean, pluginDescriptor: PluginDescriptor) {
        // a provider that was never created has no entry
        val provider = extension.instanceIfCreated ?: return
        for (it in entries) {
          it.onProviderRemoval(provider)
        }
      }
    }, this)
  }

  companion object {
    private val LOG = logger<EditorHistoryManager>()

    @JvmStatic
    fun getInstance(project: Project): EditorHistoryManager {
      return project.service()
    }

    @JvmStatic
    fun getInstanceIfCreated(project: Project): EditorHistoryManager? {
      return project.serviceIfCreated()
    }

    suspend fun getInstanceAsync(project: Project): EditorHistoryManager = project.serviceAsync()

    /**
     * Initializes the [EditorHistoryManager] service so that its persisted history is loaded
     * within this suspending call. Invoke it before synchronous [getInstance] access on a
     * latency-sensitive path so that history loading does not block the caller.
     */
    @ApiStatus.Internal
    @RequiresBackgroundThread
    suspend fun preloadHistory(project: Project) {
      span("preloading editor history") {
        getInstanceAsync(project)
      }
    }
  }

  /**
   * The order of the workspace. The first call gives the local order to it, so a file with no saved record gets a record.
   * [WorkspaceEditorHistory] registers and unregisters the project itself.
   */
  @Synchronized
  private fun workspaceOrder(): WorkspaceEditorHistory? {
    if (!isWorkspaceOrderResolved) {
      // with no workspace in this environment, the manager keeps its own order
      val workspace = project.workspaceOrNull
      val order = workspace?.service<WorkspaceEditorHistory>()
      order?.register(project, localOrder())
      workspaceOrder = order
      isWorkspaceOrderResolved = true
    }
    return workspaceOrder
  }

  /** The files of the local entries, oldest first. */
  private fun localOrder(): List<VirtualFile> = entries.mapNotNull { it.file }

  @Synchronized
  private fun removeEntry(entry: HistoryEntry) {
    if (entries.remove(entry)) {
      entry.destroy()
    }
  }

  @Synchronized
  private fun moveOnTop(entry: HistoryEntry) {
    entries.remove(entry)
    entries.add(entry)
  }

  @ApiStatus.Internal
  @ApiStatus.Experimental
  interface IncludeInEditorHistoryFile : OptionallyIncluded {
    override fun isIncludedInEditorHistory(project: Project): Boolean = true
  }

  @ApiStatus.Internal
  @ApiStatus.Experimental
  interface OptionallyIncluded {
    fun isIncludedInEditorHistory(project: Project): Boolean
    fun isPersistedInEditorHistory(): Boolean = true
  }

  private fun isIncludedInHistory(file: VirtualFile): Boolean {
    if (file is OptionallyIncluded) return file.isIncludedInEditorHistory(project)

    // don't add files that cannot be found via VFM (light & etc.)
    return VirtualFileManager.getInstance().findFileByUrl(file.url) != null
  }

  /**
   * Makes file the most recent one
   */
  private fun fileOpenedImpl(
    file: VirtualFile,
    fallback: FileEditorWithProvider?,
    fileEditorManager: FileEditorManager,
  ) {
    ThreadingAssertions.assertEventDispatchThread()

    if (project.isDisposed || !isIncludedInHistory(file)) {
      return
    }

    val editorComposite = fileEditorManager.getComposite(file)
    var list = editorComposite?.allEditorsWithProviders ?: emptyList()
    if (list.isEmpty()) {
      list = listOfNotNull(fallback)
      if (list.isEmpty()) {
        // fileOpened notification is asynchronous, file could have been closed by now due to some reason
        return
      }
    }

    val selected = if (editorComposite is EditorComposite) {
      editorComposite.selectedWithProvider ?: list.first()
    }
    else {
      val selected = (fileEditorManager as? FileEditorManagerEx)?.getSelectedEditorWithProvider(file) ?: fallback
      val selectedProviderIndex = selected?.let { list.indexOf(it) } ?: -1
      if (selectedProviderIndex == -1) {
        LOG.error("Can't find $selected among $list")
        list.first()
      }
      else {
        list.get(selectedProviderIndex)
      }
    }

    getEntry(file)?.let {
      synchronized(this) {
        moveOnTop(it)
        workspaceOrder()?.moveToTop(project, file)
      }
      return
    }

    val stateMap = LinkedHashMap<FileEditorProvider, FileEditorState>(list.size)
    for (item in list) {
      val state = item.fileEditor.takeIf { it.isValid }?.getState(FileEditorStateLevel.FULL) ?: continue
      stateMap.put(item.provider, state)
    }

    val disposable = Disposer.newDisposable()
    val pointer = VirtualFilePointerManager.getInstance().create(file, disposable, null)
    val isPersisted = if (file is OptionallyIncluded) file.isPersistedInEditorHistory() else true

    val entry = HistoryEntry(
      filePointer = pointer,
      selectedProvider = selected.provider,
      isPreview = editorComposite != null && editorComposite.isPreview,
      disposable = disposable,
      isPersisted = isPersisted,
      providerToState = stateMap,
    )
    synchronized(this) {
      entries.add(entry)
      workspaceOrder()?.moveToTop(project, file)
      trimToSize()
    }
  }

  fun updateHistoryEntry(file: VirtualFile, changeEntryOrderOnly: Boolean) {
    updateHistoryEntry(
      fileEditorManager = FileEditorManager.getInstance(project),
      file = file,
      fallback = null,
      changeEntryOrderOnly = changeEntryOrderOnly,
    )
  }

  private fun updateHistoryEntry(
    fileEditorManager: FileEditorManager,
    file: VirtualFile,
    fallback: FileEditorWithProvider?,
    changeEntryOrderOnly: Boolean,
  ) {
    val composite = fileEditorManager.getComposite(file)
    val list: List<FileEditorWithProvider>
    var preview = false
    if (fallback == null) {
      if (composite == null) {
        return
      }
      list = composite.allEditorsWithProviders
      preview = composite.isPreview
    }
    else {
      list = listOf(fallback)
    }

    if (list.isEmpty()) {
      // not opened in any editor at the moment makes no sense to put the file in the history
      return
    }

    val entry = getEntry(file)
    if (entry == null) {
      // The size of an entry list can be less than the number of opened editors (some entries can be removed)
      // the composite check keeps a deferred selection notification from re-creating an entry for an already closed file
      if (file.isValid && composite != null) {
        // the file could have been deleted, so the isValid() check is essential
        fileOpenedImpl(
          file = file,
          fallback = fallback,
          fileEditorManager = fileEditorManager,
        )
      }
      return
    }

    if (!changeEntryOrderOnly) {
      // update entry state
      for ((editor, provider) in list.reversed()) {
        // can happen if fileEditorProvider is null
        if (!editor.isValid) {
          // this can happen, for example, if a file extension was changed
          // and this method was called during the corresponding myEditor close up
          continue
        }

        val oldState = entry.getState(provider)
        val newState = editor.getState(FileEditorStateLevel.FULL)
        if (newState != oldState) {
          entry.putState(provider, newState)
        }
      }
    }

    val selectedEditorWithProvider = (fileEditorManager as? FileEditorManagerEx)?.getSelectedEditorWithProvider(file)
    if (selectedEditorWithProvider != null) {
      entry.selectedProvider = selectedEditorWithProvider.provider
      if (changeEntryOrderOnly) {
        synchronized(this) {
          moveOnTop(entry)
          workspaceOrder()?.moveToTop(project, file)
        }
      }
    }
    if (preview) {
      entry.isPreview = true
    }
  }

  /**
   * @return array of valid files that are in the history, the oldest first.
   */
  @get:Synchronized
  val files: Array<VirtualFile>
    get() = VfsUtilCore.toVirtualFileArray(fileList)

  /**
   * For internal or test-only usage.
   */
  @VisibleForTesting
  @Synchronized
  fun removeAllFiles() {
    clearEntries()
    workspaceOrder()?.removeAll(project)
  }

  /** Destroys the local entries. The workspace order does not change. */
  @Synchronized
  private fun clearEntries() {
    for (entry in entries) {
      entry.destroy()
    }
    entries.clear()
  }

  /**
   * @return a list of valid files that are in the history of this project, the oldest first,
   * from the workspace order when registered.
   */
  @get:Synchronized
  val fileList: List<VirtualFile>
    get() = workspaceOrder()?.fileList(project) ?: localOrder()

  @Synchronized
  fun hasBeenOpen(f: VirtualFile): Boolean = workspaceOrder()?.hasBeenOpen(project, f) ?: entries.any { f == it.file }

  /**
   * Removes specified `file` from history. The method does
   * nothing if `file` is not in the history.
   *
   * @exception IllegalArgumentException if `file`
   * is `null`
   */
  @Synchronized
  fun removeFile(file: VirtualFile) {
    getEntry(file)?.let { removeEntry(it) }
    workspaceOrder()?.remove(project, file)
  }

  fun getState(file: VirtualFile, provider: FileEditorProvider): FileEditorState? = getEntry(file)?.getState(provider)

  fun getSelectedProvider(file: VirtualFile): FileEditorProvider? = getEntry(file)?.selectedProvider

  @Synchronized
  private fun getEntry(file: VirtualFile): HistoryEntry? = entries.lastOrNull {
    it.file == file || (!file.isValid && it.filePointer.url == file.url)
  }

  /**
   * If total number of files in history more than `UISettings.RECENT_FILES_LIMIT`
   * then removes the oldest ones to fit the history to new size.
   * Keeps the editor state of each open file, also above the limit.
   */
  @Synchronized
  private fun trimToSize() {
    val limit = UISettings.getInstance().recentFilesLimit + 1
    if (entries.size <= limit) {
      return
    }
    val fileEditorManager = project.serviceIfCreated<FileEditorManager>()
    val iterator = entries.iterator()
    var size = entries.size
    while (size > limit && iterator.hasNext()) {
      val entry = iterator.next()
      val file = entry.file
      if (file != null && fileEditorManager != null && fileEditorManager.isFileOpen(file)) {
        continue
      }
      iterator.remove()
      entry.destroy()
      size--
    }
  }

  override fun loadState(state: Element) {
    // each HistoryEntry contains disposable that must be disposed to dispose a corresponding virtual file pointer
    // the load keeps the workspace order, and the order gets the loaded files below or at its first use
    clearEntries()

    // backward compatibility - previous entry maybe duplicated
    val fileToElement = LinkedHashMap<String, Element>()
    for (e in state.getChildren(HistoryEntry.TAG)) {
      val file = e.getAttributeValue(HistoryEntry.FILE_ATTRIBUTE)
      fileToElement.remove(file)
      // the last is the winner
      fileToElement.put(file, e)
    }

    if (PlatformUtils.isJetBrainsClient()) {
      // JetBrains Client doesn't have local files, so there is no need to load a history here
      return
    }

    val list = fileToElement.values.mapNotNull { element ->
      try {
        SlowOperations.knownIssue("IDEA-333919, EA-831462").use {
          HistoryEntry.createHeavy(project, element)
        }
      }
      catch (ignored: ProcessCanceledException) {
        null
      }
      catch (e: Exception) {
        LOG.error(e)
        null
      }
    }
    synchronized(this) {
      entries.addAll(list)
      workspaceOrder?.register(project, localOrder())
    }
  }

  @Synchronized
  override fun getState(): Element {
    val element = Element("state")
    // update history before saving
    val fileEditorManager = FileEditorManager.getInstance(project)
    for (file in fileEditorManager.openFiles.reversed()) {
      // we have to update only files that are in history
      if (getEntry(file) != null) {
        updateHistoryEntry(
          fileEditorManager = fileEditorManager,
          file = file,
          fallback = null,
          changeEntryOrderOnly = false,
        )
      }
    }
    for (entry in entries) {
      if (entry.isPersisted) {
        element.addContent(entry.writeExternal(project))
      }
    }
    return element
  }

  @Synchronized
  override fun dispose() {
    // the workspace order unregisters the project itself
    clearEntries()
  }

  /**
   * Updates history
   */
  internal class MyEditorManagerListener(private val project: Project) : FileEditorManagerListener {
    private val service by lazy(LazyThreadSafetyMode.NONE) { getInstance(project) }

    override fun fileOpened(source: FileEditorManager, file: VirtualFile) {
      service.fileOpenedImpl(
        file = file,
        fallback = null,
        fileEditorManager = source,
      )
    }

    override fun selectionChanged(event: FileEditorManagerEvent) {
      // updateHistoryEntry does commitDocument, which is 1) costly and 2) cannot be performed from within PSI change listener
      // so defer updating history entry until documents are committed to improve responsiveness
      PsiDocumentManager.getInstance(project).performWhenAllCommitted {
        if (project.isDisposed) {
          return@performWhenAllCommitted
        }
        val newEditor = event.newEditor
        if (newEditor != null && !newEditor.isValid) {
          return@performWhenAllCommitted
        }

        val oldFile = event.oldFile
        if (oldFile != null) {
          service.updateHistoryEntry(
            fileEditorManager = event.manager,
            file = oldFile,
            fallback = event.oldEditor?.let { FileEditorWithProvider(fileEditor = it, provider = event.oldProvider!!) },
            changeEntryOrderOnly = false,
          )
        }

        val newFile = event.newFile
        if (newFile != null) {
          service.updateHistoryEntry(
            fileEditorManager = event.manager,
            file = newFile,
            fallback = event.newEditor?.let { FileEditorWithProvider(fileEditor = it, provider = event.newProvider!!) },
            changeEntryOrderOnly = true,
          )
        }
      }
    }
  }
}

// Guarantee that EditorHistoryManager is created at some point regardless opened tabs
internal class EditorHistoryManagerStartup : ProjectActivity {
  init {
    if (application.isHeadlessEnvironment()) throw ExtensionNotApplicableException.create()
  }

  override suspend fun execute(project: Project) {
    EditorHistoryManager.preloadHistory(project)
  }
}