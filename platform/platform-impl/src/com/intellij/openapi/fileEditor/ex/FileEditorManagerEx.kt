// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.ex

import com.intellij.codeWithMe.ClientId
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.components.serviceAsync
import com.intellij.openapi.components.serviceIfCreated
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.fileEditor.FileEditorOpenMode
import com.intellij.openapi.fileEditor.FileEditorOpenRequest
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileEditor.FileEditorComposite
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileEditorNavigatable
import com.intellij.openapi.fileEditor.FileEditorProvider
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.fileEditor.impl.EditorComposite
import com.intellij.openapi.fileEditor.impl.EditorOpenTracker
import com.intellij.openapi.fileEditor.impl.EditorWindow
import com.intellij.openapi.fileEditor.impl.EditorsSplitters
import com.intellij.openapi.fileEditor.impl.launchEditorOpenFuture
import com.intellij.openapi.fileEditor.impl.selectPreferredTextEditor
import com.intellij.openapi.fileEditor.impl.text.AsyncEditorLoader
import com.intellij.openapi.fileEditor.impl.text.AsyncEditorLoader.Companion.performWhenLoaded
import com.intellij.openapi.fileEditor.workspace.EditorClosePurpose
import com.intellij.openapi.fileEditor.workspace.EditorOpenRequest
import com.intellij.openapi.fileEditor.workspace.EditorTabActivation
import com.intellij.openapi.fileEditor.workspace.ProjectFileEditorManager
import com.intellij.openapi.fileEditor.workspace.inputEventTabPlace
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Pair
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.docking.DockContainer
import com.intellij.util.concurrency.annotations.RequiresEdt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.CompletableFuture
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.ApiStatus.Internal
import java.awt.Component
import javax.swing.JComponent

@Suppress("OVERRIDE_DEPRECATION", "DEPRECATION")
abstract class FileEditorManagerEx : FileEditorManager(), ProjectFileEditorManager {
  companion object {
    @JvmStatic
    fun getInstanceEx(project: Project): FileEditorManagerEx = getInstance(project) as FileEditorManagerEx

    suspend fun getInstanceExAsync(project: Project): FileEditorManagerEx = project.serviceAsync<FileEditorManager>() as FileEditorManagerEx

    fun getInstanceExIfCreated(project: Project): FileEditorManagerEx? {
      return project.serviceIfCreated<FileEditorManager>() as FileEditorManagerEx?
    }
  }

  @Deprecated(
    "The tab UI is a workspace service. Use WorkspaceFileEditorManager.dockContainer.",
    ReplaceWith("WorkspaceFileEditorManager.getInstance(project).dockContainer", "com.intellij.openapi.fileEditor.workspace.WorkspaceFileEditorManager"),
  )
  open val dockContainer: DockContainer?
    get() = null

  /**
   * @return `JComponent` which represent the place where all editors are located
   */
  @Deprecated(
    "The tab UI is a workspace service. Use WorkspaceFileEditorManager.mainSplitters. It answers null when the tree has no main splitters yet.",
    ReplaceWith("WorkspaceFileEditorManager.getInstance(project).mainSplitters", "com.intellij.openapi.fileEditor.workspace.WorkspaceFileEditorManager"),
  )
  abstract val component: JComponent?

  /**
   * @return preferred focused component inside myEditor tabbed container.
   * This method does similar things like [FileEditor.getPreferredFocusedComponent]
   * but it also tracks (and remember) focus movement inside tabbed container.
   *
   * @see EditorComposite.preferredFocusedComponent
   */
  abstract val preferredFocusedComponent: JComponent?

  abstract fun getEditorsWithProviders(file: VirtualFile): Pair<Array<FileEditor>, Array<FileEditorProvider>>

  /**
   * Synchronous version of [.getActiveWindow]. Will return `null` if invoked not from EDT.
   * @return current window in splitters
   */
  @Deprecated(
    "The tab UI is a workspace service. Use WorkspaceFileEditorManager.currentWindow to read the window. To set it, call EditorWindow.setAsCurrentWindow(true).",
    ReplaceWith("WorkspaceFileEditorManager.getInstance(project).currentWindow", "com.intellij.openapi.fileEditor.workspace.WorkspaceFileEditorManager"),
  )
  abstract var currentWindow: EditorWindow?

  /**
   * Asynchronous version of [.getCurrentWindow]. Execution happens after focus settles down. Can be invoked on any thread.
   */
  @Deprecated("The tab UI is a workspace service. Use WorkspaceFileEditorManager.currentWindow in the EDT. It does not wait until the focus settles down.")
  abstract val activeWindow: CompletableFuture<EditorWindow?>

  /**
   * Close editors for the file opened in a particular window.
   * @param file file to be closed. Cannot be null.
   */
  @RequiresEdt
  open fun closeFile(file: VirtualFile, window: EditorWindow) {
    window.closeTabs(listOf(window.getComposite(project, file) ?: return), EditorClosePurpose.PROGRAM)
  }

  /**
   * Close editors for the file opened in a particular window.
   * This method runs some checks before closing the window.
   * E.g., confirmation dialog that can prevent the window from closing
   * @param file file to be closed. Cannot be null.
   * @return true if the window was closed; false otherwise
   */
  @RequiresEdt
  open fun closeFileWithChecks(file: VirtualFile, window: EditorWindow): Boolean {
    return window.closeTabs(listOf(window.getComposite(project, file) ?: return false), EditorClosePurpose.USER)
  }

  @Deprecated(
    "The tab UI is a workspace service. Use WorkspaceFileEditorManager.currentWindow and EditorWindow.unsplitAll().",
    ReplaceWith("WorkspaceFileEditorManager.getInstance(project).currentWindow?.unsplitAll()", "com.intellij.openapi.fileEditor.workspace.WorkspaceFileEditorManager"),
  )
  abstract fun unsplitAllWindow()

  @Deprecated(
    "The tab UI is a workspace service. Use WorkspaceFileEditorManager.currentWindow and EditorsSplitters.splitCount. It counts the splitters of the current window.",
    ReplaceWith("WorkspaceFileEditorManager.getInstance(project).currentWindow?.owner?.splitCount ?: 0", "com.intellij.openapi.fileEditor.workspace.WorkspaceFileEditorManager"),
  )
  abstract val windowSplitCount: Int

  @Deprecated(
    "The tab UI is a workspace service. Use WorkspaceFileEditorManager.hasSplitOrUndockedWindows().",
    ReplaceWith("WorkspaceFileEditorManager.getInstance(project).hasSplitOrUndockedWindows()", "com.intellij.openapi.fileEditor.workspace.WorkspaceFileEditorManager"),
  )
  abstract fun hasSplitOrUndockedWindows(): Boolean

  @Deprecated(
    "The tab UI is a workspace service. Use WorkspaceFileEditorManager.windows.",
    ReplaceWith("WorkspaceFileEditorManager.getInstance(project).windows", "com.intellij.openapi.fileEditor.workspace.WorkspaceFileEditorManager"),
  )
  abstract val windows: Array<EditorWindow>

  /**
   * @return arrays of all files (including `file` itself) that belong to the same tabbed container.
   * The method returns an empty array if `file` is not open. The returned files have the same order as they have in the tabbed container.
   */
  abstract fun getSiblings(file: VirtualFile): Collection<VirtualFile>

  @Deprecated(
    "The tab UI is a workspace service. Use WorkspaceFileEditorManager.currentWindow and EditorWindow.split().",
    ReplaceWith("(window ?: WorkspaceFileEditorManager.getInstance(project).currentWindow)?.split(orientation, true, null, false)", "com.intellij.openapi.fileEditor.workspace.WorkspaceFileEditorManager"),
  )
  abstract fun createSplitter(orientation: Int, window: EditorWindow?)

  @Deprecated(
    "The tab UI is a workspace service. Use WorkspaceFileEditorManager.currentWindow and EditorWindow.changeOrientation().",
    ReplaceWith("WorkspaceFileEditorManager.getInstance(project).currentWindow?.changeOrientation()", "com.intellij.openapi.fileEditor.workspace.WorkspaceFileEditorManager"),
  )
  abstract fun changeSplitterOrientation()

  @Deprecated(
    "The tab UI is a workspace service. Use WorkspaceFileEditorManager.currentWindow and EditorWindow.inSplitter().",
    ReplaceWith("WorkspaceFileEditorManager.getInstance(project).currentWindow?.inSplitter() == true", "com.intellij.openapi.fileEditor.workspace.WorkspaceFileEditorManager"),
  )
  abstract val isInSplitter: Boolean

  abstract fun hasOpenedFile(): Boolean

  override fun canOpenFile(file: VirtualFile): Boolean {
    return FileEditorProviderManager.getInstance().getProviderList(project, file).isNotEmpty()
  }

  @Internal
  open suspend fun canOpenFileAsync(file: VirtualFile): Boolean {
    return serviceAsync<FileEditorProviderManager>().getProvidersAsync(project, file).isNotEmpty()
  }

  final override fun getSelectedEditor(file: VirtualFile): FileEditor? = getSelectedEditorWithProvider(file)?.fileEditor

  abstract fun getSelectedEditorWithProvider(file: VirtualFile): FileEditorWithProvider?

  /**
   * Closes all files in the active splitter (window).
   * @see com.intellij.ui.docking.DockManager.getContainers
   * @see com.intellij.ui.docking.DockContainer.closeAll
   */
  abstract fun closeAllFiles()

  /**
   * Closes all editors in all windows.
   */
  open fun closeOpenedEditors() {
    closeAllFiles()
  }

  /** A manager with no [EditorComposite] gives an empty list. */
  @get:Internal
  override val openComposites: List<EditorComposite>
    get() = emptyList()

  /** A manager with no [EditorComposite] gives an empty list. */
  @Internal
  override fun getAllComposites(file: VirtualFile): List<EditorComposite> = emptyList()

  /** A manager with no [EditorComposite] gives `null`. */
  @Internal
  override fun getComposite(editor: FileEditor): EditorComposite? = null

  @Deprecated("The tab UI is a workspace service. Use the owner of WorkspaceFileEditorManager.currentWindow for the active splitters, or WorkspaceFileEditorManager.mainSplitters.")
  abstract val splitters: EditorsSplitters

  @Deprecated(
    "The tab UI is a workspace service. Use WorkspaceFileEditorManager.currentWindow and EditorsSplitters.getAllComposites(). The list is empty when no window is current.",
    ReplaceWith("WorkspaceFileEditorManager.getInstance(project).currentWindow?.owner?.getAllComposites().orEmpty()", "com.intellij.openapi.fileEditor.workspace.WorkspaceFileEditorManager"),
  )
  @get:RequiresEdt(generateAssertion = false /* IJPL-115548 */)
  open val activeSplittersComposites: List<EditorComposite>
    get() = splitters.getAllComposites()

  override fun openFile(file: VirtualFile, focusEditor: Boolean): Array<FileEditor> {
    return openBlocking(inputEventRequest(file, focusEditor)).allEditors.toTypedArray()
  }

  /** The request of an old blocking open of [file]: the current input event names the place. */
  private fun inputEventRequest(file: VirtualFile, focusEditor: Boolean, reuseOpen: Boolean = false): EditorOpenRequest {
    return EditorOpenRequest(
      file = file,
      activation = if (focusEditor) EditorTabActivation.FOCUS else EditorTabActivation.SELECT,
      place = inputEventTabPlace(),
      reuseOpen = reuseOpen,
    )
  }

  /**
   * Submits an open request without waiting and without requesting focus.
   */
  @ApiStatus.Experimental
  final override fun requestOpenFile(file: VirtualFile): CompletableFuture<FileEditorComposite> {
    return requestOpenFile(file, FileEditorOpenRequest.defaults())
  }

  @ApiStatus.Experimental
  override fun requestOpenFile(file: VirtualFile, request: FileEditorOpenRequest): CompletableFuture<FileEditorComposite> =
    requestOpen(resolveOpenMode(request).toEditorOpenRequest(file))

  /**
   * Opens in [window] ignoring the input event.
   * The request must use [FileEditorOpenMode.MANAGED] or [FileEditorOpenMode.DEFAULT].
   * A disposed window uses the normal window selection.
   * Remote Development managers ignore the local window placement.
   */
  @Deprecated("Use ProjectFileEditorManager.open(request.toEditorOpenRequest(file, window.tabPlace())) in a coroutine.")
  @ApiStatus.Experimental
  fun requestOpenFileInWindow(file: VirtualFile, window: EditorWindow, request: FileEditorOpenRequest): CompletableFuture<FileEditorComposite> {
    require(request.openMode == FileEditorOpenMode.MANAGED || request.openMode == FileEditorOpenMode.DEFAULT) {
      "An explicit window requires MANAGED or DEFAULT placement"
    }
    require(window.manager === this) { "The window belongs to another editor manager" }
    return requestOpen(request.toEditorOpenRequest(file, window.tabPlace()))
  }

  /**
   * Opens in [window] and waits for the composite. The request must use [FileEditorOpenMode.MANAGED] or [FileEditorOpenMode.DEFAULT].
   * A disposed window uses the normal window selection. Remote Development managers ignore the local window placement.
   */
  @Deprecated(
    "Use ProjectFileEditorManager.open(request.toEditorOpenRequest(file, window.tabPlace())).",
    ReplaceWith(
      "open(request.toEditorOpenRequest(file, window.tabPlace()))",
      "com.intellij.openapi.fileEditor.workspace.ProjectFileEditorManager",
      "com.intellij.openapi.fileEditor.ex.toEditorOpenRequest",
    ),
  )
  @ApiStatus.Experimental
  suspend fun openFileInWindow(file: VirtualFile, window: EditorWindow, request: FileEditorOpenRequest): FileEditorComposite {
    require(request.openMode == FileEditorOpenMode.MANAGED || request.openMode == FileEditorOpenMode.DEFAULT) {
      "An explicit window requires MANAGED or DEFAULT placement"
    }
    require(window.manager === this) { "The window belongs to another editor manager" }
    return open(request.toEditorOpenRequest(file, window.tabPlace()))
  }

  @ApiStatus.Experimental
  override suspend fun openFile(file: VirtualFile, request: FileEditorOpenRequest): FileEditorComposite =
    open(request.toEditorOpenRequest(file))

  @ApiStatus.Experimental
  override suspend fun openTextEditor(descriptor: OpenFileDescriptor, request: FileEditorOpenRequest): Editor? {
    val composite = openEditor(descriptor, request)
    return withContext(Dispatchers.EDT) {
      selectPreferredTextEditor(composite, null)?.editor
    }
  }

  private fun requestOpen(request: EditorOpenRequest): CompletableFuture<FileEditorComposite> {
    return EditorOpenTracker.getInstance(project).launchEditorOpenFuture(submitContext()) {
      val composite = withContext(Dispatchers.EDT) {
        openBlocking(request.copy(waitForAvailability = false))
      }
      if (composite is EditorComposite) {
        composite.waitForAvailable()
        // the empty composite closes itself
        if (composite.providerSequence.any()) composite else FileEditorComposite.EMPTY
      }
      else {
        composite
      }
    }
  }

  @ApiStatus.Experimental
  override fun requestOpenEditor(descriptor: FileEditorNavigatable, request: FileEditorOpenRequest): CompletableFuture<FileEditorComposite> {
    val resolvedRequest = resolveOpenMode(request)
    return EditorOpenTracker.getInstance(project).launchEditorOpenFuture(submitContext()) {
      openEditor(descriptor, resolvedRequest)
    }
  }

  @ApiStatus.Experimental
  override fun requestOpenTextEditor(descriptor: OpenFileDescriptor, request: FileEditorOpenRequest): CompletableFuture<Editor?> {
    val resolvedRequest = resolveOpenMode(request)
    return EditorOpenTracker.getInstance(project).launchEditorOpenFuture(submitContext()) {
      openTextEditor(descriptor, resolvedRequest)
    }
  }

  private fun submitContext() = ModalityState.defaultModalityState().asContextElement() + ClientId.coroutineContext()

  /**
   * Opens the file, waits for the composite, and navigates the first editor that accepts the descriptor.
   * NB: the returned composite is available, but a text editor inside it may still be loading.
   *
   * For external plugins use [openEditor] or [openTextEditor].
   */
  @Internal
  open suspend fun openInEditor(
    descriptor: FileEditorNavigatable,
    focusEditor: Boolean,
    openMode: FileEditorOpenMode = FileEditorOpenMode.DEFAULT,
  ): FileEditorComposite {
    return openEditor(descriptor, FileEditorOpenRequest.fromDescriptor(descriptor)
      .withRequestFocus(focusEditor).withOpenMode(openMode))
  }

  /**
   * Legacy synchronous API.
   * Prefer [requestOpenFile] if editor instances are not needed immediately,
   * or [openFile] from coroutine code.
   */
  final override fun openFile(file: VirtualFile): List<FileEditor> {
    return openBlocking(inputEventRequest(file, focusEditor = false)).allEditors
  }

  final override fun openFile(file: VirtualFile, focusEditor: Boolean, searchForOpen: Boolean): Array<FileEditor> {
    return openBlocking(
      inputEventRequest(
        file, focusEditor, reuseOpen = searchForOpen
      )
    ).allEditors.toTypedArray()
  }

  @Deprecated(message = "Use openBlocking()", ReplaceWith("openBlocking(request)"), level = DeprecationLevel.ERROR)
  fun openFileWithProviders(file: VirtualFile,
                            focusEditor: Boolean,
                            searchForSplitter: Boolean): Pair<Array<FileEditor>, Array<FileEditorProvider>> {
    return openBlocking(
      inputEventRequest(
        file, focusEditor, reuseOpen = searchForSplitter
      )
    ).retrofit()
  }

  @Deprecated(message = "Use openBlocking()", ReplaceWith("openBlocking(request)"), level = DeprecationLevel.ERROR)
  fun openFileWithProviders(file: VirtualFile,
                            focusEditor: Boolean,
                            window: EditorWindow): Pair<Array<FileEditor>, Array<FileEditorProvider>> {
    return openBlocking(EditorOpenRequest(
      file = file,
      activation = if (focusEditor) EditorTabActivation.FOCUS else EditorTabActivation.SELECT,
      place = window.takeUnless { it.isDisposed }?.tabPlace() ?: inputEventTabPlace(),
    )).retrofit()
  }

  abstract fun isChanged(editor: EditorComposite): Boolean

  @Deprecated(
    "The tab UI is a workspace service. Use EditorsSplitters.getNextWindow of window.owner. It orders the windows of window.owner, not of the active splitters.",
    ReplaceWith("window.owner.getNextWindow(window)"),
  )
  abstract fun getNextWindow(window: EditorWindow): EditorWindow?

  @Deprecated(
    "The tab UI is a workspace service. Use EditorsSplitters.getPrevWindow of window.owner. It orders the windows of window.owner, not of the active splitters.",
    ReplaceWith("window.owner.getPrevWindow(window)"),
  )
  abstract fun getPrevWindow(window: EditorWindow): EditorWindow?

  open fun updateFileName(file: VirtualFile) {}

  open fun refreshIcons() {}

  @Deprecated(
    "The tab UI is a workspace service. Use WorkspaceFileEditorManager.getSplittersFor(component). It answers null when the tree has no main splitters yet.",
    ReplaceWith("WorkspaceFileEditorManager.getInstance(project).getSplittersFor(component)", "com.intellij.openapi.fileEditor.workspace.WorkspaceFileEditorManager"),
  )
  abstract fun getSplittersFor(component: Component): EditorsSplitters?

  abstract fun notifyPublisher(runnable: Runnable)

  override fun runWhenLoaded(editor: Editor, runnable: Runnable) {
    performWhenLoaded(editor, runnable)
  }

  @ApiStatus.Experimental
  final override suspend fun awaitLoaded(editor: Editor) {
    AsyncEditorLoader.awaitLoaded(editor)
  }

  @Internal
  open suspend fun waitForTextEditors() {
  }
}
