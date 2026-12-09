// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.lsp

import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.application.impl.NonBlockingReadActionImpl
import com.intellij.openapi.application.readAction
import com.intellij.openapi.command.CommandProcessor
import com.intellij.openapi.components.serviceIfCreated
import com.intellij.openapi.editor.Document
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.startup.StartupActivity
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.lsp.api.LspClientManager
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/**
 * The file system and document listeners of the LSP Client run for each open project, some of them in a write action.
 * In a project in which nothing has created the [LspClientManager], no client runs, so these listeners must not create it.
 */
@TestApplication
internal class LspClientManagerCreationTest {
  private val tempDirFixture = tempPathFixture()
  private val project by projectFixture(tempDirFixture, openAfterCreation = true).dependsOn(noProjectActivitiesFixture())
  private val tempDir by tempDirFixture

  @Test
  fun `a file system event creates no client manager`() = timeoutRunBlocking {
    assertNoClientManager("before the test")
    val dir = projectDir()

    edtWriteAction { dir.createChildData(this, "created.txt") }

    assertNoClientManager("after the file system event")
  }

  @Test
  fun `a document change creates no client manager`() = timeoutRunBlocking {
    assertNoClientManager("before the test")

    createChangedDocument("changed.txt")
    // the document listener also checks the clients in a non-blocking read action after the change
    withContext(Dispatchers.EDT) { NonBlockingReadActionImpl.waitForAsyncTaskCompletion() }

    assertNoClientManager("after the document change")
  }

  @Test
  fun `saving a document creates no client manager`() = timeoutRunBlocking {
    assertNoClientManager("before the test")
    val document = createChangedDocument("saved.txt")

    withContext(Dispatchers.EDT) { FileDocumentManager.getInstance().saveDocument(document) }

    assertNoClientManager("after the save")
  }

  private fun projectDir(): VirtualFile =
    LocalFileSystem.getInstance().refreshAndFindFileByNioFile(tempDir)!!

  private suspend fun createChangedDocument(fileName: String): Document {
    val dir = projectDir()
    val file = edtWriteAction { dir.createChildData(this, fileName) }
    val document = readAction { FileDocumentManager.getInstance().getDocument(file)!! }
    edtWriteAction {
      CommandProcessor.getInstance().executeCommand(project, { document.setText("changed") }, "test", null)
    }
    return document
  }

  private fun assertNoClientManager(moment: String) {
    assertNull(project.serviceIfCreated<LspClientManager>(), "the client manager exists $moment")
  }
}

/** The structure view of the LSP Client adds a listener to the client manager in a project activity, which creates the manager. */
private fun noProjectActivitiesFixture(): TestFixture<Unit> = testFixture {
  val disposable = Disposer.newDisposable("noProjectActivities")
  ExtensionTestUtil.maskExtensions(StartupActivity.POST_STARTUP_ACTIVITY, emptyList(), disposable)
  initialized(Unit) { Disposer.dispose(disposable) }
}
