package com.intellij.platform.lsp

import com.intellij.codeHighlighting.TextEditorHighlightingPassRegistrar
import com.intellij.codeInsight.daemon.impl.HighlightInfo
import com.intellij.codeInsight.intention.CustomizableIntentionAction
import com.intellij.codeInsight.intention.IntentionAction
import com.intellij.codeInsight.intention.IntentionActionDelegate
import com.intellij.codeInsight.intention.IntentionManager
import com.intellij.codeInsight.intention.impl.config.IntentionActionWrapper
import com.intellij.codeInsight.intention.impl.config.IntentionManagerSettings
import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.idea.TestFor
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.application.readAction
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.impl.DocumentMarkupModel
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.platform.lsp.api.LspBundle
import com.intellij.platform.lsp.api.LspClient
import com.intellij.platform.lsp.api.customization.LspCodeActionsCustomizer
import com.intellij.platform.lsp.api.customization.LspCodeActionsSupport
import com.intellij.platform.lsp.api.customization.LspCustomization
import com.intellij.platform.lsp.common.FakeLspIntegration
import com.intellij.platform.lsp.common.fakeLspIntegrationFixture
import com.intellij.platform.lsp.impl.features.intention.LspIntentionSettingsEntry
import com.intellij.platform.lsp.testFramework.awaitFileOpenedByLspServer
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightFixture
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.common.waitUntilAssertSucceeds
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import org.eclipse.lsp4j.CodeAction
import org.eclipse.lsp4j.CodeActionKind
import org.eclipse.lsp4j.CodeActionOptions
import org.eclipse.lsp4j.CodeActionRegistrationOptions
import org.eclipse.lsp4j.Command
import org.eclipse.lsp4j.Diagnostic
import org.eclipse.lsp4j.DiagnosticSeverity
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.PublishDiagnosticsParams
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.Registration
import org.eclipse.lsp4j.RegistrationParams
import org.eclipse.lsp4j.TextEdit
import org.eclipse.lsp4j.WorkspaceEdit
import org.eclipse.lsp4j.jsonrpc.messages.Either
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import java.nio.file.Files

@TestApplication
class LspCodeActionsTest {
  companion object {
    private val tempDirFixture = tempPathFixture()
    private val projectFixture = projectFixture(tempDirFixture, openAfterCreation = true)
    private val project by projectFixture
    private val moduleFixture = projectFixture.moduleFixture(tempDirFixture, addPathToSourceRoot = true)
    private val module by moduleFixture
  }

  private val codeInsightFixture by codeInsightFixture(projectFixture, tempDirFixture)

  @Nested
  inner class StaticRegistration {
    private val fakeLspIntegration by projectFixture.fakeLspIntegrationFixture(
      configureServerCapabilities = {
        val codeActionOptions = CodeActionOptions().apply {
          resolveProvider = true
        }
        codeActionProvider = Either.forRight(codeActionOptions)
      }
    )

    @Test
    fun `intention action with multiple edits at the same position`() = timeoutRunBlocking {
      val virtualFile = codeInsightFixture.configureByText("test.txt", "1\n2\n3\n4").virtualFile
      awaitFileOpenedByLspServer(project, virtualFile)
      val serverSession = fakeLspIntegration.serverSession(virtualFile)
      val fileUri = serverSession.fileUri(virtualFile)

      serverSession.expectRequest(serverSession.CODE_ACTION, { it.textDocument.uri == fileUri }) {
        listOf(
          Either.forRight(CodeAction().apply {
            title = "Multiple edits"
            data = "resolve-token"
          })
        )
      }

      serverSession.expectRequest(serverSession.CODE_ACTION_RESOLVE, { it.data?.toString() == "\"resolve-token\"" }) {
        CodeAction().apply {
          title = "Multiple edits"
          edit = WorkspaceEdit(mapOf(
            fileUri to listOf(
              TextEdit(Range(Position(2, 0), Position(2, 1)), "C\rD\r\n"), // replace '3' with "C\nD\n" (line breaks will be normalized)
              TextEdit(Range(Position(0, 0), Position(1, 0)), ""), // delete first line
              TextEdit(Range(Position(1, 0), Position(1, 0)), "A"), // write A
              TextEdit(Range(Position(1, 0), Position(1, 0)), "B"), // write B in the same position
            )
          ))
        }
      }

      codeInsightFixture.launchAction("Multiple edits")
      serverSession.awaitExpected()
      codeInsightFixture.checkResult("AB2\nC\nD\n\n4")
    }

    @Test
    fun `preferred intentions come first and ties keep server order`() = timeoutRunBlocking {
      val virtualFile = codeInsightFixture.configureByText("preferredIntentions.txt", "hello world").virtualFile
      awaitFileOpenedByLspServer(project, virtualFile)
      val serverSession = fakeLspIntegration.serverSession(virtualFile)
      val fileUri = serverSession.fileUri(virtualFile)

      val capabilities = serverSession.receivedRequests(serverSession.INITIALIZE).single().capabilities
      assertEquals(true, capabilities.textDocument.codeAction.isPreferredSupport)

      val codeActionRequest = serverSession.expectRequest(serverSession.CODE_ACTION, { it.textDocument.uri == fileUri }) {
        listOf("Third" to null, "First" to true, "Fourth" to false, "Second" to true).map { (actionTitle, preferred) ->
          Either.forRight(CodeAction().apply {
            title = actionTitle
            isPreferred = preferred
            edit = WorkspaceEdit(mapOf(fileUri to listOf(TextEdit(Range(Position(0, 0), Position(0, 5)), actionTitle))))
          })
        }
      }

      val intentions = codeInsightFixture.availableIntentions
      codeActionRequest.await()

      val lspIntentionTexts = intentions.filter { it.familyName == LspBundle.message("intention.family.name") }.map { it.text }
      assertEquals(listOf("First", "Second", "Third", "Fourth"), lspIntentionTexts)
    }

    @Test
    fun `an intention has no submenu`() = timeoutRunBlocking {
      val virtualFile = codeInsightFixture.configureByText("noSubmenu.txt", "hello world").virtualFile
      awaitFileOpenedByLspServer(project, virtualFile)
      val serverSession = fakeLspIntegration.serverSession(virtualFile)
      val fileUri = serverSession.fileUri(virtualFile)

      val codeActionRequest = serverSession.expectRequest(serverSession.CODE_ACTION, { it.textDocument.uri == fileUri }) {
        listOf(Either.forRight(CodeAction().apply {
          title = "Rewrite"
          edit = WorkspaceEdit(mapOf(fileUri to listOf(TextEdit(Range(Position(0, 0), Position(0, 5)), "Rewrite"))))
        }))
      }

      val intentions = codeInsightFixture.availableIntentions
      codeActionRequest.await()

      val lspIntention = intentions.single { it.familyName == LspBundle.message("intention.family.name") }
      val customizable = IntentionActionDelegate.unwrap(lspIntention) as CustomizableIntentionAction
      assertFalse(customizable.isShowSubmenu)
    }

    @Test
    fun `the intention popup shows every intention of the server in the server order`() = timeoutRunBlocking {
      val virtualFile = codeInsightFixture.configureByText("manyIntentions.txt", "hello world").virtualFile
      awaitFileOpenedByLspServer(project, virtualFile)
      val serverSession = fakeLspIntegration.serverSession(virtualFile)
      val fileUri = serverSession.fileUri(virtualFile)
      val actionTitles = (1..20).map { "Action $it" }

      val codeActionRequest = serverSession.expectRequest(serverSession.CODE_ACTION, { it.textDocument.uri == fileUri }) {
        actionTitles.map { actionTitle ->
          Either.forRight(CodeAction().apply {
            title = actionTitle
            edit = WorkspaceEdit(mapOf(fileUri to listOf(TextEdit(Range(Position(0, 0), Position(0, 5)), actionTitle))))
          })
        }
      }

      val intentions = codeInsightFixture.availableIntentions
      codeActionRequest.await()

      val lspIntentionTexts = intentions.filter { it.familyName == LspBundle.message("intention.family.name") }.map { it.text }
      assertEquals(actionTitles, lspIntentionTexts)
    }

    @Test
    fun `the intention popup gets no code actions when the LSP intention is off in the Settings`(
      @TestDisposable disposable: Disposable,
    ) = timeoutRunBlocking {
      val settingsEntryClassName = LspIntentionSettingsEntry::class.java.name
      val settingsEntry = IntentionManager.getInstance().availableIntentions.single {
        it is IntentionActionWrapper && it.implementationClassName == settingsEntryClassName
      }
      val settings = IntentionManagerSettings.getInstance()
      settings.setEnabled(settingsEntry, false)
      Disposer.register(disposable) { settings.setEnabled(settingsEntry, true) }

      assertIntentionPopupGetsNoCodeActions(fakeLspIntegration, "intentionOffInSettings.txt")
    }

    @Test
    fun `a document load of another project file during the request keeps the quick fix of the server`() = timeoutRunBlocking {
      // No daemon runs in this test: instantiate the pass registrar, so it assigns LspHighlightingApplier.GROUP_ID.
      TextEditorHighlightingPassRegistrar.getInstance(project)
      val virtualFile = codeInsightFixture.configureByText("load-during-request.txt", "hello world").virtualFile
      val document = codeInsightFixture.editor.document
      awaitFileOpenedByLspServer(project, virtualFile)
      val serverSession = fakeLspIntegration.serverSession(virtualFile)
      val fileUri = serverSession.fileUri(virtualFile)
      // Written to disk and not read yet, so the first load of its document stores its content in the VFS.
      val otherFile = withContext(Dispatchers.IO) {
        val path = Files.writeString(virtualFile.parent.toNioPath().resolve("loaded-during-request.txt"), "hello")
        LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path)!!
      }
      // Indexing of the new file must not run during the request: a write action would restart the read action
      // that waits for the answer, and the restart asks again.
      IndexingTestUtil.suspendUntilIndexesAreReady(project)

      serverSession.sendNotification(serverSession.PUBLISH_DIAGNOSTICS) {
        PublishDiagnosticsParams(
          fileUri,
          listOf(Diagnostic(Range(Position(0, 0), Position(0, 5)), "problem", DiagnosticSeverity.Error, "fake"))
        )
      }
      var quickFix: IntentionAction? = null
      waitUntilAssertSucceeds(message = "the diagnostic must reach the markup with its quick fixes") {
        quickFix = errorHighlight(document)?.findRegisteredQuickFix { descriptor, _ -> descriptor.action }
        assertNotNull(quickFix)
      }
      val requestArrived = CompletableDeferred<Unit>()
      val answerAllowed = CompletableDeferred<Unit>()
      // the only expected request: a second one fails the test
      serverSession.expectRequest(serverSession.CODE_ACTION, {
        it.textDocument.uri == fileUri && it.context.only == listOf(CodeActionKind.QuickFix)
      }) {
        requestArrived.complete(Unit)
        answerAllowed.await()
        listOf(Either.forRight(CodeAction().apply {
          title = "Fix the problem"
          kind = CodeActionKind.QuickFix
          edit = WorkspaceEdit(mapOf(fileUri to listOf(TextEdit(Range(Position(0, 0), Position(0, 5)), "fixed"))))
        }))
      }
      // A quick fix asks the server for its code action on the first `getText()` call, and only in a background thread.
      val text = async(Dispatchers.IO) { readAction { quickFix!!.text } }
      requestArrived.await()
      val vfsModificationCount = VirtualFileManager.getInstance().modificationCount
      readAction { FileDocumentManager.getInstance().getDocument(otherFile) }
      assertNotEquals(vfsModificationCount, VirtualFileManager.getInstance().modificationCount,
                      "the first load of the document must write to the VFS")
      answerAllowed.complete(Unit)

      assertEquals("Fix the problem", text.await())
      serverSession.awaitExpected()
    }

    @Test
    @TestFor(issues = ["IJPL-260514"])
    fun `an intention action edits a file in an excluded folder`() = timeoutRunBlocking {
      val excludedFile = codeInsightFixture.addFileToProject("excluded/target.txt", "hello").virtualFile
      val excludedDir = excludedFile.parent
      edtWriteAction { PsiTestUtil.addExcludedRoot(module, excludedDir) }
      try {
        val virtualFile = codeInsightFixture.configureByText("editsExcluded.txt", "hello world").virtualFile
        awaitFileOpenedByLspServer(project, virtualFile)
        val serverSession = fakeLspIntegration.serverSession(virtualFile)
        val fileUri = serverSession.fileUri(virtualFile)
        val excludedFileUri = serverSession.fileUri(excludedFile)

        serverSession.expectRequest(serverSession.CODE_ACTION, { it.textDocument.uri == fileUri }) {
          listOf(Either.forRight(CodeAction().apply {
            title = "Edit the excluded file"
            edit = WorkspaceEdit(mapOf(excludedFileUri to listOf(TextEdit(Range(Position(0, 0), Position(0, 5)), "bye"))))
          }))
        }

        codeInsightFixture.launchAction("Edit the excluded file")
        serverSession.awaitExpected()
        assertEquals("bye", readAction { FileDocumentManager.getInstance().getDocument(excludedFile)!!.text })
      }
      finally {
        edtWriteAction { PsiTestUtil.removeExcludedRoot(module, excludedDir) }
      }
    }
  }

  @Nested
  inner class WithIntentionPopupFilter {
    private val fakeLspIntegration by projectFixture.fakeLspIntegrationFixture(
      lspCustomization = object : LspCustomization() {
        override val codeActionsCustomizer = object : LspCodeActionsSupport() {
          override fun showInIntentionPopup(lspClient: LspClient, codeAction: CodeAction): Boolean =
            codeAction.kind?.startsWith(CodeActionKind.RefactorExtract) != true
        }
      },
      configureServerCapabilities = {
        codeActionProvider = Either.forRight(CodeActionOptions().apply {
          codeActionKinds = listOf(CodeActionKind.Refactor, CodeActionKind.RefactorExtract)
        })
      },
    )

    @Test
    fun `the intention popup skips the code actions that the customizer offers in another place`() = timeoutRunBlocking {
      val virtualFile = codeInsightFixture.configureByText("intentionPopupFilter.txt", "hello world").virtualFile
      awaitFileOpenedByLspServer(project, virtualFile)
      val serverSession = fakeLspIntegration.serverSession(virtualFile)
      val fileUri = serverSession.fileUri(virtualFile)

      val codeActionRequest = serverSession.expectRequest(serverSession.CODE_ACTION, { it.textDocument.uri == fileUri }) {
        listOf("Rewrite" to CodeActionKind.RefactorRewrite, "Extract method" to "${CodeActionKind.RefactorExtract}.function").map { (actionTitle, actionKind) ->
          Either.forRight(CodeAction().apply {
            title = actionTitle
            kind = actionKind
            edit = WorkspaceEdit(mapOf(fileUri to listOf(TextEdit(Range(Position(0, 0), Position(0, 5)), actionTitle))))
          })
        }
      }

      val intentions = codeInsightFixture.availableIntentions
      codeActionRequest.await()

      val lspIntentionTexts = intentions.filter { it.familyName == LspBundle.message("intention.family.name") }.map { it.text }
      assertEquals(listOf("Rewrite"), lspIntentionTexts)
    }
  }

  @Nested
  inner class DynamicRegistration {
    private val fakeLspIntegration by projectFixture.fakeLspIntegrationFixture()

    @Test
    fun `dynamic registration exposes the preferred fix even when it arrives ninth`() = timeoutRunBlocking {
      // No daemon runs in this test: instantiate the pass registrar, so it assigns LspHighlightingApplier.GROUP_ID.
      TextEditorHighlightingPassRegistrar.getInstance(project)
      val virtualFile = codeInsightFixture.configureByText("preferredQuickFix.txt", "hello world").virtualFile
      val document = codeInsightFixture.editor.document
      awaitFileOpenedByLspServer(project, virtualFile)
      val serverSession = fakeLspIntegration.serverSession(virtualFile)
      val fileUri = serverSession.fileUri(virtualFile)

      serverSession.sendNotification(serverSession.PUBLISH_DIAGNOSTICS) {
        PublishDiagnosticsParams(
          fileUri,
          listOf(Diagnostic(Range(Position(0, 0), Position(0, 5)), "problem", DiagnosticSeverity.Error, "fake"))
        )
      }
      var highlight: HighlightInfo? = null
      waitUntilAssertSucceeds(message = "the diagnostic must reach the markup") {
        highlight = errorHighlight(document)
        assertNotNull(highlight)
      }
      assertNull(highlight!!.findRegisteredQuickFix { descriptor, _ -> descriptor.action },
                 "no quick fixes before the registration")

      serverSession.expectRequest(serverSession.CODE_ACTION, {
        it.textDocument.uri == fileUri && it.context.only == listOf(CodeActionKind.QuickFix)
      }) {
        (1..9).map { index ->
          Either.forRight(CodeAction("Fix $index").apply {
            kind = CodeActionKind.QuickFix
            isPreferred = index == 9
            edit = WorkspaceEdit()
          })
        }
      }
      serverSession.sendRequest(serverSession.REGISTER_CAPABILITY) {
        RegistrationParams(listOf(Registration("code-actions", "textDocument/codeAction", CodeActionRegistrationOptions().apply {
          codeActionKinds = listOf(CodeActionKind.QuickFix)
        })))
      }

      var quickFix: IntentionAction? = null
      waitUntilAssertSucceeds(message = "the registration must add the quick fix to the diagnostic on screen") {
        quickFix = errorHighlight(document)?.findRegisteredQuickFix { descriptor, _ -> descriptor.action }
        assertNotNull(quickFix)
      }
      // A quick fix asks the server for its code action on the first `getText()` call, and only in a background thread.
      val quickFixText = withContext(Dispatchers.IO) { readAction { quickFix!!.text } }
      serverSession.awaitExpected()

      assertEquals("Fix 9", quickFixText)
    }

    @Suppress("AssertBetweenInconvertibleTypes") // Qodana bug
    @Test
    fun `intentions do not request code actions when the dynamic registration lists only quick fixes`() = timeoutRunBlocking {
      val virtualFile = codeInsightFixture.configureByText("test.txt", "hello world").virtualFile
      awaitFileOpenedByLspServer(project, virtualFile)
      val serverSession = fakeLspIntegration.serverSession(virtualFile)
      val fileUri = serverSession.fileUri(virtualFile)
      serverSession.sendRequest(serverSession.REGISTER_CAPABILITY) {
        RegistrationParams(listOf(Registration("code-actions", "textDocument/codeAction", CodeActionRegistrationOptions().apply {
          codeActionKinds = listOf(CodeActionKind.QuickFix)
        })))
      }

      // The intentions list asks the server for code actions synchronously.
      codeInsightFixture.availableIntentions

      // An intention request has no `only` filter. A quick fix request has `only = [quickfix]`.
      val intentionRequests = serverSession.receivedRequests(serverSession.CODE_ACTION).filter {
        it.textDocument.uri == fileUri && it.context.only == null
      }
      assertEquals(emptyList<Any>(), intentionRequests, "Expected no intention request for a registration that lists only quick fixes")
    }

    @Test
    fun `intentions work with a dynamic registration only`() = timeoutRunBlocking {
      val virtualFile = codeInsightFixture.configureByText("test.txt", "hello world").virtualFile
      awaitFileOpenedByLspServer(project, virtualFile)
      val serverSession = fakeLspIntegration.serverSession(virtualFile)
      val fileUri = serverSession.fileUri(virtualFile)
      serverSession.sendRequest(serverSession.REGISTER_CAPABILITY) {
        RegistrationParams(listOf(Registration("code-actions", "textDocument/codeAction", CodeActionRegistrationOptions().apply {
          codeActionKinds = listOf(CodeActionKind.Refactor)
        })))
      }

      serverSession.expectRequest(serverSession.CODE_ACTION, { it.textDocument.uri == fileUri }) {
        listOf(Either.forRight(CodeAction().apply {
          title = "Replace hello"
          kind = CodeActionKind.Refactor
          edit = WorkspaceEdit(mapOf(fileUri to listOf(TextEdit(Range(Position(0, 0), Position(0, 5)), "bye"))))
        }))
      }

      codeInsightFixture.launchAction("Replace hello")
      serverSession.awaitExpected()
      codeInsightFixture.checkResult("bye world")
    }

    @Test
    fun `code action resolve uses the resolve provider of the dynamic registration`() = timeoutRunBlocking {
      val virtualFile = codeInsightFixture.configureByText("test.txt", "hello world").virtualFile
      awaitFileOpenedByLspServer(project, virtualFile)
      val serverSession = fakeLspIntegration.serverSession(virtualFile)
      val fileUri = serverSession.fileUri(virtualFile)
      serverSession.sendRequest(serverSession.REGISTER_CAPABILITY) {
        RegistrationParams(listOf(Registration("code-actions", "textDocument/codeAction", CodeActionRegistrationOptions().apply {
          resolveProvider = true
        })))
      }

      serverSession.expectRequest(serverSession.CODE_ACTION, { it.textDocument.uri == fileUri }) {
        listOf(Either.forRight(CodeAction().apply {
          title = "Replace hello"
          data = "resolve-token"
        }))
      }
      serverSession.expectRequest(serverSession.CODE_ACTION_RESOLVE, { it.data?.toString() == "\"resolve-token\"" }) {
        CodeAction().apply {
          title = "Replace hello"
          edit = WorkspaceEdit(mapOf(fileUri to listOf(TextEdit(Range(Position(0, 0), Position(0, 5)), "bye"))))
        }
      }

      codeInsightFixture.launchAction("Replace hello")
      serverSession.awaitExpected()
      codeInsightFixture.checkResult("bye world")
    }

    @Suppress("AssertBetweenInconvertibleTypes") // Qodana bug
    @Test
    fun `code action resolve is not sent when the dynamic registration has no resolve provider`() = timeoutRunBlocking {
      val virtualFile = codeInsightFixture.configureByText("test.txt", "hello world").virtualFile
      awaitFileOpenedByLspServer(project, virtualFile)
      val serverSession = fakeLspIntegration.serverSession(virtualFile)
      val fileUri = serverSession.fileUri(virtualFile)
      serverSession.sendRequest(serverSession.REGISTER_CAPABILITY) {
        RegistrationParams(listOf(Registration("code-actions", "textDocument/codeAction", CodeActionRegistrationOptions())))
      }

      // The action has no edit, so the client needs a resolve. The command keeps the action available without the resolve.
      val codeAction = CodeAction().apply {
        title = "Run the command"
        data = "resolve-token"
        command = Command("Run the command", "run")
      }
      val codeActionRequest = serverSession.expectRequest(serverSession.CODE_ACTION, { it.textDocument.uri == fileUri }) {
        listOf(Either.forRight(codeAction))
      }

      // `isAvailable()` decides about the resolve and sends it synchronously, before the list is ready.
      val intentions = codeInsightFixture.availableIntentions
      codeActionRequest.await()

      assertTrue(intentions.any { it.text == "Run the command" }, "Expected the action in the intentions list")
      assertEquals(emptyList<Any>(), serverSession.receivedRequests(serverSession.CODE_ACTION_RESOLVE),
                   "Expected no codeAction/resolve when the server does not support it")
    }
  }

  @Nested
  inner class ShouldAskServerForQuickFixesFalse {
    private val fakeLspIntegration by codeActionsIntegrationFixture(object : LspCodeActionsSupport() {
      override fun shouldAskServerForQuickFixes(file: VirtualFile): Boolean = false
    })

    @Test
    fun `a diagnostic gets no quick fixes when the customizer declines the file`() = timeoutRunBlocking {
      assertDiagnosticGetsNoQuickFixes(fakeLspIntegration, "quickFixesDeclined.txt")
    }
  }

  @Nested
  inner class QuickFixesSupportFalse {
    private val fakeLspIntegration by codeActionsIntegrationFixture(object : LspCodeActionsSupport() {
      @Suppress("OVERRIDE_DEPRECATION")
      override val quickFixesSupport: Boolean = false
    })

    @Test
    fun `a diagnostic gets no quick fixes when the customizer turns off quickFixesSupport`() = timeoutRunBlocking {
      assertDiagnosticGetsNoQuickFixes(fakeLspIntegration, "quickFixesSupportOff.txt")
    }
  }

  @Nested
  inner class ShouldAskServerForIntentionActionsFalse {
    private val fakeLspIntegration by codeActionsIntegrationFixture(object : LspCodeActionsSupport() {
      override fun shouldAskServerForIntentionActions(file: VirtualFile): Boolean = false
    })

    @Test
    fun `the intention popup gets no code actions when the customizer declines the file`() = timeoutRunBlocking {
      assertIntentionPopupGetsNoCodeActions(fakeLspIntegration, "intentionActionsDeclined.txt")
    }
  }

  @Nested
  inner class IntentionActionsSupportFalse {
    private val fakeLspIntegration by codeActionsIntegrationFixture(object : LspCodeActionsSupport() {
      @Suppress("OVERRIDE_DEPRECATION")
      override val intentionActionsSupport: Boolean = false
    })

    @Test
    fun `the intention popup gets no code actions when the customizer turns off intentionActionsSupport`() = timeoutRunBlocking {
      assertIntentionPopupGetsNoCodeActions(fakeLspIntegration, "intentionActionsSupportOff.txt")
    }
  }

  private fun codeActionsIntegrationFixture(customizer: LspCodeActionsSupport) =
    projectFixture.fakeLspIntegrationFixture(
      lspCustomization = object : LspCustomization() {
        override val codeActionsCustomizer: LspCodeActionsCustomizer = customizer
      },
      configureServerCapabilities = {
        codeActionProvider = Either.forLeft(true)
      },
    )

  @Suppress("AssertBetweenInconvertibleTypes") // Qodana bug
  private suspend fun assertDiagnosticGetsNoQuickFixes(fakeLspIntegration: FakeLspIntegration, fileName: String) {
    // No daemon runs in this test: instantiate the pass registrar, so it assigns LspHighlightingApplier.GROUP_ID.
    TextEditorHighlightingPassRegistrar.getInstance(project)
    val virtualFile = codeInsightFixture.configureByText(fileName, "hello world").virtualFile
    val document = codeInsightFixture.editor.document
    awaitFileOpenedByLspServer(project, virtualFile)
    val serverSession = fakeLspIntegration.serverSession(virtualFile)
    val fileUri = serverSession.fileUri(virtualFile)

    serverSession.sendNotification(serverSession.PUBLISH_DIAGNOSTICS) {
      PublishDiagnosticsParams(
        fileUri,
        listOf(Diagnostic(Range(Position(0, 0), Position(0, 5)), "problem", DiagnosticSeverity.Error, "fake"))
      )
    }
    var highlight: HighlightInfo? = null
    waitUntilAssertSucceeds(message = "the diagnostic must reach the markup") {
      highlight = errorHighlight(document)
      assertNotNull(highlight)
    }

    assertNull(highlight!!.findRegisteredQuickFix { descriptor, _ -> descriptor.action }, "Expected no LSP quick fixes")
    assertEquals(emptyList<Any>(), serverSession.receivedRequests(serverSession.CODE_ACTION))
  }

  @Suppress("AssertBetweenInconvertibleTypes") // Qodana bug
  private suspend fun assertIntentionPopupGetsNoCodeActions(fakeLspIntegration: FakeLspIntegration, fileName: String) {
    val virtualFile = codeInsightFixture.configureByText(fileName, "hello world").virtualFile
    awaitFileOpenedByLspServer(project, virtualFile)
    val serverSession = fakeLspIntegration.serverSession(virtualFile)

    val intentions = codeInsightFixture.availableIntentions

    val lspIntentionTexts = intentions.filter { it.familyName == LspBundle.message("intention.family.name") }.map { it.text }
    assertEquals(emptyList<String>(), lspIntentionTexts)
    assertEquals(emptyList<Any>(), serverSession.receivedRequests(serverSession.CODE_ACTION))
  }

  private suspend fun errorHighlight(document: Document): HighlightInfo? = readAction {
    val markupModel = DocumentMarkupModel.forDocument(document, project, false) ?: return@readAction null
    markupModel.allHighlighters
      .mapNotNull { HighlightInfo.fromRangeHighlighter(it) }
      .singleOrNull { it.severity == HighlightSeverity.ERROR }
  }
}
