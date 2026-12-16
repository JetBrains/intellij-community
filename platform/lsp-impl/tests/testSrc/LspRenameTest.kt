// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.lsp

import com.intellij.codeInsight.template.impl.TemplateManagerImpl
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.impl.NonBlockingReadActionImpl
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.ui.TestDialog
import com.intellij.openapi.ui.TestDialogManager
import com.intellij.platform.lsp.api.customization.LspCustomization
import com.intellij.platform.lsp.api.customization.LspRenameSupport
import com.intellij.platform.lsp.common.fakeLspIntegrationFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightFixture
import com.intellij.psi.PsiFile
import com.intellij.refactoring.actions.RenameElementAction
import com.intellij.refactoring.rename.inplace.InplaceRefactoring
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.common.waitUntilAssertSucceeds
import com.intellij.testFramework.fixtures.CompletionAutoPopupTester
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.eclipse.lsp4j.CompletionItem
import org.eclipse.lsp4j.CompletionOptions
import org.eclipse.lsp4j.DeleteFile
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.PrepareRenameDefaultBehavior
import org.eclipse.lsp4j.PrepareRenameResult
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.Registration
import org.eclipse.lsp4j.RegistrationParams
import org.eclipse.lsp4j.RenameFile
import org.eclipse.lsp4j.RenameOptions
import org.eclipse.lsp4j.TextDocumentEdit
import org.eclipse.lsp4j.TextEdit
import org.eclipse.lsp4j.VersionedTextDocumentIdentifier
import org.eclipse.lsp4j.WorkspaceEdit
import org.eclipse.lsp4j.jsonrpc.messages.Either
import org.eclipse.lsp4j.jsonrpc.messages.Either3
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertNotNull

@TestApplication
internal class LspRenameTest {
  companion object {
    private val tempDirFixture = tempPathFixture()
    private val projectFixture = projectFixture(tempDirFixture, openAfterCreation = true)
    private val project by projectFixture

    @Suppress("unused")
    private val moduleFixture = projectFixture.moduleFixture(tempDirFixture, addPathToSourceRoot = true)
  }

  private val codeInsightFixture by codeInsightFixture(projectFixture, tempDirFixture)

  private suspend fun triggerRename() {
    withContext(Dispatchers.EDT) {
      codeInsightFixture.testAction(RenameElementAction())
    }
  }

  private suspend fun checkRenameResult(expected: String) {
    waitUntilAssertSucceeds {
      withContext(Dispatchers.EDT) {
        codeInsightFixture.checkResult(expected)
      }
    }
  }

  @AfterEach
  fun waitForAsyncTaskCompletion() {
    // Wait for all pending non-blocking read actions and their EDT continuations (e.g., write actions
    // scheduled by LspDocumentListener) to complete before fixture teardown, so that background tasks
    // don't race with resource cleanup and tests can finish gracefully.
    timeoutRunBlocking {
      withContext(Dispatchers.EDT) {
        NonBlockingReadActionImpl.waitForAsyncTaskCompletion()
      }
    }
  }

  @Nested
  inner class PrepareRename {
    private val fakeLspIntegration by projectFixture.fakeLspIntegrationFixture(
      lspCustomization = object : LspCustomization() {
        override val renameCustomizer = object : LspRenameSupport() {
          override fun shouldRunRename(psiFile: PsiFile): Boolean = true
        }
      },
      configureServerCapabilities = {
        renameProvider = Either.forRight(RenameOptions().apply {
          prepareProvider = true
        })
      },
    )

    @Test
    fun `prepareRename returns range and placeholder`() = timeoutRunBlocking {
      TemplateManagerImpl.setTemplateTesting(project)

      val virtualFile = codeInsightFixture.configureByText("test.txt", "hello world").virtualFile
      val serverSession = fakeLspIntegration.serverSession(virtualFile)
      val fileUri = serverSession.fileUri(virtualFile)

      serverSession.expectRequest(serverSession.PREPARE_RENAME, { it.textDocument.uri == fileUri }) {
        Either3.forSecond(PrepareRenameResult(Range(Position(0, 0), Position(0, 5)), "hello"))
      }

      triggerRename()

      serverSession.awaitExpected()
      withContext(Dispatchers.EDT) {
        val templateState = TemplateManagerImpl.getTemplateState(codeInsightFixture.editor)
        assertNotNull(templateState, "Template should be active")

        val selectionModel = codeInsightFixture.editor.selectionModel
        assertEquals(0, selectionModel.selectionStart, "Selection should start at position 0")
        assertEquals(5, selectionModel.selectionEnd, "Selection should end at position 5")
        assertEquals("hello", selectionModel.selectedText, "Selected text should be 'hello'")
      }
    }

    @Test
    fun `prepareRename with range only uses document text`() = timeoutRunBlocking {
      TemplateManagerImpl.setTemplateTesting(project)

      val virtualFile = codeInsightFixture.configureByText("test.txt", "hello world").virtualFile
      val serverSession = fakeLspIntegration.serverSession(virtualFile)
      val fileUri = serverSession.fileUri(virtualFile)

      serverSession.expectRequest(serverSession.PREPARE_RENAME, { it.textDocument.uri == fileUri }) {
        Either3.forFirst(Range(Position(0, 0), Position(0, 5)))
      }

      triggerRename()

      serverSession.awaitExpected()
      withContext(Dispatchers.EDT) {
        val templateState = TemplateManagerImpl.getTemplateState(codeInsightFixture.editor)
        assertNotNull(templateState, "Template should be active")

        val selectionModel = codeInsightFixture.editor.selectionModel
        assertEquals(0, selectionModel.selectionStart, "Selection should start at position 0")
        assertEquals(5, selectionModel.selectionEnd, "Selection should end at position 5")
        assertEquals("hello", selectionModel.selectedText, "Selected text should be 'hello'")
      }
    }

    @Test
    fun `prepareRename with defaultBehavior falls back to word range`() = timeoutRunBlocking {
      TemplateManagerImpl.setTemplateTesting(project)

      val virtualFile = codeInsightFixture.configureByText("test.txt", "hello world").virtualFile
      val serverSession = fakeLspIntegration.serverSession(virtualFile)
      val fileUri = serverSession.fileUri(virtualFile)

      serverSession.expectRequest(serverSession.PREPARE_RENAME, { it.textDocument.uri == fileUri }) {
        Either3.forThird(PrepareRenameDefaultBehavior(true))
      }

      triggerRename()

      serverSession.awaitExpected()
      withContext(Dispatchers.EDT) {
        val templateState = TemplateManagerImpl.getTemplateState(codeInsightFixture.editor)
        assertNotNull(templateState, "Template should be active")

        val selectionModel = codeInsightFixture.editor.selectionModel
        assertEquals(0, selectionModel.selectionStart, "Selection should start at position 0")
        assertEquals(5, selectionModel.selectionEnd, "Selection should end at position 5")
        assertEquals("hello", selectionModel.selectedText, "Selected text should be 'hello'")
      }
    }
  }

  @Nested
  inner class PrepareRenameDisabled {
    private val fakeLspIntegration by projectFixture.fakeLspIntegrationFixture(
      lspCustomization = object : LspCustomization() {
        override val renameCustomizer = object : LspRenameSupport() {
          override fun shouldRunRename(psiFile: PsiFile): Boolean = true
        }
      },
      configureServerCapabilities = {
        renameProvider = Either.forRight(RenameOptions().apply {
          prepareProvider = false
        })
      },
    )

    @Test
    fun `prepareProvider disabled falls back to word range`() = timeoutRunBlocking {
      TemplateManagerImpl.setTemplateTesting(project)

      val virtualFile = codeInsightFixture.configureByText("test.txt", "hello world").virtualFile
      fakeLspIntegration.serverSession(virtualFile)

      triggerRename()

      withContext(Dispatchers.EDT) {
        val templateState = TemplateManagerImpl.getTemplateState(codeInsightFixture.editor)
        assertNotNull(templateState, "Template should be active")

        val selectionModel = codeInsightFixture.editor.selectionModel
        assertEquals(0, selectionModel.selectionStart, "Selection should start at position 0")
        assertEquals(5, selectionModel.selectionEnd, "Selection should end at position 5")
        assertEquals("hello", selectionModel.selectedText, "Selected text should be 'hello'")
      }
    }
  }

  @Nested
  inner class DynamicRegistration {
    private val fakeLspIntegration by projectFixture.fakeLspIntegrationFixture(
      lspCustomization = object : LspCustomization() {
        override val renameCustomizer = object : LspRenameSupport() {
          override fun shouldRunRename(psiFile: PsiFile): Boolean = true
        }
      },
    )

    @Test
    fun `prepareRename is sent when any matching dynamic registration has a prepare provider`() = timeoutRunBlocking {
      TemplateManagerImpl.setTemplateTesting(project)

      val virtualFile = codeInsightFixture.configureByText("test.txt", "hello world").virtualFile
      val serverSession = fakeLspIntegration.serverSession(virtualFile)
      val fileUri = serverSession.fileUri(virtualFile)
      serverSession.sendRequest(serverSession.REGISTER_CAPABILITY) {
        RegistrationParams(listOf(
          Registration("rename-1", "textDocument/rename", RenameOptions()),
          Registration("rename-2", "textDocument/rename", RenameOptions().apply {
            prepareProvider = true
          }),
          Registration("rename-3", "textDocument/rename", RenameOptions()),
        ))
      }

      serverSession.expectRequest(serverSession.PREPARE_RENAME, { it.textDocument.uri == fileUri }) {
        Either3.forSecond(PrepareRenameResult(Range(Position(0, 0), Position(0, 5)), "hello"))
      }

      triggerRename()

      serverSession.awaitExpected()
    }
  }

  @Nested
  inner class CompletionDuringRename {
    private val fakeLspIntegration by projectFixture.fakeLspIntegrationFixture(
      lspCustomization = object : LspCustomization() {
        override val renameCustomizer = object : LspRenameSupport() {
          override fun shouldRunRename(psiFile: PsiFile): Boolean = true
        }
      },
      configureServerCapabilities = {
        renameProvider = Either.forLeft(true)
        completionProvider = CompletionOptions()
      },
    )

    @Test
    fun `Enter renames a parameter when the server offers completion variants`() = timeoutRunBlocking {
      TemplateManagerImpl.setTemplateTesting(project)

      val virtualFile = codeInsightFixture.configureByText("parameter.txt", "fun f(<caret>percent: Double) {}").virtualFile
      val serverSession = fakeLspIntegration.serverSession(virtualFile)
      val fileUri = serverSession.fileUri(virtualFile)

      val completionRequested = serverSession.expectRequest(serverSession.COMPLETION, {
        it.textDocument.uri == fileUri && it.position == Position(0, 7)
      }) {
        Either.forLeft(listOf(CompletionItem("rate: Rate")))
      }
      val renameRequested = serverSession.expectRequest(serverSession.RENAME, {
        it.textDocument.uri == fileUri && it.newName == "rate"
      }) {
        WorkspaceEdit(mapOf(fileUri to listOf(TextEdit(Range(Position(0, 6), Position(0, 13)), "rate"))))
      }

      try {
        triggerRename()
        val autoPopupTester = CompletionAutoPopupTester(codeInsightFixture)
        autoPopupTester.runWithAutoPopupEnabled {
          autoPopupTester.typeWithPauses("rate")
        }

        withContext(Dispatchers.EDT) {
          codeInsightFixture.type('\n')
        }
        checkRenameResult("fun f(rate: Double) {}")
        renameRequested.await()
      }
      finally {
        completionRequested.cancel()
        codeInsightFixture.performEditorAction(IdeActions.ACTION_EDITOR_ESCAPE)
      }
    }
  }

  @Nested
  inner class PerformRename {
    private val fakeLspIntegration by projectFixture.fakeLspIntegrationFixture(
      lspCustomization = object : LspCustomization() {
        override val renameCustomizer = object : LspRenameSupport() {
          override fun shouldRunRename(psiFile: PsiFile): Boolean = true
        }
      },
      configureServerCapabilities = {
        renameProvider = Either.forRight(RenameOptions().apply {
          prepareProvider = true
        })
      },
    )

    @Test
    fun `rename applies workspace edit from server`() = timeoutRunBlocking {
      TemplateManagerImpl.setTemplateTesting(project)

      val virtualFile = codeInsightFixture.configureByText("test.txt", "hello world").virtualFile
      val serverSession = fakeLspIntegration.serverSession(virtualFile)
      val fileUri = serverSession.fileUri(virtualFile)

      serverSession.expectRequest(serverSession.PREPARE_RENAME, { it.textDocument.uri == fileUri }) {
        Either3.forSecond(PrepareRenameResult(Range(Position(0, 0), Position(0, 5)), "hello"))
      }

      serverSession.expectRequest(serverSession.RENAME, {
        it.textDocument.uri == fileUri && it.newName == "greetings"
      }) {
        WorkspaceEdit(mapOf(fileUri to listOf(TextEdit(Range(Position(0, 0), Position(0, 5)), "greetings"))))
      }

      triggerRename()
      codeInsightFixture.type("greetings\n")

      serverSession.awaitExpected()
      checkRenameResult("greetings world")
    }

    @Test
    fun `undo from the original file restores the whole rename`(@TestDisposable disposable: Disposable) = timeoutRunBlocking {
      checkRenameUndo(disposable, undoFromUsageFile = false)
    }

    @Test
    fun `undo from another file restores the whole rename`(@TestDisposable disposable: Disposable) = timeoutRunBlocking {
      checkRenameUndo(disposable, undoFromUsageFile = true)
    }

    private suspend fun checkRenameUndo(disposable: Disposable, undoFromUsageFile: Boolean) {
      TemplateManagerImpl.setTemplateTesting(project)
      TestDialogManager.setTestDialog(TestDialog.OK, disposable)

      val declarationFile = codeInsightFixture.configureByText("Main.java", "class <caret>Item {}").virtualFile
      val declarationDocument = codeInsightFixture.editor.document
      val usageFile = codeInsightFixture.addFileToProject("Refs.java", "class Refs { Item item; }").virtualFile
      val serverSession = fakeLspIntegration.serverSession(declarationFile)
      val declarationUri = serverSession.fileUri(declarationFile)
      val usageUri = serverSession.fileUri(usageFile)

      serverSession.expectRequest(serverSession.PREPARE_RENAME, { it.textDocument.uri == declarationUri }) {
        Either3.forSecond(PrepareRenameResult(Range(Position(0, 6), Position(0, 10)), "Item"))
      }
      serverSession.expectRequest(serverSession.RENAME, {
        it.textDocument.uri == declarationUri && it.newName == "Product"
      }) {
        WorkspaceEdit(mapOf(
          declarationUri to listOf(TextEdit(Range(Position(0, 6), Position(0, 10)), "Product")),
          usageUri to listOf(TextEdit(Range(Position(0, 13), Position(0, 17)), "Product")),
        ))
      }

      triggerRename()
      codeInsightFixture.type("Product\n")
      serverSession.awaitExpected()
      checkRenameResult("class Product {}")

      withContext(Dispatchers.EDT) {
        assertEquals("class Product {}", declarationDocument.text)
        codeInsightFixture.openFileInEditor(usageFile)
        val usageDocument = codeInsightFixture.editor.document
        assertEquals("class Refs { Product item; }", usageDocument.text)
        if (!undoFromUsageFile) codeInsightFixture.openFileInEditor(declarationFile)

        codeInsightFixture.performEditorAction(IdeActions.ACTION_UNDO)

        assertEquals("class Refs { Item item; }", usageDocument.text)
        assertEquals("class Item {}", declarationDocument.text)

        codeInsightFixture.performEditorAction(IdeActions.ACTION_REDO)

        assertEquals("class Refs { Product item; }", usageDocument.text)
        assertEquals("class Product {}", declarationDocument.text)
      }
    }

    @Test
    fun `undoing rename template restores original document and does not send server request`() = timeoutRunBlocking {
      TemplateManagerImpl.setTemplateTesting(project)

      val virtualFile = codeInsightFixture.configureByText("test.txt", "hello world").virtualFile
      val serverSession = fakeLspIntegration.serverSession(virtualFile)
      val fileUri = serverSession.fileUri(virtualFile)

      serverSession.expectRequest(serverSession.PREPARE_RENAME, { it.textDocument.uri == fileUri }) {
        Either3.forSecond(PrepareRenameResult(Range(Position(0, 0), Position(0, 5)), "hello"))
      }

      triggerRename()
      codeInsightFixture.type("greetings")
      codeInsightFixture.performEditorAction(IdeActions.ACTION_UNDO)

      serverSession.awaitExpected()
      assertEquals("hello world", codeInsightFixture.editor.document.text)
      codeInsightFixture.performEditorAction(IdeActions.ACTION_UNDO)
      assertNull(codeInsightFixture.editor.getUserData(InplaceRefactoring.INPLACE_RENAMER))
    }

    @Test
    fun `aborting rename does not send server request`() = timeoutRunBlocking {
      TemplateManagerImpl.setTemplateTesting(project)

      val virtualFile = codeInsightFixture.configureByText("test.txt", "hello world").virtualFile
      val serverSession = fakeLspIntegration.serverSession(virtualFile)
      val fileUri = serverSession.fileUri(virtualFile)

      serverSession.expectRequest(serverSession.PREPARE_RENAME, { it.textDocument.uri == fileUri }) {
        Either3.forSecond(PrepareRenameResult(Range(Position(0, 0), Position(0, 5)), "hello"))
      }

      triggerRename()
      val state = TemplateManagerImpl.getTemplateState(codeInsightFixture.editor)
      codeInsightFixture.type("greetings")
      WriteCommandAction.runWriteCommandAction(project) { state?.gotoEnd(true) }

      serverSession.awaitExpected()
      assertEquals("hello world", codeInsightFixture.editor.document.text)
      assertNull(codeInsightFixture.editor.getUserData(InplaceRefactoring.INPLACE_RENAMER))
    }

    @Test
    fun `rename applies edits on multiple lines`() = timeoutRunBlocking {
      TemplateManagerImpl.setTemplateTesting(project)

      val text = """
        foo bar
        foo baz
        foo qux
        """.trimIndent()

      val virtualFile = codeInsightFixture.configureByText("test.txt", text).virtualFile
      val serverSession = fakeLspIntegration.serverSession(virtualFile)
      val fileUri = serverSession.fileUri(virtualFile)

      serverSession.expectRequest(serverSession.PREPARE_RENAME, { it.textDocument.uri == fileUri }) {
        Either3.forSecond(PrepareRenameResult(Range(Position(0, 0), Position(0, 3)), "foo"))
      }

      serverSession.expectRequest(serverSession.RENAME, {
        it.textDocument.uri == fileUri && it.newName == "renamed"
      }) {
        WorkspaceEdit(mapOf(fileUri to listOf(
          TextEdit(Range(Position(0, 0), Position(0, 3)), "renamed"),
          TextEdit(Range(Position(1, 0), Position(1, 3)), "renamed"),
          TextEdit(Range(Position(2, 0), Position(2, 3)), "renamed")
        )))
      }

      triggerRename()
      codeInsightFixture.type("renamed\n")

      serverSession.awaitExpected()
      val expectedText = """
        renamed bar
        renamed baz
        renamed qux
        """.trimIndent()
      checkRenameResult(expectedText)
    }

    @Test
    fun `rename applies RenameFile operation together with text edits`() = timeoutRunBlocking {
      TemplateManagerImpl.setTemplateTesting(project)

      // The scenario emulates the rename of a top-level class: the server edits the text and renames the file
      val virtualFile = codeInsightFixture.configureByText("Foo.txt", "class <caret>Foo").virtualFile
      val serverSession = fakeLspIntegration.serverSession(virtualFile)
      val fileUri = serverSession.fileUri(virtualFile)
      val newFileUri = fileUri.removeSuffix("Foo.txt") + "Bar.txt"

      serverSession.expectRequest(serverSession.PREPARE_RENAME, { it.textDocument.uri == fileUri }) {
        Either3.forSecond(PrepareRenameResult(Range(Position(0, 6), Position(0, 9)), "Foo"))
      }

      serverSession.expectRequest(serverSession.RENAME, {
        it.textDocument.uri == fileUri && it.newName == "Bar"
      }) {
        WorkspaceEdit(listOf(
          Either.forLeft(TextDocumentEdit(
            VersionedTextDocumentIdentifier(fileUri, null),
            listOf(Either.forLeft(TextEdit(Range(Position(0, 6), Position(0, 9)), "Bar"))),
          )),
          Either.forRight(RenameFile(fileUri, newFileUri)),
        ))
      }

      triggerRename()
      codeInsightFixture.type("Bar\n")

      serverSession.awaitExpected()
      checkRenameResult("class Bar")
      assertEquals("Bar.txt", virtualFile.name)
    }

    @Test
    fun `rename applies DeleteFile operation together with text edits`() = timeoutRunBlocking {
      TemplateManagerImpl.setTemplateTesting(project)

      // The scenario emulates a rename that makes another file obsolete: the server edits the text and deletes that file
      val virtualFile = codeInsightFixture.configureByText("Baz.txt", "class <caret>Baz").virtualFile
      val obsoleteFile = codeInsightFixture.addFileToProject("Obsolete.txt", "obsolete content").virtualFile
      val serverSession = fakeLspIntegration.serverSession(virtualFile)
      val fileUri = serverSession.fileUri(virtualFile)
      val obsoleteFileUri = serverSession.fileUri(obsoleteFile)

      serverSession.expectRequest(serverSession.PREPARE_RENAME, { it.textDocument.uri == fileUri }) {
        Either3.forSecond(PrepareRenameResult(Range(Position(0, 6), Position(0, 9)), "Baz"))
      }

      serverSession.expectRequest(serverSession.RENAME, {
        it.textDocument.uri == fileUri && it.newName == "Qux"
      }) {
        WorkspaceEdit(listOf(
          Either.forLeft(TextDocumentEdit(
            VersionedTextDocumentIdentifier(fileUri, null),
            listOf(Either.forLeft(TextEdit(Range(Position(0, 6), Position(0, 9)), "Qux"))),
          )),
          Either.forRight(DeleteFile(obsoleteFileUri)),
        ))
      }

      triggerRename()
      codeInsightFixture.type("Qux\n")

      serverSession.awaitExpected()
      checkRenameResult("class Qux")
      assertFalse(obsoleteFile.isValid)
    }

    @Test
    fun `rename XML tag via LSP when native PSI rename is also available`() = timeoutRunBlocking {
      TemplateManagerImpl.setTemplateTesting(project)

      val virtualFile = codeInsightFixture.configureByText("test.xml", "<tag>text</tag>").virtualFile
      val serverSession = fakeLspIntegration.serverSession(virtualFile)
      val fileUri = serverSession.fileUri(virtualFile)

      serverSession.expectRequest(serverSession.PREPARE_RENAME, { it.textDocument.uri == fileUri }) {
        Either3.forSecond(PrepareRenameResult(Range(Position(0, 1), Position(0, 4)), "tag"))
      }

      serverSession.expectRequest(serverSession.RENAME, {
        it.textDocument.uri == fileUri && it.newName == "newtag"
      }) {
        WorkspaceEdit(mapOf(fileUri to listOf(
          TextEdit(Range(Position(0, 1), Position(0, 4)), "newtag"),
          TextEdit(Range(Position(0, 11), Position(0, 14)), "newtag"),
        )))
      }

      triggerRename()
      codeInsightFixture.type("newtag\n")

      serverSession.awaitExpected()
      checkRenameResult("<newtag>text</newtag>")
    }
  }
}
