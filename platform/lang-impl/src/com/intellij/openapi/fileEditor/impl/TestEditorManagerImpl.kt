// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("ReplacePutWithAssignment", "ReplaceGetOrSet")

package com.intellij.openapi.fileEditor.impl

import com.intellij.codeInsight.intention.preview.IntentionPreviewUtils
import com.intellij.codeWithMe.ClientId.Companion.current
import com.intellij.codeWithMe.ClientId.Companion.isCurrentlyUnderLocalId
import com.intellij.codeWithMe.ClientId.Companion.isLocal
import com.intellij.ide.highlighter.HighlighterFactory
import com.intellij.injected.editor.VirtualFileWindow
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.client.ClientKind
import com.intellij.openapi.client.ClientSessionsManager.Companion.getProjectSession
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.fileEditor.ClientFileEditorManager
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileEditor.FileEditorOpenMode
import com.intellij.openapi.fileEditor.FileEditorOpenRequest
import com.intellij.openapi.fileEditor.FileEditorComposite
import com.intellij.openapi.fileEditor.FileEditorManagerEvent
import com.intellij.openapi.fileEditor.FileEditorManagerListener
import com.intellij.openapi.fileEditor.FileEditorNavigatable
import com.intellij.openapi.fileEditor.FileEditorPolicy
import com.intellij.openapi.fileEditor.FileEditorProvider
import com.intellij.openapi.fileEditor.FileEditorState
import com.intellij.openapi.fileEditor.NavigatableFileEditor
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.fileEditor.TextEditor
import com.intellij.openapi.fileEditor.ex.FileEditorManagerEx
import com.intellij.openapi.fileEditor.ex.FileEditorWithProvider
import com.intellij.openapi.fileEditor.ex.toEditorOpenRequest
import com.intellij.openapi.fileEditor.impl.text.TextEditorImpl
import com.intellij.openapi.fileEditor.impl.text.TextEditorProvider
import com.intellij.openapi.fileEditor.workspace.EditorCloseRequest
import com.intellij.openapi.fileEditor.workspace.EditorOpenRequest
import com.intellij.openapi.fileEditor.workspace.EditorTabActivation
import com.intellij.openapi.fileTypes.BinaryFileTypeDecompilers
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectCloseListener
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.Pair
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.newvfs.BulkFileListener
import com.intellij.openapi.vfs.newvfs.BulkFileListenerBackgroundable
import com.intellij.openapi.vfs.newvfs.events.VFileDeleteEvent
import com.intellij.openapi.vfs.newvfs.events.VFileEvent
import com.intellij.testFramework.LightVirtualFile
import com.intellij.util.IncorrectOperationException
import com.intellij.util.concurrency.annotations.RequiresEdt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.jdom.Element
import java.awt.Component
import java.util.Collections
import java.util.concurrent.CompletableFuture
import javax.swing.JComponent

internal class TestEditorManagerImpl(override val project: Project) : FileEditorManagerEx(), Disposable {
  companion object {
    private val LOG: Logger = logger<TestEditorManagerImpl>()
    private val LIGHT_VIRTUAL_FILE: MyLightVirtualFile = MyLightVirtualFile()
    private val stubProvider: FileEditorProvider
      get() {
        return object : FileEditorProvider {
          override fun accept(project: Project, file: VirtualFile) = false

          override fun acceptRequiresReadAction() = false

          override fun createEditor(project: Project, file: VirtualFile): FileEditor = throw IncorrectOperationException()

          override fun disposeEditor(editor: FileEditor) = Disposer.dispose(editor)

          override fun readState(sourceElement: Element, project: Project, file: VirtualFile): FileEditorState {
            throw IncorrectOperationException()
          }

          override fun getEditorTypeId() = ""

          override fun getPolicy(): FileEditorPolicy = throw IncorrectOperationException()
        }
      }
  }

  private val testEditorSplitter: TestEditorSplitter = TestEditorSplitter()
  private var counter: Int = 0
  private val virtualFileToEditor: MutableMap<VirtualFile?, Editor?> = Collections.synchronizedMap(HashMap<VirtualFile, Editor?>())
  private var activeFile: VirtualFile? = null

  private class MyLightVirtualFile : LightVirtualFile("Dummy.java") {
    fun clearUserDataOnDispose() {
      clearUserData()
    }
  }

  init {
    ApplicationManager.getApplication().messageBus.connect(this).subscribe(ProjectCloseListener.TOPIC, object : ProjectCloseListener {
      override fun projectClosed(project: Project) {
        if (this@TestEditorManagerImpl.project === project) {
          closeAllFiles()
        }
      }
    })
    project.messageBus.connect(this).subscribe(VirtualFileManager.VFS_CHANGES_BG, object : BulkFileListenerBackgroundable {
      override fun before(events: List<VFileEvent>) {
        for (event in events) {
          if (event is VFileDeleteEvent) {
            val filesToClose = openFiles.filter { VfsUtilCore.isAncestor(event.file, it, false) }
            if (filesToClose.isNotEmpty()) {
              ApplicationManager.getApplication().invokeLater({
                  for (file in filesToClose) {
                    if (openFiles.contains(file)) {
                      closeFile(file)
                    }
                  }
                }, project.disposed)
            }
          }
        }
      }
    })
  }

  override fun openBlocking(request: EditorOpenRequest): FileEditorComposite {
    return doOpenFile(descriptor = OpenFileDescriptor(project, request.file), request = request)
  }

  // editor creation is EDT-confined, while the suspending API contract allows calls from any thread
  override suspend fun open(request: EditorOpenRequest): FileEditorComposite =
    EditorOpenTracker.getInstance(project).runWithTracking {
      withContext(Dispatchers.EDT) {
        doOpenFile(descriptor = OpenFileDescriptor(project, request.file), request = request)
      }
    }

  override suspend fun close(request: EditorCloseRequest): Boolean = withContext(Dispatchers.EDT) { closeBlocking(request) }

  override fun closeBlocking(request: EditorCloseRequest): Boolean {
    when (request) {
      is EditorCloseRequest.File -> closeFile(request.file)
      is EditorCloseRequest.Composites -> request.composites.forEach { closeFile(it.file) }
      is EditorCloseRequest.All -> closeAllFiles()
    }
    return true
  }

  override suspend fun openTextEditor(
    descriptor: OpenFileDescriptor,
    request: FileEditorOpenRequest,
  ): Editor? = EditorOpenTracker.getInstance(project).runWithTracking {
    val composite = openInEditorNow(descriptor, request)
    withContext(Dispatchers.EDT) {
      selectPreferredTextEditor(composite, null)?.editor
    }
  }

  override suspend fun openEditor(
    descriptor: FileEditorNavigatable,
    request: FileEditorOpenRequest,
  ): FileEditorComposite = EditorOpenTracker.getInstance(project).runWithTracking {
    openInEditorNow(descriptor, request)
  }

  private suspend fun openInEditorNow(descriptor: FileEditorNavigatable, request: FileEditorOpenRequest): FileEditorComposite {
    checkRequest(request)
    return withContext(Dispatchers.EDT) {
      doOpenFile(descriptor, request.toEditorOpenRequest(descriptor.file))
    }
  }

  override fun requestOpenEditor(descriptor: FileEditorNavigatable, request: FileEditorOpenRequest): CompletableFuture<FileEditorComposite> {
    checkRequest(request)
    return super.requestOpenEditor(descriptor, request.withOpenMode(FileEditorOpenMode.DEFAULT))
  }

  override fun requestOpenTextEditor(descriptor: OpenFileDescriptor, request: FileEditorOpenRequest): CompletableFuture<Editor?> {
    checkRequest(request)
    return super.requestOpenTextEditor(descriptor, request.withOpenMode(FileEditorOpenMode.DEFAULT))
  }

  private fun checkRequest(request: FileEditorOpenRequest) {
    require(request.openMode == FileEditorOpenMode.MANAGED || request.openMode == FileEditorOpenMode.DEFAULT) {
      "The light editor manager does not support editor window placement"
    }
    require(request.selectAsCurrent && !request.pin && !request.usePreviewTab) {
      "The light editor manager does not support background tabs, pinning, or preview tabs"
    }
  }

  override fun requestOpenFile(file: VirtualFile, request: FileEditorOpenRequest): CompletableFuture<FileEditorComposite> {
    checkRequest(request)
    return super.requestOpenFile(file, request.withOpenMode(FileEditorOpenMode.DEFAULT))
  }

  override suspend fun openFile(file: VirtualFile, request: FileEditorOpenRequest): FileEditorComposite {
    checkRequest(request)
    return super.openFile(file, request)
  }

  private fun openFileImpl3(openFileDescriptor: FileEditorNavigatable, request: EditorOpenRequest): FileEditorComposite {
    val file = openFileDescriptor.file
    if (!isCurrentlyUnderLocalId) {
      val clientRequest = EditorOpenRequest(file, request.activation, request.place, request.reuseOpen, request.pin, request.preview)
      clientFileEditorManager?.openBlocking(clientRequest) ?: return FileEditorComposite.EMPTY
    }

    if (!file.isValid) return FileEditorComposite.EMPTY

    val isNewEditor = !virtualFileToEditor.containsKey(file)

    // for non-text editors. uml, etc
    var provider = file.getUserData(FileEditorProvider.KEY)
    val fileEditor: FileEditor
    val editor: Editor?
    if (provider != null && provider.accept(project, file)) {
      fileEditor = provider.createEditor(project, file)
      if (fileEditor is TextEditor) {
        editor = fileEditor.editor
        TextEditorProvider.putTextEditor(editor, fileEditor)
      }
      else {
        editor = null
      }
    }
    else {
      // text editor
      editor = doOpenTextEditor(openFileDescriptor)
      fileEditor = TextEditorProvider.getInstance().getTextEditor(editor)
      provider = stubProvider
    }
    virtualFileToEditor.put(file, editor)
    activeFile = file
    if (editor != null) {
      // This code clears selection in tests, to disable this test-only behaviour use the next system property
      if ("disabled" != System.getProperty("clear.selection.in.tests")) {
        editor.selectionModel.removeSelection()
      }
      if (openFileDescriptor is OpenFileDescriptor) {
        openFileDescriptor.navigateIn(editor)
      }
    }
    modifyTabWell {
      testEditorSplitter.openAndFocusTab(file, fileEditor, provider)
      if (isNewEditor) {
        eventPublisher().fileOpened(this, file)
      }
    }
    return FileEditorComposite.createFileEditorComposite(allEditors = listOf(fileEditor), allProviders = listOf(provider))
  }

  private fun modifyTabWell(tabWellModification: Runnable) {
    if (project.isDisposed) {
      return
    }

    val lastFocusedEditor = testEditorSplitter.focusedFileEditor
    val lastFocusedFile = testEditorSplitter.focusedFile
    val oldProvider = testEditorSplitter.providerFromFocused
    tabWellModification.run()
    val currentlyFocusedEditor = testEditorSplitter.focusedFileEditor
    val currentlyFocusedFile = testEditorSplitter.focusedFile
    val newProvider = testEditorSplitter.providerFromFocused
    val event = FileEditorManagerEvent(manager = this,
                                       oldFile = lastFocusedFile,
                                       oldEditor = lastFocusedEditor,
                                       oldProvider = oldProvider,
                                       newFile = currentlyFocusedFile,
                                       newEditor = currentlyFocusedEditor,
                                       newProvider = newProvider)
    eventPublisher().selectionChanged(event)
  }

  private fun eventPublisher(): FileEditorManagerListener {
    return project.messageBus.syncPublisher(FileEditorManagerListener.FILE_EDITOR_MANAGER)
  }

  override fun notifyPublisher(runnable: Runnable) {
    runnable.run()
  }

  override fun getSplittersFor(component: Component): EditorsSplitters? = null

  override fun createSplitter(orientation: Int, window: EditorWindow?) {
    val containerName = createNewTabbedContainerName()
    testEditorSplitter.setActiveTabGroup(containerName)
  }

  private fun createNewTabbedContainerName(): String {
    counter++
    return "SplitTabContainer$counter"
  }

  override fun changeSplitterOrientation() {}

  override val isInSplitter: Boolean
    get() = false

  override fun hasOpenedFile(): Boolean = false

  override val currentFile: VirtualFile?
    get() {
      if (!isCurrentlyUnderLocalId) {
        val clientManager = clientFileEditorManager ?: return null
        return clientManager.getSelectedFile()
      }
      return activeFile
    }

  private val clientFileEditorManager: ClientFileEditorManager?
    get() {
      val clientId = current
      LOG.assertTrue(!clientId.isLocal, "Trying to get ClientFileEditorManager for local ClientId")
      val session = getProjectSession(project, clientId)
      return session?.getService(ClientFileEditorManager::class.java)
    }

  override fun getSelectedEditorWithProvider(file: VirtualFile): FileEditorWithProvider? {
    if (!isCurrentlyUnderLocalId) {
      val clientManager = clientFileEditorManager ?: return null
      return clientManager.getComposite(file)?.selectedWithProvider
    }

    return testEditorSplitter.getEditorAndProvider(hostFile(file))?.let {
      FileEditorWithProvider(it.first, it.second)
    }
  }

  override fun isChanged(editor: EditorComposite): Boolean = false

  override fun getNextWindow(window: EditorWindow): EditorWindow? = null

  override fun getPrevWindow(window: EditorWindow): EditorWindow? = null

  override fun addTopComponent(editor: FileEditor, component: JComponent) {}
  override fun removeTopComponent(editor: FileEditor, component: JComponent) {}
  override fun addBottomComponent(editor: FileEditor, component: JComponent) {}
  override fun removeBottomComponent(editor: FileEditor, component: JComponent) {}

  override fun closeAllFiles() {
    for (file in openFiles) {
      closeFile(file)
    }
  }

  override val selectedEditorFlow: StateFlow<FileEditor?>
    get() = MutableStateFlow(null).asStateFlow()

  override var currentWindow: EditorWindow?
    get() = null
    set(_) {}

  override val activeWindow: CompletableFuture<EditorWindow?>
    get() = CompletableFuture.completedFuture(null)

  override fun unsplitAllWindow() {}

  override val windows: Array<EditorWindow>
    get() = emptyArray()

  override val selectedEditorWithRemotes: Collection<FileEditor>
    get() {
      val result = ArrayList<FileEditor>()
      result.addAll(selectedEditors)
      for (m in allClientFileEditorManagers) {
        result.addAll(m.getSelectedEditors())
      }
      return result
    }

  override fun isFileOpen(file: VirtualFile): Boolean {
    if (!isCurrentlyUnderLocalId) {
      val clientManager = clientFileEditorManager ?: return false
      return clientManager.isFileOpen(file)
    }
    return getEditor(hostFile(file)) != null
  }

  override fun isFileOpenWithRemotes(file: VirtualFile): Boolean {
    if (isFileOpen(file)) {
      return true
    }
    return allClientFileEditorManagers.any { it.isFileOpen(file) }
  }

  override fun getEditorList(file: VirtualFile): List<FileEditor> {
    return listOf(getSelectedEditor(file) ?: return emptyList())
  }

  override fun getEditors(file: VirtualFile): Array<FileEditor> {
    return arrayOf(getSelectedEditor(file) ?: return FileEditor.EMPTY_ARRAY)
  }

  override fun getAllEditorList(file: VirtualFile): List<FileEditor> {
    val result = ArrayList<FileEditor>()
    result.addAll(getEditorList(file))
    for (clientManager in allClientFileEditorManagers) {
      result.addAll(clientManager.getEditors(file))
    }
    return result
  }

  override fun getAllEditors(file: VirtualFile): Array<FileEditor> {
    val list = getAllEditorList(file)
    @Suppress("PLATFORM_CLASS_MAPPED_TO_KOTLIN", "UNCHECKED_CAST")
    return if (list.isEmpty()) FileEditor.EMPTY_ARRAY else (list as java.util.Collection<FileEditor>).toArray(FileEditor.EMPTY_ARRAY)

  }

  override val openFilesWithRemotes: List<VirtualFile>
    get() {
      return (openFiles.asSequence() + allClientFileEditorManagers.asSequence().flatMap { it.getAllFiles() }).toList()
    }

  override fun getSiblings(file: VirtualFile): List<VirtualFile> = throw UnsupportedOperationException()

  override fun dispose() {
    closeAllFiles()
    LIGHT_VIRTUAL_FILE.clearUserDataOnDispose()
  }

  override fun closeFile(file: VirtualFile) {
    if (!isCurrentlyUnderLocalId) {
      val clientManager = clientFileEditorManager ?: return
      clientManager.closeFile(file, false)
      return
    }

    val editor = virtualFileToEditor.remove(file)

    testEditorSplitter.getEditorAndProvider(file)?.let {
      val fileEditor = it.first
      val provider = it.second

      provider.disposeEditor(fileEditor)
      if (editor != null && !editor.isDisposed) {
        EditorFactory.getInstance().releaseEditor(editor)
      }
      if (!project.isDisposed) {
        eventPublisher().fileClosed(this, file)
      }
    }

    if (file == activeFile) {
      activeFile = null
    }
    modifyTabWell { testEditorSplitter.closeFile(file) }
  }

  override fun closeFile(file: VirtualFile, window: EditorWindow) {
    closeFile(file)
  }

  override fun closeFileWithChecks(file: VirtualFile, window: EditorWindow): Boolean {
    closeFile(file)
    return true
  }

  override val selectedFiles: Array<VirtualFile>
    get() {
      if (!isCurrentlyUnderLocalId) {
        val clientManager = clientFileEditorManager ?: return VirtualFile.EMPTY_ARRAY
        return clientManager.getSelectedFiles().toTypedArray()
      }
      return arrayOf(activeFile ?: return VirtualFile.EMPTY_ARRAY)
    }

  override val selectedEditors: Array<FileEditor>
    get() {
      if (!isCurrentlyUnderLocalId) {
        return (clientFileEditorManager ?: return FileEditor.EMPTY_ARRAY).getSelectedEditors().toTypedArray()
      }
      return getEditors(activeFile ?: return FileEditor.EMPTY_ARRAY)
    }

  override val selectedTextEditor: Editor?
    get() {
      if (!isCurrentlyUnderLocalId) {
        return (clientFileEditorManager?.getSelectedEditor() as? TextEditor)?.editor
      }
      return IntentionPreviewUtils.getPreviewEditor() ?: getEditor(activeFile ?: return null)
    }

  @get:RequiresEdt
  override val selectedTextEditorWithRemotes: Array<Editor>
    get() {
      val result = ArrayList<Editor>()
      for (e in selectedEditorWithRemotes) {
        if (e is TextEditor) {
          result.add(e.editor)
        }
      }
      return result.toTypedArray()
    }

  override val component: JComponent?
    get() = null

  override val openFiles: Array<VirtualFile>
    get() {
      if (!isCurrentlyUnderLocalId) {
        return (clientFileEditorManager ?: return VirtualFile.EMPTY_ARRAY).getAllFiles().toTypedArray()
      }
      return synchronized(virtualFileToEditor) { VfsUtilCore.toVirtualFileArray(virtualFileToEditor.keys) }
    }

  fun getEditor(file: VirtualFile): Editor? = virtualFileToEditor.get(file)

  override val allEditors: Array<FileEditor>
    get() {
      val result = ArrayList<FileEditor>()

      val files = synchronized(virtualFileToEditor) { virtualFileToEditor.keys.toList() }
      result += files.mapNotNull {
        testEditorSplitter.getEditorAndProvider(it)?.first
      }
      for (clientManager in allClientFileEditorManagers) {
        result += clientManager.getAllEditors()
      }

      return result.toTypedArray()
    }

  private val allClientFileEditorManagers: List<ClientFileEditorManager>
    get() = project.getServices(ClientFileEditorManager::class.java, ClientKind.REMOTE)

  @Suppress("OVERRIDE_DEPRECATION")
  override fun openTextEditor(descriptor: OpenFileDescriptor, focusEditor: Boolean): Editor? {
    for ((fileEditor, _) in doOpenFile(
      descriptor,
      focusRequest(
        descriptor, focusEditor
      )
    ).allEditorsWithProviders) {
      if (fileEditor is TextEditor) {
        return fileEditor.editor
      }
    }
    return null
  }

  private fun focusRequest(descriptor: FileEditorNavigatable, focusEditor: Boolean): EditorOpenRequest {
    return EditorOpenRequest(descriptor.file, if (focusEditor) EditorTabActivation.FOCUS else EditorTabActivation.SELECT)
  }

  private fun doOpenFile(descriptor: FileEditorNavigatable, request: EditorOpenRequest): FileEditorComposite {
    val hostDescriptor = runReadActionBlocking { normalizeFileEditorDescriptor(descriptor) }
    val composite = openFileImpl3(hostDescriptor, request)
    for ((fileEditor, provider) in composite.allEditorsWithProviders) {
      if (fileEditor is NavigatableFileEditor && hostDescriptor.file == fileEditor.file) {
        if (fileEditor.canNavigateTo(hostDescriptor)) {
          setSelectedEditor(file = hostDescriptor.file, fileEditorProviderId = provider.editorTypeId)
          fileEditor.navigateTo(hostDescriptor)
        }
        break
      }
    }
    return composite
  }

  private fun doOpenTextEditor(descriptor: FileEditorNavigatable): Editor {
    val file = descriptor.file
    virtualFileToEditor.get(file)?.let { return it }
    val document = BinaryFileTypeDecompilers.getInstance().allowDecompilerSlowOperation { FileDocumentManager.getInstance().getDocument(file)!! }
    val editorFactory = EditorFactory.getInstance()
    val editor = editorFactory.createEditor(document, project)
    try {
      val highlighter = HighlighterFactory.createHighlighter(project, file)
      val language = TextEditorImpl.getDocumentLanguage(editor)
      editor.settings.setLanguageSupplier { language }
      val editorEx = editor as EditorEx
      editorEx.highlighter = highlighter
      editorEx.setFile(file)
    }
    catch (e: Throwable) {
      editorFactory.releaseEditor(editor)
      throw e
    }
    return editor
  }

  @Suppress("OVERRIDE_DEPRECATION")
  override fun openFileEditor(descriptor: FileEditorNavigatable, focusEditor: Boolean): List<FileEditor> {
    return doOpenFile(descriptor, focusRequest(descriptor, focusEditor)).allEditors
  }

  override val preferredFocusedComponent: JComponent?
    get() = null

  override fun getEditorsWithProviders(file: VirtualFile): Pair<Array<FileEditor>, Array<FileEditorProvider>> {
    return retrofitEditorComposite(getComposite(file))
  }

  override fun getComposite(file: VirtualFile): FileEditorComposite? {
    if (!isCurrentlyUnderLocalId) {
      return clientFileEditorManager?.getComposite(file)
    }

    return testEditorSplitter.getEditorAndProvider(hostFile(file))?.let {
      TestEditorComposite(it.first, it.second)
    }
  }

  /**
   * Returns the host file for a [VirtualFileWindow], as [FileEditorManagerImpl.getComposite] does.
   * The open methods open the host file, so the lookup methods must find it for a window file too.
   */
  private fun hostFile(file: VirtualFile): VirtualFile = if (file is VirtualFileWindow) file.delegate else file

  override val windowSplitCount: Int
    get() = 0

  override fun hasSplitOrUndockedWindows(): Boolean = false

  override val splitters: EditorsSplitters
    get() = throw IncorrectOperationException()

  override fun setSelectedEditor(file: VirtualFile, fileEditorProviderId: String) {
    if (!isCurrentlyUnderLocalId) {
      clientFileEditorManager?.setSelectedEditor(file, fileEditorProviderId)
      return
    }

    if (virtualFileToEditor.containsKey(file)) {
      modifyTabWell {
        activeFile = file
        testEditorSplitter.focusedFile = file
      }
    }
  }
}

private data class TestEditorComposite(val editor: FileEditor, val provider: FileEditorProvider) : FileEditorComposite {
  override val allEditors: List<FileEditor>
    get() = listOf(editor)
  override val allProviders: List<FileEditorProvider>
    get() = listOf(provider)
  override val isPreview: Boolean
    get() = false
}
