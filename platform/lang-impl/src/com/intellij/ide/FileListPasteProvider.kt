// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide

import com.intellij.ide.dnd.FileCopyPasteUtil
import com.intellij.ide.dnd.LinuxDragAndDropSupport
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.actionSystem.LangDataKeys
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.application.readAction
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.vfs.StandardFileSystems
import com.intellij.platform.ide.productMode.IdeProductMode
import com.intellij.psi.PsiFileSystemItem
import com.intellij.psi.util.PsiUtilCore
import com.intellij.refactoring.RefactoringBundle
import com.intellij.refactoring.copy.CopyFilesOrDirectoriesHandler
import com.intellij.refactoring.move.moveFilesOrDirectories.MoveFilesOrDirectoriesHandler
import com.intellij.util.concurrency.annotations.RequiresEdt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class FileListPasteProvider : PasteProvider {
  override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

  override fun performPaste(dataContext: DataContext) {
    val project = CommonDataKeys.PROJECT.getData(dataContext) ?: return
    val ideView = LangDataKeys.IDE_VIEW.getData(dataContext) ?: return

    if (!FileCopyPasteUtil.isFileListFlavorAvailable()) return

    val contents = CopyPasteManager.getInstance().contents ?: return
    val fileList = FileCopyPasteUtil.getFileList(contents) ?: return
    if (fileList.isEmpty()) return

    val move = LinuxDragAndDropSupport.isMoveOperation(contents)
    project.service<FileListPasteService>().schedulePaste(ideView, fileList, move)
  }

  override fun isPastePossible(dataContext: DataContext): Boolean = true

  override fun isPasteEnabled(dataContext: DataContext): Boolean {
    return LangDataKeys.IDE_VIEW.getData(dataContext) != null &&
           FileCopyPasteUtil.isFileListFlavorAvailable()
  }
}

/**
 * Copies or moves a list of files into a directory of the project.
 *
 * The service finds the files in the VFS on a background thread, then runs the copy or the move on the EDT.
 * A refresh of the VFS reads the disk. On the EDT such a read freezes the UI.
 */
@Service(Service.Level.PROJECT)
private class FileListPasteService(private val project: Project, private val coroutineScope: CoroutineScope) {
  /**
   * Starts the paste and returns immediately.
   *
   * @param ideView the view that gives the target directory
   * @param fileList the files to copy or to move
   * @param move `true` moves the files, `false` copies them
   */
  @RequiresEdt
  @Suppress("IO_FILE_USAGE")
  fun schedulePaste(ideView: IdeView, fileList: List<java.io.File>, move: Boolean) {
    coroutineScope.launch(ModalityState.current().asContextElement()) {
      val elements = findFileSystemItems(fileList)
      if (elements.isEmpty()) return@launch

      withContext(Dispatchers.EDT) {
        pasteItems(elements, ideView, move)
      }
    }
  }

  @Suppress("IO_FILE_USAGE")
  private suspend fun findFileSystemItems(fileList: List<java.io.File>): List<PsiFileSystemItem> {
    return withContext(Dispatchers.IO) {
      val localFileSystem = StandardFileSystems.local()
      val virtualFiles = fileList.mapNotNull { file -> localFileSystem.refreshAndFindFileByPath(file.absolutePath) }

      readAction {
        virtualFiles
          .filter { it.isValid }
          .mapNotNull { virtualFile -> PsiUtilCore.findFileSystemItem(project, virtualFile) }
      }
    }
  }

  @RequiresEdt
  private fun pasteItems(items: List<PsiFileSystemItem>, ideView: IdeView, move: Boolean) {
    val validItems = items.filter { item -> item.isValid }
    if (validItems.isEmpty()) return

    val dir = ideView.getOrChooseDirectory() ?: return
    if (move) {
      if (DumbService.isDumb(project) && !IdeProductMode.isLight &&
          Messages.showYesNoDialog(project, RefactoringBundle.message("move.handler.is.dumb.during.indexing"),
                                   RefactoringBundle.message("move.title"), Messages.getQuestionIcon()) != Messages.YES) {
        return
      }
      MoveFilesOrDirectoriesHandler().doMove(PsiUtilCore.toPsiElementArray(validItems), dir)
    }
    else {
      CopyFilesOrDirectoriesHandler().doCopy(PsiUtilCore.toPsiElementArray(validItems), dir)
    }
  }
}
