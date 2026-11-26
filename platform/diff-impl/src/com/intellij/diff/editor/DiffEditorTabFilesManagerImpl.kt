// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.diff.editor

import com.intellij.codeWithMe.ClientId
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.application.invokeLater
import com.intellij.openapi.fileEditor.ClientFileEditorManager
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileEditorOpenMode
import com.intellij.openapi.fileEditor.FileEditorOpenRequest
import com.intellij.openapi.fileEditor.FileOpenedSyncListener
import com.intellij.openapi.fileEditor.ex.FileEditorWithProvider
import com.intellij.openapi.fileEditor.ex.tabPlace
import com.intellij.openapi.fileEditor.ex.toEditorOpenRequest
import com.intellij.openapi.fileEditor.impl.EditorWindow
import com.intellij.openapi.fileEditor.impl.FileEditorManagerImpl
import com.intellij.openapi.fileEditor.workspace.EditorClosePurpose
import com.intellij.openapi.fileEditor.workspace.EditorCloseRequest
import com.intellij.openapi.fileEditor.workspace.EditorOpenRequest
import com.intellij.openapi.fileEditor.workspace.EditorTabActivation
import com.intellij.openapi.fileEditor.workspace.EditorTabPlace
import com.intellij.openapi.fileEditor.workspace.WorkspaceFileEditorManager
import com.intellij.openapi.fileEditor.workspace.toTabPlace
import com.intellij.openapi.options.advanced.AdvancedSettingsChangeListener
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.util.containers.headTail
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.future.future
import java.util.concurrent.CompletableFuture

internal class DiffEditorTabFilesManagerImpl(
  val project: Project,
  private val coroutineScope: CoroutineScope,
) : DiffEditorTabFilesManager {
  // should be migrated
  override fun showDiffFile(diffFile: VirtualFile, focusEditor: Boolean, openInEditor: Boolean): Array<out FileEditor> {
    val editorManager = FileEditorManager.getInstance(project) as FileEditorManagerImpl
    val openMode = if (openInEditor) FileEditorManagerImpl.OpenMode.DEFAULT else FileEditorManagerImpl.OpenMode.NEW_WINDOW
    val newTab = editorManager.openBlocking(EditorOpenRequest(
      file = diffFile,
      activation = if (focusEditor) EditorTabActivation.FOCUS else EditorTabActivation.SELECT,
      place = openMode.toTabPlace(singleEditor = true),
      reuseOpen = true,
    ))
    return newTab.allEditors.toTypedArray()
  }

  override fun requestShowDiffFile(diffFile: VirtualFile, request: FileEditorOpenRequest): CompletableFuture<List<FileEditor>> {
    val diffRequest = diffFile.resolve(request)
    if (diffRequest.openMode == FileEditorOpenMode.NEW_WINDOW) {
      val context = ModalityState.defaultModalityState().asContextElement() + ClientId.coroutineContext()
      // the start in the call lets the editor manager track the open from the request
      return coroutineScope.future(context, CoroutineStart.UNDISPATCHED) {
        openInWindow(diffFile, diffRequest)
      }
    }

    val composite = FileEditorManager.getInstance(project).requestOpenFile(diffFile, diffRequest)
    val editors = composite.thenApply { it.allEditors }
    // a cancel of a dependent future does not reach its source
    editors.whenComplete { _, _ -> if (editors.isCancelled) composite.cancel(false) }
    return editors
  }

  override suspend fun openDiffFile(diffFile: VirtualFile, request: FileEditorOpenRequest): List<FileEditor> {
    val diffRequest = diffFile.resolve(request)
    if (diffRequest.openMode == FileEditorOpenMode.NEW_WINDOW) {
      return openInWindow(diffFile, diffRequest)
    }
    return FileEditorManager.getInstanceAsync(project).openFile(diffFile, diffRequest).allEditors
  }

  /** Gives the request an explicit place, and makes it reuse the open tab of the diff. */
  private fun VirtualFile.resolve(request: FileEditorOpenRequest): FileEditorOpenRequest {
    if (request.openMode != FileEditorOpenMode.MANAGED) {
      if (request.openMode == FileEditorOpenMode.NEW_WINDOW) {
        // the window of an explicit request survives the diff-in-editor setting
        DiffEditorTabFilesUtil.setForceOpeningsInNewWindow(this, true)
      }
      return request.withReuseOpen(true)
    }
    DiffEditorTabFilesUtil.setForceOpeningsInNewWindow(this, null)
    val openMode = if (DiffEditorTabFilesUtil.isDiffInEditor) FileEditorOpenMode.DEFAULT else FileEditorOpenMode.NEW_WINDOW
    return request.withOpenMode(openMode).withReuseOpen(true)
  }

  private suspend fun openInWindow(diffFile: VirtualFile, request: FileEditorOpenRequest): List<FileEditor> {
    val editorManager = FileEditorManager.getInstanceAsync(project) as FileEditorManagerImpl
    val requestPlace = request.tabPlace()
    val place = if (requestPlace is EditorTabPlace.NewWindow) EditorTabPlace.NewWindow(singleEditor = true) else requestPlace
    return editorManager.open(request.toEditorOpenRequest(diffFile, place)).allEditors
  }

  override fun isDiffOpenedInWindow(file: VirtualFile): Boolean {
    if (file !is DiffContentVirtualFile) return false

    val editorManager = FileEditorManager.getInstance(project)
    if (editorManager !is FileEditorManagerImpl) return false

    val composite = editorManager.getAllComposites(file).firstOrNull() ?: return false
    val window = WorkspaceFileEditorManager.getInstance(project).windowOf(composite) ?: return false
    return isSingletonEditorInWindow(window)
  }
}

@Suppress("RemoveRedundantQualifierName")
internal abstract class MoveDiffEditorAction(private val openInNewWindow: Boolean) : DumbAwareAction() {
  override fun getActionUpdateThread(): ActionUpdateThread {
    return ActionUpdateThread.BGT
  }

  override fun update(e: AnActionEvent) {
    val editorWindow = e.getData(EditorWindow.DATA_KEY)
    val fileEditor = editorWindow?.selectedComposite?.selectedEditor
    if (fileEditor == null || !IS_DIFF_FILE_EDITOR.isIn(fileEditor) || DiffEditorTabFilesUtil.isForceOpeningsInNewWindow(fileEditor.file)) {
      e.presentation.isEnabledAndVisible = false
      return
    }

    val isInWindow = isSingletonEditorInWindow(editorWindow)
    e.presentation.isEnabledAndVisible = isInWindow != openInNewWindow
  }

  override fun actionPerformed(e: AnActionEvent) {
    DiffEditorTabFilesUtil.isDiffInEditor = !openInNewWindow
  }

  internal class ToEditor : MoveDiffEditorAction(false)
  internal class ToWindow : MoveDiffEditorAction(true)
}

internal class EditorTabDiffPreviewAdvancedSettingsListener : AdvancedSettingsChangeListener {
  override fun advancedSettingChanged(id: String, oldValue: Any, newValue: Any) {
    if (id == DiffEditorTabFilesUtil.SHOW_DIFF_IN_EDITOR_SETTING) {
      for (project in ProjectManager.getInstance().openProjects) {
        reopenDiffEditorsForFiles(project)
      }
    }
  }

  companion object {
    /**
     * Unlike [com.intellij.diff.editor.DiffEditorViewerFileEditor.reloadDiffEditorsForFiles], should not try to reopen tabs in-place.
     *
     * The setting changes on the host, but a diff can be open in a client (split mode). The host has no
     * floating window for a client diff, so it can not test the current placement here. Every open diff is
     * reopened in the client that owns it. The reopen reads the host setting as the source of truth.
     */
    private fun reopenDiffEditorsForFiles(project: Project) {
      val editorManager = FileEditorManager.getInstance(project) as? FileEditorManagerImpl ?: return
      val diffEditorManager = DiffEditorTabFilesManager.getInstance(project)

      val filesByClient = editorManager.allEditors
        .mapNotNull { editor -> editor.file?.let { ClientFileEditorManager.getClientId(editor) to it } }
        .filter { (_, file) -> file is DiffContentVirtualFile && !DiffEditorTabFilesUtil.isForceOpeningsInNewWindow(file) }
        .groupBy({ it.first }, { it.second })
        .mapValues { (_, files) -> files.distinct() }

      // Close every copy first (this path handles all clients and splitters), so the reopen can not reuse a stale one.
      for (files in filesByClient.values) {
        for (file in files) {
          editorManager.closeBlocking(EditorCloseRequest.File(file, EditorClosePurpose.PROGRAM, moveFocus = false))
        }
      }

      for ((clientId, files) in filesByClient) {
        val (toFocus, theRest) = files.headTail()
        var reopen = CompletableFuture.completedFuture(emptyList<FileEditor>())
        for (file in theRest + toFocus) {
          reopen = reopen.thenCompose {
            ClientId.withExplicitClientId(clientId).use {
              diffEditorManager.requestShowDiffFile(file, FileEditorOpenRequest.withFocus(file == toFocus))
            }
          }
        }
      }
    }
  }
}

/**
 * Toggle option on drag-n-drop
 */
@Suppress("RemoveRedundantQualifierName")
internal class DiffInWindowDndListener : FileOpenedSyncListener {
  override fun fileOpenedSync(editorManager: FileEditorManager, file: VirtualFile, editorsWithProviders: List<FileEditorWithProvider>) {
    if (file !is DiffContentVirtualFile) return
    if (editorManager !is FileEditorManagerImpl) return
    if (DiffEditorTabFilesUtil.isForceOpeningsInNewWindow(file)) return

    // flag is not properly set for async editor opening
    //if (file.getUserData(FileEditorManagerImpl.CLOSING_TO_REOPEN) != true) return

    val workspaceFileEditorManager = WorkspaceFileEditorManager.getInstance(editorManager.project)
    val window = editorsWithProviders.firstNotNullOfOrNull { editorWithProvider ->
      editorManager.getComposite(editorWithProvider.fileEditor)?.let { workspaceFileEditorManager.windowOf(it) }
    } ?: return

    val isFileInEditor = !isSingletonEditorInWindow(window)
    if (DiffEditorTabFilesUtil.isDiffInEditor != isFileInEditor) {
      invokeLater(ModalityState.nonModal()) {
        DiffEditorTabFilesUtil.isDiffInEditor = isFileInEditor
      }
    }
  }
}

internal fun isSingletonEditorInWindow(window: EditorWindow): Boolean {
  return window.owner.isFloating && window.tabCount == 1
}
