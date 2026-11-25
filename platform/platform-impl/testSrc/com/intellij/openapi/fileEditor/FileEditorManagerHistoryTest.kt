// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor

import com.intellij.mock.Mock
import com.intellij.openapi.application.UiWithModelAccess
import com.intellij.openapi.fileEditor.ex.FileEditorWithProvider
import com.intellij.openapi.fileEditor.history.EditorHistoryManager
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.impl.VirtualFilePointerTracker
import com.intellij.psi.PsiDocumentManager
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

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
