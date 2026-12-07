// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.lsp

import com.intellij.openapi.application.EDT
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.lsp.api.LspClient
import com.intellij.platform.lsp.api.customization.LspCodeActionRunner
import com.intellij.platform.lsp.common.LspMethod
import com.intellij.platform.lsp.common.ServerSessionProtocolScope
import com.intellij.platform.lsp.common.fakeLspIntegrationFixture
import com.intellij.platform.lsp.impl.LspClientManagerImpl
import com.intellij.platform.lsp.testFramework.awaitFileOpenedByLspServer
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightFixture
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.ui.ChooserInterceptor
import com.intellij.ui.UiInterceptors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.eclipse.lsp4j.CodeAction
import org.eclipse.lsp4j.CodeActionOptions
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.TextEdit
import org.eclipse.lsp4j.WorkspaceEdit
import org.eclipse.lsp4j.jsonrpc.messages.Either
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

private const val ACCESSORS = "source.generate.accessors"
private const val GETTERS = "source.generate.accessors.getters"

@TestApplication
internal class LspCodeActionRunnerTest {
  companion object {
    private val tempDirFixture = tempPathFixture()
    private val projectFixture = projectFixture(tempDirFixture, openAfterCreation = true)
    private val project by projectFixture

    @Suppress("unused")
    private val moduleFixture = projectFixture.moduleFixture(tempDirFixture, addPathToSourceRoot = true)
  }

  private val codeInsightFixture by codeInsightFixture(projectFixture, tempDirFixture)

  /** The IDE asks for the code actions at the caret in the background, whatever the test checks. */
  private val allowAutomaticCodeActions: ServerSessionProtocolScope.() -> Set<LspMethod> = { DOCUMENT_SYNC + CODE_ACTION }

  private val fakeLspIntegration by projectFixture.fakeLspIntegrationFixture(
    configureServerCapabilities = {
      codeActionProvider = Either.forRight(CodeActionOptions().apply { codeActionKinds = listOf(ACCESSORS) })
    },
    allowUnmatched = allowAutomaticCodeActions,
  )

  @Test
  fun `a kind is supported when the server lists it or its parent kind`() = timeoutRunBlocking {
    val virtualFile = codeInsightFixture.configureByText("supported.txt", "foo bar").virtualFile
    awaitFileOpenedByLspServer(project, virtualFile)
    val runner = LspCodeActionRunner.getInstance()
    val client = clients(virtualFile).single()
    assertTrue(runner.supportsCodeActionKind(client, virtualFile, ACCESSORS))
    assertTrue(runner.supportsCodeActionKind(client, virtualFile, GETTERS))
    assertFalse(runner.supportsCodeActionKind(client, virtualFile, "source.generate.constructors"))
  }

  @Test
  fun `an exact kind takes no action of a child kind`() = timeoutRunBlocking {
    val virtualFile = codeInsightFixture.configureByText("exact.txt", "foo bar").virtualFile
    awaitFileOpenedByLspServer(project, virtualFile)
    expectAccessorActions(virtualFile)

    // one action is left, so it applies without a chooser
    withContext(Dispatchers.EDT) { run(virtualFile, exactKind = true) }

    fakeLspIntegration.serverSession(virtualFile).awaitExpected()
    codeInsightFixture.checkResult("accessors bar")
  }

  @Test
  fun `a kind takes the actions of its child kinds into the chooser`() = timeoutRunBlocking {
    val virtualFile = codeInsightFixture.configureByText("subtree.txt", "foo bar").virtualFile
    awaitFileOpenedByLspServer(project, virtualFile)
    expectAccessorActions(virtualFile)

    withContext(Dispatchers.EDT) {
      // the chooser keeps the order of the server, so the second item is the action of the child kind
      UiInterceptors.register(ChooserInterceptor(null, ".*") { choices -> choices[1] })
      run(virtualFile, exactKind = false)
    }

    fakeLspIntegration.serverSession(virtualFile).awaitExpected()
    codeInsightFixture.checkResult("getters bar")
  }

  private suspend fun expectAccessorActions(virtualFile: VirtualFile) {
    val serverSession = fakeLspIntegration.serverSession(virtualFile)
    val fileUri = serverSession.fileUri(virtualFile)
    serverSession.expectRequest(serverSession.CODE_ACTION, { it.textDocument.uri == fileUri && it.context.only == listOf(ACCESSORS) }) {
      listOf("Accessors" to ACCESSORS, "Getters" to GETTERS).map { (actionTitle, actionKind) ->
        Either.forRight(CodeAction(actionTitle).apply {
          kind = actionKind
          edit = WorkspaceEdit(mapOf(fileUri to listOf(TextEdit(Range(Position(0, 0), Position(0, 3)), actionTitle.lowercase()))))
        })
      }
    }
  }

  private fun run(virtualFile: VirtualFile, exactKind: Boolean) {
    LspCodeActionRunner.getInstance().requestAndApply(
      clients(virtualFile), codeInsightFixture.editor, virtualFile, listOf(ACCESSORS),
      progressTitle = "Generating", noActionsMessage = "No actions", popupTitle = "Choose", exactKind = exactKind,
    )
  }

  private fun clients(virtualFile: VirtualFile): List<LspClient> =
    LspClientManagerImpl.getInstanceImpl(project).getClientsWithThisFileOpen(virtualFile).toList()
}
