// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileEditorManagerListener
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightProjectFixture
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Covers the `--wait` (`$EDITOR`/`$VISUAL`) contract of [CommandLineWaitingManager]: closing the editor of a waited file
 * must flush its unsaved edits to disk *before* the CLI caller is released, so the caller never reads stale content
 * (IJPL-35398).
 */
@TestApplication
class CommandLineWaitingManagerTest {
  private val projectFixture = codeInsightProjectFixture()
  private val myFixture by codeInsightFixture(projectFixture)

  private val project get() = projectFixture.get()

  @Test
  fun `test closing a waited file flushes unsaved edits before releasing the caller`(): Unit = timeoutRunBlocking {
    val fileDocumentManager = FileDocumentManager.getInstance()
    val file = myFixture.addFileToProject("wait-me.txt", "before").virtualFile

    val future = CommandLineWaitingManager.getInstance().addHookForFile(file)
    assertFalse(future.isDone, "the wait hook must stay pending until the file is closed")

    val document = readAction { fileDocumentManager.getDocument(file)!! }
    WriteCommandAction.runWriteCommandAction(project) { document.setText("after") }
    assertTrue(fileDocumentManager.isDocumentUnsaved(document), "precondition: the edited document is unsaved")

    fireFileClosed(file)

    assertTrue(future.isDone, "closing a waited file must release the CLI caller")
    assertFalse(fileDocumentManager.isDocumentUnsaved(document), "closing a waited file must flush its edits to disk")
    assertEquals("after", String(file.contentsToByteArray()))
  }

  @Test
  fun `test closing a file without a wait hook does not force a save`(): Unit = timeoutRunBlocking {
    val fileDocumentManager = FileDocumentManager.getInstance()
    val file = myFixture.addFileToProject("no-wait.txt", "before").virtualFile

    val document = readAction { fileDocumentManager.getDocument(file)!! }
    WriteCommandAction.runWriteCommandAction(project) { document.setText("after") }
    assertTrue(fileDocumentManager.isDocumentUnsaved(document), "precondition: the edited document is unsaved")

    fireFileClosed(file)

    assertTrue(fileDocumentManager.isDocumentUnsaved(document),
               "a file with no --wait hook must keep the platform's normal (deferred) save behavior on close")

    // keep the fixture from tearing down with a dirty document
    WriteCommandAction.runWriteCommandAction(project) { fileDocumentManager.saveDocument(document) }
  }

  private suspend fun fireFileClosed(file: VirtualFile) {
    withContext(Dispatchers.EDT) {
      ApplicationManager.getApplication().messageBus
        .syncPublisher(FileEditorManagerListener.FILE_EDITOR_MANAGER)
        .fileClosed(FileEditorManager.getInstance(project), file)
    }
  }
}
