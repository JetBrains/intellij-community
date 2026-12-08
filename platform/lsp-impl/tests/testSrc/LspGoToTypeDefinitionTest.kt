// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.lsp

import com.intellij.codeInsight.navigation.CtrlMouseData
import com.intellij.codeInsight.navigation.getCtrlMouseData
import com.intellij.openapi.actionSystem.IdeActions.ACTION_GOTO_TYPE_DECLARATION
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.lsp.api.customization.LspCustomization
import com.intellij.platform.lsp.api.customization.LspGoToTypeDefinitionCustomizer
import com.intellij.platform.lsp.api.customization.LspGoToTypeDefinitionSupport
import com.intellij.platform.lsp.common.FakeLspServerSession
import com.intellij.platform.lsp.common.fakeLspIntegrationFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightFixture
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.eclipse.lsp4j.Location
import org.eclipse.lsp4j.LocationLink
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.ProgressParams
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.Registration
import org.eclipse.lsp4j.RegistrationParams
import org.eclipse.lsp4j.TypeDefinitionRegistrationOptions
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException
import org.eclipse.lsp4j.jsonrpc.messages.Either
import org.eclipse.lsp4j.jsonrpc.messages.ResponseError
import org.eclipse.lsp4j.jsonrpc.messages.ResponseErrorCode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test

/**
 * [textDocument/typeDefinition](https://microsoft.github.io/language-server-protocol/specification/#textDocument_typeDefinition)
 * behind [Go To Type Declaration][com.intellij.codeInsight.navigation.actions.GotoTypeDeclarationAction].
 */
@TestApplication
internal class LspGoToTypeDefinitionTest {
  companion object {
    private val tempDirFixture = tempPathFixture()
    private val projectFixture = projectFixture(tempDirFixture, openAfterCreation = true)
    private val project by projectFixture

    @Suppress("unused")
    private val moduleFixture = projectFixture.moduleFixture(tempDirFixture, addPathToSourceRoot = true)

    /** The type of `bar` at offsets 4..7 is declared as `foo` at offsets 0..3. */
    private const val TEXT: String = "foo b<caret>ar"
    private val TYPE_DEFINITION_RANGE: Range = Range(Position(0, 0), Position(0, 3))
    private val REFERENCE_RANGE: Range = Range(Position(0, 4), Position(0, 7))
    private const val OFFSET_IN_REFERENCE: Int = 5
  }

  private val codeInsightFixture by codeInsightFixture(projectFixture, tempDirFixture)

  /**
   * Each nested class declares its own fixture.
   * [DynamicRegistration] needs a server without the static type definition capability.
   */
  private fun typeDefinitionIntegrationFixture(lspCustomization: LspCustomization = LspCustomization()) =
    projectFixture.fakeLspIntegrationFixture(
      lspCustomization = lspCustomization,
      configureServerCapabilities = {
        typeDefinitionProvider = Either.forLeft(true)
      },
    )

  private fun FakeLspServerSession.expectTypeDefinition(fileUri: String, locationLinks: List<LocationLink>) =
    expectRequest(TYPE_DEFINITION, { it.textDocument.uri == fileUri && it.position == Position(0, OFFSET_IN_REFERENCE) }) {
      Either.forRight(locationLinks)
    }

  private fun typeDefinitionInThisFile(fileUri: String): List<LocationLink> =
    listOf(LocationLink(fileUri, TYPE_DEFINITION_RANGE, TYPE_DEFINITION_RANGE, REFERENCE_RANGE))

  @Nested
  inner class GoToTypeDeclarationAction {
    private val fakeLspIntegration by typeDefinitionIntegrationFixture()

    @Test
    fun `given type definition when go to type declaration is invoked then the caret moves to the type definition`() =
      timeoutRunBlocking {
        val virtualFile = codeInsightFixture.configureByText("test.txt", TEXT).virtualFile
        val serverSession = fakeLspIntegration.serverSession(virtualFile)
        val fileUri = serverSession.fileUri(virtualFile)
        serverSession.expectTypeDefinition(fileUri, typeDefinitionInThisFile(fileUri))

        withContext(Dispatchers.EDT) {
          codeInsightFixture.performEditorAction(ACTION_GOTO_TYPE_DECLARATION)
        }

        serverSession.awaitExpected()
        assertEquals(0, withContext(Dispatchers.EDT) { codeInsightFixture.caretOffset })
      }

    @Test
    fun `given no type definition when go to type declaration is invoked then the caret stays put`() = timeoutRunBlocking {
      val virtualFile = codeInsightFixture.configureByText("test.txt", TEXT).virtualFile
      val serverSession = fakeLspIntegration.serverSession(virtualFile)
      val fileUri = serverSession.fileUri(virtualFile)
      serverSession.expectTypeDefinition(fileUri, emptyList())

      withContext(Dispatchers.EDT) {
        codeInsightFixture.performEditorAction(ACTION_GOTO_TYPE_DECLARATION)
      }

      serverSession.awaitExpected()
      assertEquals(OFFSET_IN_REFERENCE, withContext(Dispatchers.EDT) { codeInsightFixture.caretOffset })
    }
  }

  @Nested
  inner class PartialResults {
    private val fakeLspIntegration by typeDefinitionIntegrationFixture()

    @Test
    fun `partial result chunks become the type definition when the final response is empty`() = timeoutRunBlocking {
      val virtualFile = codeInsightFixture.configureByText("test.txt", TEXT).virtualFile
      val serverSession = fakeLspIntegration.serverSession(virtualFile)
      val fileUri = serverSession.fileUri(virtualFile)
      serverSession.expectRequest(serverSession.TYPE_DEFINITION, { it.textDocument.uri == fileUri }) { params ->
        val token = checkNotNull(params.partialResultToken) { "the client sent no partialResultToken" }
        // One chunk with the `Location[]` payload and one with the `LocationLink[]` payload: the spec allows both.
        // Both carry the same type definition, so the action navigates instead of showing a chooser.
        serverSession.sendNotification(serverSession.PROGRESS) {
          ProgressParams(token, Either.forRight(listOf(Location(fileUri, TYPE_DEFINITION_RANGE))))
        }
        serverSession.sendNotification(serverSession.PROGRESS) {
          ProgressParams(token, Either.forRight(listOf(LocationLink(fileUri, TYPE_DEFINITION_RANGE, TYPE_DEFINITION_RANGE))))
        }
        // A server that streams the results returns an empty final response
        Either.forRight(emptyList())
      }

      withContext(Dispatchers.EDT) {
        codeInsightFixture.performEditorAction(ACTION_GOTO_TYPE_DECLARATION)
      }

      serverSession.awaitExpected()
      assertEquals(0, withContext(Dispatchers.EDT) { codeInsightFixture.caretOffset })
    }

    @Test
    fun `a type definition in a chunk and in the final response navigates once`() = timeoutRunBlocking {
      val virtualFile = codeInsightFixture.configureByText("test.txt", TEXT).virtualFile
      val serverSession = fakeLspIntegration.serverSession(virtualFile)
      val fileUri = serverSession.fileUri(virtualFile)
      serverSession.expectRequest(serverSession.TYPE_DEFINITION, { it.textDocument.uri == fileUri }) { params ->
        val token = checkNotNull(params.partialResultToken) { "the client sent no partialResultToken" }
        serverSession.sendNotification(serverSession.PROGRESS) {
          ProgressParams(token, Either.forRight(listOf(Location(fileUri, TYPE_DEFINITION_RANGE))))
        }
        // A misbehaving server repeats the streamed result in the final response
        Either.forLeft(listOf(Location(fileUri, TYPE_DEFINITION_RANGE)))
      }

      withContext(Dispatchers.EDT) {
        codeInsightFixture.performEditorAction(ACTION_GOTO_TYPE_DECLARATION)
      }

      // Two distinct targets would open a chooser and keep the caret. The caret moves only for the one deduped target.
      serverSession.awaitExpected()
      assertEquals(0, withContext(Dispatchers.EDT) { codeInsightFixture.caretOffset })
    }

    @Test
    fun `a server error keeps the type definition from the chunk that arrived`() = timeoutRunBlocking {
      val virtualFile = codeInsightFixture.configureByText("test.txt", TEXT).virtualFile
      val serverSession = fakeLspIntegration.serverSession(virtualFile)
      val fileUri = serverSession.fileUri(virtualFile)
      serverSession.expectRequest(serverSession.TYPE_DEFINITION, { it.textDocument.uri == fileUri }) { params ->
        val token = checkNotNull(params.partialResultToken) { "the client sent no partialResultToken" }
        serverSession.sendNotification(serverSession.PROGRESS) {
          ProgressParams(token, Either.forRight(listOf(Location(fileUri, TYPE_DEFINITION_RANGE))))
        }
        throw ResponseErrorException(ResponseError(ResponseErrorCode.RequestFailed, "the test error", null))
      }

      withContext(Dispatchers.EDT) {
        codeInsightFixture.performEditorAction(ACTION_GOTO_TYPE_DECLARATION)
      }

      serverSession.awaitExpected()
      assertEquals(0, withContext(Dispatchers.EDT) { codeInsightFixture.caretOffset })
    }
  }

  @Nested
  inner class CtrlShiftHover {
    private val fakeLspIntegration by typeDefinitionIntegrationFixture()

    private suspend fun ctrlShiftHover(offset: Int): CtrlMouseData? = readAction {
      getCtrlMouseData(ACTION_GOTO_TYPE_DECLARATION, codeInsightFixture.editor, codeInsightFixture.file, offset)
    }

    @Test
    fun `given type definition when hovering over the reference then its range is highlighted as a link`() = timeoutRunBlocking {
      val virtualFile = codeInsightFixture.configureByText("test.txt", TEXT).virtualFile
      val serverSession = fakeLspIntegration.serverSession(virtualFile)
      val fileUri = serverSession.fileUri(virtualFile)
      serverSession.expectTypeDefinition(fileUri, typeDefinitionInThisFile(fileUri))

      val data = ctrlShiftHover(OFFSET_IN_REFERENCE)

      serverSession.awaitExpected()
      assertNotNull(data, "Expected Ctrl+Shift+hover data for a reference with a type definition")
      assertEquals(listOf(TextRange(4, 7)), data!!.ranges)
      assertTrue(data.isNavigatable, "Expected the reference to be highlighted as a link")
    }

    @Test
    fun `given no type definition when hovering over the reference then nothing is highlighted`() = timeoutRunBlocking {
      val virtualFile = codeInsightFixture.configureByText("test.txt", TEXT).virtualFile
      val serverSession = fakeLspIntegration.serverSession(virtualFile)
      val fileUri = serverSession.fileUri(virtualFile)
      serverSession.expectTypeDefinition(fileUri, emptyList())

      val data = ctrlShiftHover(OFFSET_IN_REFERENCE)

      serverSession.awaitExpected()
      assertNull(data, "Expected no Ctrl+Shift+hover data when the server reports no type definition")
    }
  }

  @Nested
  inner class ShouldAskServerForTypeDefinitionsFalse {
    private val fakeLspIntegration by typeDefinitionIntegrationFixture(object : LspCustomization() {
      override val goToTypeDefinitionCustomizer: LspGoToTypeDefinitionCustomizer = object : LspGoToTypeDefinitionSupport() {
        override fun shouldAskServerForTypeDefinitions(file: VirtualFile): Boolean = false
      }
    })

    @Suppress("AssertBetweenInconvertibleTypes") // Qodana bug
    @Test
    fun `go to type declaration does not request a type definition when the customizer declines the file`() = timeoutRunBlocking {
      val virtualFile = codeInsightFixture.configureByText("test.txt", TEXT).virtualFile
      val serverSession = fakeLspIntegration.serverSession(virtualFile)

      withContext(Dispatchers.EDT) {
        codeInsightFixture.performEditorAction(ACTION_GOTO_TYPE_DECLARATION)
      }

      assertEquals(emptyList<Any>(), serverSession.receivedRequests(serverSession.TYPE_DEFINITION),
                   "Expected no textDocument/typeDefinition for a file that the customizer declines")
      assertEquals(OFFSET_IN_REFERENCE, withContext(Dispatchers.EDT) { codeInsightFixture.caretOffset })
    }
  }

  @Nested
  inner class DynamicRegistration {
    private val fakeLspIntegration by projectFixture.fakeLspIntegrationFixture()

    @Test
    fun `go to type declaration works with a dynamic registration only`() = timeoutRunBlocking {
      val virtualFile = codeInsightFixture.configureByText("test.txt", TEXT).virtualFile
      val serverSession = fakeLspIntegration.serverSession(virtualFile)
      val fileUri = serverSession.fileUri(virtualFile)
      serverSession.sendRequest(serverSession.REGISTER_CAPABILITY) {
        RegistrationParams(listOf(Registration("type-definition", "textDocument/typeDefinition", TypeDefinitionRegistrationOptions())))
      }
      serverSession.expectTypeDefinition(fileUri, typeDefinitionInThisFile(fileUri))

      withContext(Dispatchers.EDT) {
        codeInsightFixture.performEditorAction(ACTION_GOTO_TYPE_DECLARATION)
      }

      serverSession.awaitExpected()
      assertEquals(0, withContext(Dispatchers.EDT) { codeInsightFixture.caretOffset })
    }

    @Suppress("AssertBetweenInconvertibleTypes") // Qodana bug
    @Test
    fun `go to type declaration does not request a type definition without a dynamic registration`() = timeoutRunBlocking {
      val virtualFile = codeInsightFixture.configureByText("test.txt", TEXT).virtualFile
      val serverSession = fakeLspIntegration.serverSession(virtualFile)

      // The action asks the server synchronously.
      withContext(Dispatchers.EDT) {
        codeInsightFixture.performEditorAction(ACTION_GOTO_TYPE_DECLARATION)
      }

      assertEquals(emptyList<Any>(), serverSession.receivedRequests(serverSession.TYPE_DEFINITION),
                   "Expected no textDocument/typeDefinition without a registration")
      assertEquals(OFFSET_IN_REFERENCE, withContext(Dispatchers.EDT) { codeInsightFixture.caretOffset })
    }
  }
}
