// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor

import com.intellij.ide.TrustedFiles
import com.intellij.ide.dnd.FileCopyPasteUtil
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.components.Service
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.diagnostic.debug
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.TextEditor
import com.intellij.openapi.fileEditor.ex.FileEditorManagerEx
import com.intellij.openapi.fileEditor.impl.EditorWindow
import com.intellij.openapi.fileEditor.impl.FileEditorManagerImpl
import com.intellij.openapi.fileEditor.impl.NonProjectFileWritingAccessProvider
import com.intellij.openapi.fileEditor.workspace.EditorOpenRequest
import com.intellij.openapi.fileEditor.workspace.EditorTabActivation
import com.intellij.openapi.fileEditor.workspace.ProjectFileEditorManager
import com.intellij.openapi.fileEditor.workspace.WorkspaceFileEditorManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.StandardFileSystems
import com.intellij.platform.ide.navigation.NavigationOptions
import com.intellij.platform.navigateToFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.ApiStatus
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.Transferable
import java.io.File

@ApiStatus.Experimental
fun containsFileDropTargets(transferFlavors: Array<DataFlavor>): Boolean {
  return FileCopyPasteUtil.isFileListFlavorAvailable(transferFlavors)
}

private val LOG: Logger = logger<FileDropManager>()

private val EP_NAME: ExtensionPointName<FileDropHandler> = ExtensionPointName("com.intellij.fileDropHandler")

@Service(Service.Level.PROJECT)
@ApiStatus.Internal
class FileDropManager(
  private val project: Project,
  private val coroutineScope: CoroutineScope,
) {
  fun scheduleDrop(transferable: Transferable, editor: Editor?, editorWindowCandidate: EditorWindow?) {
    val fileList = FileCopyPasteUtil.getFileList(transferable)
    LOG.debug { "FileDropManager.scheduleDrop: extracted ${fileList?.size ?: 0} files from transferable: ${fileList?.map { it.name }}" }
    if (fileList == null) return
    coroutineScope.launch {
      handleDrop(transferable, editor, editorWindowCandidate, fileList)
    }
  }

  suspend fun handleDrop(transferable: Transferable, editor: Editor?, editorWindowCandidate: EditorWindow?) {
    val fileList = FileCopyPasteUtil.getFileList(transferable) ?: return
    handleDrop(transferable = transferable, editor = editor, editorWindowCandidate = editorWindowCandidate, fileList = fileList)
  }

  private suspend fun handleDrop(transferable: Transferable,
                                 editor: Editor?,
                                 editorWindowCandidate: EditorWindow?,
                                 fileList: Collection<File>) {
    val event = FileDropEvent(project, transferable, fileList, editor)
    val dropHandled = (listOf(CustomFileDropHandlerBridge()) + EP_NAME.extensionList).any {
      try {
        it.handleDrop(event)
      }
      catch (e: Exception) {
        if (e is CancellationException) {
          currentCoroutineContext().ensureActive()
        }
        LOG.error("Unable to handle drop event in $it", e)
        false
      }
    }

    if (!dropHandled) {
      val editorWindow = editorWindowCandidate ?: readAction {
        if (editor?.isDisposed == true) return@readAction null

        findEditorWindow(project, editor)
      }

      openFiles(project = project, fileList = fileList, editorWindow = editorWindow)
    }
  }

  fun openFilesInTab(editor: Editor?, fileList: List<File>, editorWindowCandidate: EditorWindow? = null) {
    val editorWindow = editorWindowCandidate ?: findEditorWindow(project, editor)
    coroutineScope.launch {
      openFiles(project = project, fileList = fileList, editorWindow = editorWindow)
    }
  }

  private fun findEditorWindow(project: Project, editor: Editor?): EditorWindow? {
    val document = editor?.document ?: return null
    val file = FileDocumentManager.getInstance().getFile(document) ?: return null

    val composites = (FileEditorManagerEx.getInstanceEx(project) as? FileEditorManagerImpl)?.getAllComposites(file).orEmpty()
    val composite = composites.firstOrNull { composite ->
      composite.allEditors.any { it is TextEditor && it.editor === editor }
    } ?: return null
    return WorkspaceFileEditorManager.getInstance(project).windowOf(composite)
  }

  private suspend fun openFiles(project: Project, fileList: Collection<File>, editorWindow: EditorWindow?) {
    val vFiles = withContext(Dispatchers.IO) {
      val fileSystem = StandardFileSystems.local()
      fileList.mapNotNull { file -> fileSystem.refreshAndFindFileByPath(file.absolutePath) }
        .also { NonProjectFileWritingAccessProvider.allowWriting(it) }
        .onEach(TrustedFiles::markExternallyOpened)
    }

    for (vFile in vFiles) {
      if (editorWindow != null && !editorWindow.isDisposed) {
        val fileEditorManager = ProjectFileEditorManager.getInstanceAsync(project)
        val request = EditorOpenRequest(vFile, EditorTabActivation.FOCUS, editorWindow.tabPlace())
        val composite = fileEditorManager.open(request)
        if (composite.allEditors.isNotEmpty()) {
          continue
        }
      }

      navigateToFile(project, vFile, line = -1, column = -1, options = NavigationOptions.requestFocus().recordAsBackHistory(false))
    }
  }
}

@Suppress("DEPRECATION")
private class CustomFileDropHandlerBridge : FileDropHandler {
  override suspend fun handleDrop(e: FileDropEvent): Boolean {
    val extensions = CustomFileDropHandler.CUSTOM_DROP_HANDLER_EP.getExtensions(e.project)
    if (extensions.isEmpty()) return false

    return withContext(Dispatchers.EDT) {
      extensions.any {
        it.canHandle(e.transferable, e.editor)
        && it.handleDrop(e.transferable, e.editor, e.project)
      }
    }
  }
}
