package com.intellij.platform.lsp

import com.intellij.formatting.service.FormattingService
import com.intellij.formatting.service.FormattingService.Feature
import com.intellij.lang.ImportOptimizer
import com.intellij.lang.LanguageImportStatements
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.fileTypes.PlainTextLanguage
import com.intellij.platform.lsp.common.fakeLspIntegrationFixture
import com.intellij.platform.lsp.testFramework.awaitFileOpenedByLspServer
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightFixture
import com.intellij.psi.PsiFile
import com.intellij.testFramework.DumbModeTestUtils
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import org.eclipse.lsp4j.ApplyWorkspaceEditParams
import org.eclipse.lsp4j.CodeAction
import org.eclipse.lsp4j.CodeActionKind
import org.eclipse.lsp4j.CodeActionOptions
import org.eclipse.lsp4j.CodeActionRegistrationOptions
import org.eclipse.lsp4j.Command
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.Registration
import org.eclipse.lsp4j.RegistrationParams
import org.eclipse.lsp4j.TextDocumentEdit
import org.eclipse.lsp4j.TextEdit
import org.eclipse.lsp4j.VersionedTextDocumentIdentifier
import org.eclipse.lsp4j.WorkspaceEdit
import org.eclipse.lsp4j.jsonrpc.messages.Either
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test

@TestApplication
class LspOptimizeImportsTest {
  companion object {
    private val tempDirFixture = tempPathFixture()
    private val projectFixture = projectFixture(tempDirFixture, openAfterCreation = true)
    private val project by projectFixture

    @Suppress("unused")
    private val moduleFixture = projectFixture.moduleFixture(tempDirFixture, addPathToSourceRoot = true)
  }

  private val codeInsightFixture by codeInsightFixture(projectFixture, tempDirFixture)

  @Nested
  inner class StaticRegistration {
    private val fakeLspIntegration by projectFixture.fakeLspIntegrationFixture(
      configureServerCapabilities = {
        val codeActionOptions = CodeActionOptions().apply {
          resolveProvider = true
          codeActionKinds = listOf(CodeActionKind.SourceFixAll, CodeActionKind.SourceOrganizeImports)
        }
        codeActionProvider = Either.forRight(codeActionOptions)
      }
    )

    @Test
    fun `action availability`() = timeoutRunBlocking {
      val otherOptimizer = object : ImportOptimizer {
        override fun supports(file: PsiFile): Boolean = file.name == "otherOptimizer.txt"
        override fun processFile(file: PsiFile): Runnable = Runnable {}
      }
      LanguageImportStatements.INSTANCE
        .addExplicitExtension(PlainTextLanguage.INSTANCE, otherOptimizer, codeInsightFixture.testRootDisposable)

      val lspFormattingService = FormattingService.EP_NAME.findByIdOrFromInstance("LspFormattingService", { null })!!

      val psiFile1 = codeInsightFixture.configureByText("otherOptimizer.txt", "")
      awaitFileOpenedByLspServer(project, psiFile1.virtualFile)
      assertFalse(lspFormattingService.canFormat(psiFile1, Feature.OPTIMIZE_IMPORTS))

      val psiFile2 = codeInsightFixture.configureByText("lspShouldWork.txt", "")
      awaitFileOpenedByLspServer(project, psiFile2.virtualFile)
      assertTrue(lspFormattingService.canFormat(psiFile2, Feature.OPTIMIZE_IMPORTS))
    }

    @Test
    fun `optimize imports with legacy changes format`() = timeoutRunBlocking {
      val virtualFile = codeInsightFixture.configureByText("test.txt", "Alpha Beta Gamma").virtualFile
      val serverSession = fakeLspIntegration.serverSession(virtualFile)
      val fileUri = serverSession.fileUri(virtualFile)

      serverSession.expectRequest(
        serverSession.CODE_ACTION,
        { it.textDocument.uri == fileUri && it.context.only?.contains(CodeActionKind.SourceOrganizeImports) == true },
      ) {
        listOf<Either<Command, CodeAction>>(
          Either.forRight(CodeAction().apply {
            title = "Organize Imports"
            kind = CodeActionKind.SourceOrganizeImports
            data = "resolve-token-1"
          })
        )
      }

      serverSession.expectRequest(serverSession.CODE_ACTION_RESOLVE, { it.data?.toString() == "\"resolve-token-1\"" }) {
        CodeAction().apply {
          title = "Organize Imports"
          kind = CodeActionKind.SourceOrganizeImports
          edit = WorkspaceEdit(mapOf(
            fileUri to listOf(
              TextEdit(Range(Position(0, 6), Position(0, 6)), "\n"),
              TextEdit(Range(Position(0, 11), Position(0, 11)), "\n")
            )
          ))
        }
      }

      codeInsightFixture.performEditorAction("OptimizeImports")
      codeInsightFixture.checkResult("Alpha \nBeta \nGamma")
    }

    /**
     * JetBrains Focus holds every project in the dumb mode, see `UnifiedIdeDumbModeService`.
     * The action and [com.intellij.platform.lsp.impl.features.formatter.LspImportOptimizer] are [com.intellij.openapi.project.DumbAware],
     * so the action stays enabled there and applies the edit of the server.
     */
    @Test
    fun `the action works in the dumb mode`() = timeoutRunBlocking {
      assertTrue(ActionManager.getInstance().getAction("OptimizeImports").isDumbAware,
                 "The action system disables an action that is not dumb aware for the whole dumb mode")

      val virtualFile = codeInsightFixture.configureByText("dumb.txt", "Alpha Beta").virtualFile
      val serverSession = fakeLspIntegration.serverSession(virtualFile)
      val fileUri = serverSession.fileUri(virtualFile)

      serverSession.expectRequest(
        serverSession.CODE_ACTION,
        { it.textDocument.uri == fileUri && it.context.only?.contains(CodeActionKind.SourceOrganizeImports) == true },
      ) {
        listOf<Either<Command, CodeAction>>(
          Either.forRight(CodeAction().apply {
            title = "Organize Imports"
            kind = CodeActionKind.SourceOrganizeImports
            edit = WorkspaceEdit(mapOf(fileUri to listOf(TextEdit(Range(Position(0, 5), Position(0, 6)), "\n"))))
          })
        )
      }

      val token = DumbModeTestUtils.startEternalDumbModeTask(project)
      try {
        codeInsightFixture.performEditorAction("OptimizeImports")
        codeInsightFixture.checkResult("Alpha\nBeta")
      }
      finally {
        DumbModeTestUtils.endEternalDumbModeTaskAndWaitForSmartMode(project, token)
      }
      serverSession.awaitExpected()
    }

    @Test
    fun `optimize imports with multiple code actions should be ignored`() = timeoutRunBlocking {
      val virtualFile = codeInsightFixture.configureByText("test.txt", "A B C D").virtualFile
      val serverSession = fakeLspIntegration.serverSession(virtualFile)
      val fileUri = serverSession.fileUri(virtualFile)

      serverSession.expectRequest(serverSession.CODE_ACTION, { it.textDocument.uri == fileUri }) {
        listOf<Either<Command, CodeAction>>(
          Either.forRight(CodeAction().apply { title = "First"; kind = CodeActionKind.SourceOrganizeImports; data = "t1" }),
          Either.forRight(CodeAction().apply { title = "Second"; kind = CodeActionKind.SourceOrganizeImports; data = "t2" })
        )
      }

      codeInsightFixture.performEditorAction("OptimizeImports")
      codeInsightFixture.checkResult("A B C D")
    }

    @Test
    fun `no code actions from the LSP server`() = timeoutRunBlocking {
      val virtualFile = codeInsightFixture.configureByText("test3.txt", "No imports to organize").virtualFile
      val serverSession = fakeLspIntegration.serverSession(virtualFile)
      val fileUri = serverSession.fileUri(virtualFile)

      serverSession.expectRequest(serverSession.CODE_ACTION, { it.textDocument.uri == fileUri }) {
        emptyList()
      }

      codeInsightFixture.performEditorAction("OptimizeImports")
      codeInsightFixture.checkResult("No imports to organize")
    }

    @Test
    fun `server returns CodeAction with Command that triggers applyEdit`() = timeoutRunBlocking {
      val virtualFile = codeInsightFixture.configureByText("cmd.txt", "Alpha Beta").virtualFile
      val serverSession = fakeLspIntegration.serverSession(virtualFile)
      val fileUri = serverSession.fileUri(virtualFile)

      serverSession.expectRequest(
        serverSession.CODE_ACTION,
        { it.textDocument.uri == fileUri && it.context.only?.contains(CodeActionKind.SourceOrganizeImports) == true },
      ) {
        // A code action with a `command` and without an `edit`: the client must execute the command.
        listOf<Either<Command, CodeAction>>(
          Either.forRight(CodeAction().apply {
            title = "Organize Imports"
            kind = CodeActionKind.SourceOrganizeImports
            command = Command("Organize Imports", "organizeImports")
          })
        )
      }

      // The code action has no `edit`, so the client resolves it before running the command
      serverSession.expectRequest(serverSession.CODE_ACTION_RESOLVE, { it.title == "Organize Imports" }) { it }

      // On `workspace/executeCommand`, the server sends a `workspace/applyEdit` request before returning the command response.
      // The client must return that edit from executeCommandExpectingWorkspaceEdit() and apply it.
      serverSession.expectRequest(serverSession.EXECUTE_COMMAND, { it.command == "organizeImports" }) {
        serverSession.sendRequest(serverSession.APPLY_EDIT) {
          ApplyWorkspaceEditParams(WorkspaceEdit(mapOf(
            fileUri to listOf(TextEdit(Range(Position(0, 0), Position(0, 0)), "X"))
          )))
        }
        "ok"
      }

      codeInsightFixture.performEditorAction("OptimizeImports")
      codeInsightFixture.checkResult("XAlpha Beta")
    }

    @Test
    fun `server returns CodeAction with Command that doesn't trigger applyEdit`() = timeoutRunBlocking {
      val virtualFile = codeInsightFixture.configureByText("cmd2.txt", "Alpha Beta").virtualFile
      val serverSession = fakeLspIntegration.serverSession(virtualFile)
      val fileUri = serverSession.fileUri(virtualFile)

      serverSession.expectRequest(
        serverSession.CODE_ACTION,
        { it.textDocument.uri == fileUri && it.context.only?.contains(CodeActionKind.SourceOrganizeImports) == true },
      ) {
        listOf<Either<Command, CodeAction>>(
          Either.forRight(CodeAction().apply {
            title = "Organize Imports"
            kind = CodeActionKind.SourceOrganizeImports
            command = Command("Organize Imports", "organizeImports")
          })
        )
      }

      serverSession.expectRequest(serverSession.CODE_ACTION_RESOLVE, { it.title == "Organize Imports" }) { it }

      serverSession.expectRequest(serverSession.EXECUTE_COMMAND, { it.command == "organizeImports" }) {
        "ok"
      }

      codeInsightFixture.performEditorAction("OptimizeImports")
      codeInsightFixture.checkResult("Alpha Beta")
    }

    @Test
    fun `server returns bare Command that triggers applyEdit`() = timeoutRunBlocking {
      val virtualFile = codeInsightFixture.configureByText("bareCommand.txt", "Alpha Beta").virtualFile
      val serverSession = fakeLspIntegration.serverSession(virtualFile)
      val fileUri = serverSession.fileUri(virtualFile)

      serverSession.expectRequest(
        serverSession.CODE_ACTION,
        { it.textDocument.uri == fileUri && it.context.only?.contains(CodeActionKind.SourceOrganizeImports) == true },
      ) {
        listOf<Either<Command, CodeAction>>(
          Either.forLeft(Command("Organize Imports", "organizeImports"))
        )
      }

      serverSession.expectRequest(serverSession.EXECUTE_COMMAND, { it.command == "organizeImports" }) {
        serverSession.sendRequest(serverSession.APPLY_EDIT) {
          ApplyWorkspaceEditParams(WorkspaceEdit(mapOf(
            fileUri to listOf(TextEdit(Range(Position(0, 0), Position(0, 0)), "X"))
          )))
        }
        "ok"
      }

      codeInsightFixture.performEditorAction("OptimizeImports")
      codeInsightFixture.checkResult("XAlpha Beta")
    }

    @Test
    fun `optimize imports - both modern and legacy edits present are ignored`() = timeoutRunBlocking {
      val virtualFile = codeInsightFixture.configureByText("both.txt", "Alpha Beta").virtualFile
      val serverSession = fakeLspIntegration.serverSession(virtualFile)
      val fileUri = serverSession.fileUri(virtualFile)

      serverSession.expectRequest(
        serverSession.CODE_ACTION,
        { it.textDocument.uri == fileUri && it.context.only?.contains(CodeActionKind.SourceOrganizeImports) == true },
      ) {
        listOf<Either<Command, CodeAction>>(
          Either.forRight(CodeAction().apply {
            title = "Organize Imports"
            kind = CodeActionKind.SourceOrganizeImports
            data = "resolve-both"
          })
        )
      }

      serverSession.expectRequest(serverSession.CODE_ACTION_RESOLVE, { it.data?.toString() == "\"resolve-both\"" }) {
        CodeAction().apply {
          title = "Organize Imports"
          kind = CodeActionKind.SourceOrganizeImports
          edit = WorkspaceEdit().apply {
            changes = mapOf(
              fileUri to listOf(
                TextEdit(Range(Position(0, 5), Position(0, 5)), "\n")
              )
            )
            documentChanges = listOf(
              Either.forLeft(
                TextDocumentEdit(
                  VersionedTextDocumentIdentifier(fileUri, null),
                  listOf(Either.forLeft(TextEdit(Range(Position(0, 0), Position(0, 1)), "Z")))
                )
              )
            )
          }
        }
      }

      codeInsightFixture.performEditorAction("OptimizeImports")
      codeInsightFixture.checkResult("Alpha Beta")
    }
  }

  @Nested
  inner class DynamicRegistration {
    private val fakeLspIntegration by projectFixture.fakeLspIntegrationFixture()

    @Test
    fun `a dynamic registration that lists organize imports enables the server import optimizer`() = timeoutRunBlocking {
      val lspFormattingService = FormattingService.EP_NAME.findByIdOrFromInstance("LspFormattingService") { null }!!
      val psiFile = codeInsightFixture.configureByText("test.txt", "")
      awaitFileOpenedByLspServer(project, psiFile.virtualFile)
      val serverSession = fakeLspIntegration.serverSession(psiFile.virtualFile)
      assertFalse(lspFormattingService.canFormat(psiFile, Feature.OPTIMIZE_IMPORTS), "no registration yet")

      serverSession.sendRequest(serverSession.REGISTER_CAPABILITY) {
        RegistrationParams(listOf(Registration("code-actions", "textDocument/codeAction", CodeActionRegistrationOptions().apply {
          codeActionKinds = listOf(CodeActionKind.SourceOrganizeImports)
        })))
      }
      assertTrue(lspFormattingService.canFormat(psiFile, Feature.OPTIMIZE_IMPORTS), "the registration lists the kind")
    }

    @Test
    fun `a dynamic registration that lists only the parent source kind does not enable the server import optimizer`() = timeoutRunBlocking {
      val lspFormattingService = FormattingService.EP_NAME.findByIdOrFromInstance("LspFormattingService") { null }!!
      val psiFile = codeInsightFixture.configureByText("test.txt", "")
      awaitFileOpenedByLspServer(project, psiFile.virtualFile)
      val serverSession = fakeLspIntegration.serverSession(psiFile.virtualFile)

      serverSession.sendRequest(serverSession.REGISTER_CAPABILITY) {
        RegistrationParams(listOf(Registration("code-actions", "textDocument/codeAction", CodeActionRegistrationOptions().apply {
          codeActionKinds = listOf(CodeActionKind.Source)
        })))
      }
      assertFalse(lspFormattingService.canFormat(psiFile, Feature.OPTIMIZE_IMPORTS), "`source` is a parent of `source.organizeImports`")
    }

    @Test
    fun `a dynamic registration without kinds does not enable the server import optimizer`() = timeoutRunBlocking {
      val lspFormattingService = FormattingService.EP_NAME.findByIdOrFromInstance("LspFormattingService") { null }!!
      val psiFile = codeInsightFixture.configureByText("test.txt", "")
      awaitFileOpenedByLspServer(project, psiFile.virtualFile)
      val serverSession = fakeLspIntegration.serverSession(psiFile.virtualFile)

      serverSession.sendRequest(serverSession.REGISTER_CAPABILITY) {
        RegistrationParams(listOf(Registration("code-actions", "textDocument/codeAction", CodeActionRegistrationOptions())))
      }
      assertFalse(lspFormattingService.canFormat(psiFile, Feature.OPTIMIZE_IMPORTS), "the registration lists no kinds")
    }
  }

  @Nested
  inner class StaticCodeActionProviderTrue {
    @Suppress("unused")
    private val fakeLspIntegration = projectFixture.fakeLspIntegrationFixture(
      configureServerCapabilities = { codeActionProvider = Either.forLeft(true) }
    )

    @Test
    fun `codeActionProvider true does not enable the server import optimizer`() = timeoutRunBlocking {
      val lspFormattingService = FormattingService.EP_NAME.findByIdOrFromInstance("LspFormattingService") { null }!!
      val psiFile = codeInsightFixture.configureByText("test.txt", "")
      awaitFileOpenedByLspServer(project, psiFile.virtualFile)
      assertFalse(lspFormattingService.canFormat(psiFile, Feature.OPTIMIZE_IMPORTS))
    }
  }

  @Nested
  inner class StaticCodeActionOptionsWithoutKinds {
    @Suppress("unused")
    private val fakeLspIntegration = projectFixture.fakeLspIntegrationFixture(
      configureServerCapabilities = { codeActionProvider = Either.forRight(CodeActionOptions()) }
    )

    @Test
    fun `code action options without kinds do not enable the server import optimizer`() = timeoutRunBlocking {
      val lspFormattingService = FormattingService.EP_NAME.findByIdOrFromInstance("LspFormattingService") { null }!!
      val psiFile = codeInsightFixture.configureByText("test.txt", "")
      awaitFileOpenedByLspServer(project, psiFile.virtualFile)
      assertFalse(lspFormattingService.canFormat(psiFile, Feature.OPTIMIZE_IMPORTS))
    }
  }
}
