// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor

import com.intellij.ide.ui.UISettings
import com.intellij.mock.Mock
import com.intellij.openapi.application.UiWithModelAccess
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.ex.FileEditorWithProvider
import com.intellij.openapi.fileEditor.history.EditorHistoryManager
import com.intellij.openapi.fileEditor.history.WorkspaceEditorHistory
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.impl.VirtualFilePointerTracker
import com.intellij.openapi.workspace.workspace
import com.intellij.psi.PsiDocumentManager
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@TestApplication
@Suppress("DEPRECATION")
class FileEditorManagerHistoryTest : FileEditorManagerTestBase() {
  @Test
  fun testStaleSelectionNotificationDoesNotReturnClosedFileToHistory(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val file = openSourceFile("1.txt", focusEditor = false)
    val staleEditor = staleEditorWithProvider(file)
    val history = EditorHistoryManager.getInstance(project)

    manager.closeFile(file)
    assertThat(manager.isFileOpen(file)).isFalse()
    history.removeAllFiles()
    assertThat(history.fileList).isEmpty()

    // no entry created should own a pointer nobody could dispose anymore
    val pointerTracker = VirtualFilePointerTracker()
    publishSelectionChangedFrom(staleEditor)
    pointerTracker.assertPointersAreDisposed()
    assertThat(history.fileList).isEmpty()
  }

  @Test
  fun testTrimOfOrderKeepsEditorStateOfOpenFile(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val history = EditorHistoryManager.getInstance(project)
    val settings = UISettings.getInstance()
    val limit = settings.recentFilesLimit
    try {
      settings.recentFilesLimit = 1
      val first = openSourceFile("1.txt")
      openSourceFile("2.txt")
      openSourceFile("3.txt")

      assertThat(history.fileList).hasSize(2)
      val provider = manager.getSelectedEditorWithProvider(first)!!.provider
      assertThat(history.getState(first, provider)).isNotNull()
    }
    finally {
      settings.recentFilesLimit = limit
    }
  }

  @Test
  fun testTrimOfOrderKeepsEditorStateOfClosedFile(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val history = EditorHistoryManager.getInstance(project)
    val settings = UISettings.getInstance()
    val limit = settings.recentFilesLimit
    try {
      settings.recentFilesLimit = 1
      val first = openSourceFile("1.txt")
      val provider = manager.getSelectedEditorWithProvider(first)!!.provider
      manager.closeFile(first)
      assertThat(history.getState(first, provider)).isNotNull()

      // the records that the order gets with no local entry push out the record of the first file
      val order = project.workspace.service<WorkspaceEditorHistory>()
      order.moveToTop(project, LightVirtualFile("other-1.txt"))
      order.moveToTop(project, LightVirtualFile("other-2.txt"))
      // the history of the project is shared by all workspaces, so its entry stays for another workspace
      history.getState()

      assertThat(history.hasBeenOpen(first)).isFalse()
      assertThat(history.getState(first, provider)).isNotNull()
    }
    finally {
      settings.recentFilesLimit = limit
    }
  }

  @Test
  fun testFileListAnswersWorkspaceOrder(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val history = EditorHistoryManager.getInstance(project)
    val first = openSourceFile("1.txt")
    val second = openSourceFile("2.txt")
    manager.openFile(first, true)
    // the selection reaches the history later, after a commit of the documents
    withTimeout(10.seconds) {
      while (history.fileList.lastOrNull() != first) {
        PsiDocumentManager.getInstance(project).commitAllDocuments()
        delay(10.milliseconds)
      }
    }

    assertThat(history.fileList).containsExactly(second, first)
    assertThat(history.fileList).isEqualTo(project.workspace.service<WorkspaceEditorHistory>().fileList(project))
  }

  @Test
  fun testRemoveFileLeavesWorkspaceOrder(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val history = EditorHistoryManager.getInstance(project)
    val first = openSourceFile("1.txt")
    openSourceFile("2.txt")
    val order = project.workspace.service<WorkspaceEditorHistory>()
    assertThat(order.fileList(project)).contains(first)

    history.removeFile(first)

    assertThat(history.fileList).doesNotContain(first)
    assertThat(order.fileList(project)).doesNotContain(first)
  }

  /**
   * An editor a deferred selection notification can still reference after the file has been closed:
   * unlike a real text editor, [Mock.MyFileEditor] never becomes invalid.
   */
  private fun staleEditorWithProvider(file: VirtualFile): FileEditorWithProvider {
    val provider = MockFileEditorProvider()
    return FileEditorWithProvider(fileEditor = provider.createEditor(project, file), provider = provider)
  }

  private fun publishSelectionChangedFrom(oldEditorWithProvider: FileEditorWithProvider) {
    // the history update is postponed until all documents are committed, so commit first to get the notification handled synchronously
    PsiDocumentManager.getInstance(project).commitAllDocuments()
    project.messageBus.syncPublisher(FileEditorManagerListener.FILE_EDITOR_MANAGER).selectionChanged(
      FileEditorManagerEvent(manager = manager, oldEditorWithProvider = oldEditorWithProvider, newEditorWithProvider = null)
    )
  }
}
