// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor

import com.intellij.codeWithMe.ClientId
import com.intellij.ide.DataManager
import com.intellij.ide.IdeBundle
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.application.readAction
import com.intellij.openapi.components.serviceAsync
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.diagnostic.debug
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.fileEditor.ex.resolveOpenMode
import com.intellij.openapi.fileEditor.impl.EditorOpenTracker
import com.intellij.openapi.fileEditor.impl.FileEditorManagerImpl
import com.intellij.openapi.fileEditor.impl.launchEditorOpenFuture
import com.intellij.openapi.fileTypes.BinaryFileTypeDecompilers
import com.intellij.openapi.fileTypes.FileType
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.fileTypes.INativeFileType
import com.intellij.openapi.fileTypes.UnknownFileType
import com.intellij.openapi.fileTypes.ex.FileTypeChooser
import com.intellij.openapi.util.registry.Registry
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.wm.IdeFocusManager
import com.intellij.platform.ide.navigation.AsyncNavigatable
import com.intellij.platform.ide.navigation.NavigationOptions
import com.intellij.platform.ide.navigation.RequestedEditor
import com.intellij.platform.ide.progress.runWithModalProgressBlocking
import com.intellij.platform.ide.progress.withBackgroundProgress
import com.intellij.util.concurrency.annotations.RequiresEdt
import com.intellij.util.ui.EDT
import fleet.util.runIf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.ApiStatus.Internal
import java.util.concurrent.CompletableFuture

@Internal
open class FileNavigatorImpl : FileNavigator {
  open override fun canNavigateToSource(descriptor: OpenFileDescriptor): Boolean {
    val file = descriptor.file
    if (file.isValid) {
      return FileEditorManager.getInstance(descriptor.project).canOpenFile(file) || file.fileType is INativeFileType
    }
    else {
      return false
    }
  }

  override fun navigate(descriptor: OpenFileDescriptor, requestFocus: Boolean) {
    check(canNavigate(descriptor)) { "target not valid" }
    if (!descriptor.file.isDirectory && navigateInEditorOrNativeApp(descriptor, requestFocus, contextNavigationEditor())) {
      return
    }
    else {
      ProjectFileNavigatorImpl.getInstance(descriptor.project).scheduleNavigateInProjectView(descriptor.file, requestFocus)
    }
  }

  override fun requestNavigate(descriptor: OpenFileDescriptor, requestFocus: Boolean): CompletableFuture<Void?> {
    val editor = callerNavigationEditor()
    return launchTrackedNavigation(descriptor) {
      navigate(descriptor, requestFocus, editor)
    }
  }

  override fun requestDescriptorNavigation(descriptor: OpenFileDescriptor, requestFocus: Boolean): CompletableFuture<Void?> {
    // the same editor as in `requestNavigate`: the one of the caller, or the choice of the platform
    val editor = callerNavigationEditor()
    val options = NavigationOptions.defaultOptions()
      .requestFocus(requestFocus)
      .requestedEditor(if (editor == null) RequestedEditor.None else RequestedEditor.Specific(editor))
    return launchTrackedNavigation(descriptor) {
      navigateDescriptor(descriptor, options)
    }
  }

  private fun callerNavigationEditor(): Editor? {
    return runIf(EDT.isCurrentThreadEdt()) {
      contextNavigationEditor()
    }
  }

  private fun launchTrackedNavigation(descriptor: OpenFileDescriptor, navigation: suspend () -> Unit): CompletableFuture<Void?> {
    val project = descriptor.project
    if (project.isDisposed) {
      // the request of a closed project gives a canceled future
      return submitEditorRequest(project) { null }
    }
    // tracker registers the request, so the pending editor open also taken into account
    // the navigation starts in background and goes to the EDT only for the steps that need it
    val context = Dispatchers.Default + ModalityState.defaultModalityState().asContextElement() + ClientId.coroutineContext()
    return EditorOpenTracker.getInstance(project).launchEditorOpenFuture(context) {
      navigation()
      null
    }
  }

  @ApiStatus.Experimental
  open override suspend fun navigate(descriptor: OpenFileDescriptor, requestFocus: Boolean, requestedEditor: Editor?) {
    check(canNavigate(descriptor)) {
      "target not valid"
    }
    if (!descriptor.file.isDirectory && navigateInEditorOrNativeAppAsync(descriptor, requestFocus, requestedEditor)) {
      return
    }
    descriptor.project.serviceAsync<ProjectFileNavigatorImpl>().scheduleNavigateInProjectView(descriptor.file, requestFocus)
  }

  private fun navigateInEditorOrNativeApp(descriptor: OpenFileDescriptor, requestFocus: Boolean, requestedEditor: Editor?): Boolean {
    val type = FileTypeManager.getInstance().getKnownFileTypeOrAssociate(descriptor.file, descriptor.project)
    if (type == null || !descriptor.file.isValid) {
      return false
    }

    return if (type is INativeFileType) {
      type.openFileInAssociatedApplication(descriptor.project, descriptor.file)
    }
    else {
      navigateInEditor(descriptor, requestFocus, requestedEditor)
    }
  }

  /**
   * The same as [navigateInEditorOrNativeApp], but it does not wait for the editors on the EDT.
   */
  private suspend fun navigateInEditorOrNativeAppAsync(
    descriptor: OpenFileDescriptor,
    requestFocus: Boolean,
    requestedEditor: Editor?,
  ): Boolean {
    val file = descriptor.file
    val project = descriptor.project
    // only the EDT can ask the user to associate a type with a file of an unknown type
    val type = file.knownFileType() ?: withContext(Dispatchers.EDT) {
      FileTypeChooser.getKnownFileTypeOrAssociate(file.name)
    }
    if (type == null || !file.isValid) {
      return false
    }

    return if (type is INativeFileType) {
      withContext(Dispatchers.EDT) {
        type.openFileInAssociatedApplication(project, file)
      }
    }
    else {
      navigateInEditorAsync(descriptor, requestFocus, requestedEditor)
    }
  }

  open override fun navigateInEditor(descriptor: OpenFileDescriptor, requestFocus: Boolean): Boolean {
    return navigateInEditor(descriptor, requestFocus, contextNavigationEditor())
  }

  private fun navigateInEditor(descriptor: OpenFileDescriptor, requestFocus: Boolean, requestedEditor: Editor?): Boolean {
    return navigateInRequestedEditor(descriptor, requestedEditor, requestFocus) || navigateInAnyFileEditor(descriptor, requestFocus)
  }

  private fun navigateInRequestedEditor(descriptor: OpenFileDescriptor, requestedEditor: Editor?, requestFocus: Boolean = false): Boolean {
    if (requestedEditor == null) {
      return false
    }
    return navigateInEditorIfShowsFile(descriptor, requestedEditor, FileDocumentManager.getInstance(), requestFocus)
  }

  private suspend fun navigateInEditorAsync(descriptor: OpenFileDescriptor, requestFocus: Boolean, requestedEditor: Editor?): Boolean {
    val manager = FileEditorManager.getInstance(descriptor.project)
    if (manager !is FileEditorManagerImpl) {
      // Another manager, such as the one of a light test, keeps its blocking open.
      // That open ignores a flag of the descriptor that the manager does not support.
      return withContext(Dispatchers.EDT) {
        navigateInEditor(descriptor, requestFocus, requestedEditor)
      }
    }

    val documentManager = serviceAsync<FileDocumentManager>()
    val request = withContext(Dispatchers.EDT) {
      if (requestedEditor != null && navigateInEditorIfShowsFile(descriptor, requestedEditor, documentManager, requestFocus)) {
        return@withContext null
      }
      resolveOpenMode(FileEditorOpenRequest.fromDescriptor(descriptor).withRequestFocus(requestFocus))
    }
    if (request == null) {
      return true
    }

    val file = descriptor.file
    val shouldDecompile = readAction {
      shouldDecompile(descriptor) && documentManager.getCachedDocument(file) == null
    }

    if (shouldDecompile) {
      decompileInBackground(descriptor, documentManager)
    }
    val composite = manager.openEditor(descriptor, request)
    return withContext(Dispatchers.EDT) {
      unfoldCurrentLine(manager, composite.allEditors)
    }
  }

  suspend fun navigateInRequestedEditorAsync(
    descriptor: OpenFileDescriptor,
    editor: Editor,
    requestFocus: Boolean = false,
  ): Boolean {
    if (editor.isDisposed) {
      // the editor may be closed while the navigation is being prepared; fall back to opening the file
      LOG.debug { "Disposed editor requested for navigation to ${descriptor.file}" }
      return false
    }

    val fileDocumentManager = serviceAsync<FileDocumentManager>()
    return withContext(Dispatchers.EDT) {
      navigateInEditorIfShowsFile(descriptor, editor, fileDocumentManager, requestFocus)
    }
  }

  @RequiresEdt
  private fun navigateInEditorIfShowsFile(
    descriptor: OpenFileDescriptor,
    editor: Editor,
    fileDocumentManager: FileDocumentManager,
    requestFocus: Boolean = false,
  ): Boolean {
    if (editor.isDisposed || fileDocumentManager.getFile(editor.document) != descriptor.file) {
      return false
    }
    navigateInEditorAndMaybeFocus(descriptor, editor, requestFocus)
    return true
  }

  companion object {
    private val LOG: Logger = logger<FileNavigatorImpl>()
  }
}

/**
 * Navigates the way [descriptor] itself navigates. Only this function chooses between the three kinds of a descriptor:
 * - an [AsyncNavigatable] navigates in its `navigateAsync`;
 * - a descriptor that keeps the base `navigate` navigates in the suspending `navigate` of this navigator;
 * - any other subclass navigates in its blocking `navigate` on the EDT.
 */
@Internal
suspend fun FileNavigator.navigateDescriptor(descriptor: OpenFileDescriptor, options: NavigationOptions) {
  options as NavigationOptions.Impl
  when {
    descriptor is AsyncNavigatable -> {
      descriptor.navigateAsync(options)
    }
    descriptor.keepsBaseNavigation() -> {
      val editor = when (val requestedEditor = options.requestedEditor) {
        is RequestedEditor.Specific -> requestedEditor.editor
        RequestedEditor.Unspecified -> withContext(Dispatchers.EDT) {
          contextNavigationEditor()
        }
        RequestedEditor.None -> null
      }
      navigate(descriptor, options.requestFocus, editor)
    }
    else -> {
      withContext(Dispatchers.EDT) {
        descriptor.navigate(options.requestFocus)
      }
    }
  }
}

/**
 * @return the type of the file, or `null` for a directory and for a file whose type stays unknown: asking the user to associate
 * a type with it is only possible on the EDT
 */
@Internal
suspend fun VirtualFile.knownFileType(): FileType? {
  if (isDirectory) {
    return null
  }
  return readAction { fileType.takeIf { it != UnknownFileType.INSTANCE } }
}

/**
 * @return the editor in which the current data context asks to navigate, see [OpenFileDescriptor.NAVIGATE_IN_EDITOR],
 * or `null` when the context has none or the caller suppresses it
 * @see editorSuppressionCoroutineContext
 */
@Internal
@RequiresEdt
fun contextNavigationEditor(): Editor? {
  if (isContextEditorSuppressed) {
    return null
  }
  @Suppress("DEPRECATION")
  val dataContext = DataManager.getInstance().dataContext
  val e = OpenFileDescriptor.NAVIGATE_IN_EDITOR.getData(dataContext) ?: return null
  if (e.isDisposed) {
    // a disposed editor in the current data context means the context itself is stale
    logger<FileNavigatorImpl>().error("Disposed editor returned for NAVIGATE_IN_EDITOR from $dataContext")
    return null
  }
  return e
}

@RequiresEdt
private fun navigateInEditorAndMaybeFocus(descriptor: OpenFileDescriptor, editor: Editor, requestFocus: Boolean) {
  OpenFileDescriptor.navigateInEditor(descriptor, editor)
  if (requestFocus) {
    IdeFocusManager.getGlobalInstance().requestFocusInProject(editor.contentComponent, descriptor.project)
  }
}

@RequiresEdt
private fun navigateInAnyFileEditor(descriptor: OpenFileDescriptor, focusEditor: Boolean): Boolean {
  val fileEditorManager = FileEditorManager.getInstance(descriptor.project)
  if (shouldDecompile(descriptor)) {
    runWithModalProgressBlocking(descriptor.project, IdeBundle.message("progress.title.preparing.navigation")) {
      readAction {
        FileDocumentManager.getInstance().getDocument(descriptor.file) //force decompilation
      }
    }
  }
  val editors = fileEditorManager.openFileEditor(descriptor, focusEditor)
  return unfoldCurrentLine(fileEditorManager, editors)
}

/**
 * Loads the document of a file with a decompiler, under a background progress.
 */
private suspend fun decompileInBackground(descriptor: OpenFileDescriptor, documentManager: FileDocumentManager) {
  withBackgroundProgress(descriptor.project, IdeBundle.message("progress.title.preparing.navigation.background")) {
    readAction { documentManager.getDocument(descriptor.file) }
  }
}

private fun shouldDecompile(descriptor: OpenFileDescriptor): Boolean =
  Registry.`is`("hyperlink.ide.decompiler.open.file") && BinaryFileTypeDecompilers.getInstance().hasDecompiler(descriptor.file)

@RequiresEdt
private fun unfoldCurrentLine(fileEditorManager: FileEditorManager, editors: List<FileEditor>): Boolean {
  for (editor in editors) {
    // the suspending navigation gets here in a later EDT event, and the tab can be closed by then
    if (editor is TextEditor && !editor.editor.isDisposed) {
      fileEditorManager.runWhenLoaded(editor.editor) { OpenFileDescriptor.unfoldCurrentLine(editor.editor) }
    }
  }
  return editors.isNotEmpty()
}
