// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.lsp

import com.intellij.codeInsight.TargetElementUtil
import com.intellij.codeInsight.navigation.GotoImplementationHandler
import com.intellij.codeInsight.navigation.GotoTargetHandler
import com.intellij.codeInsight.navigation.ImplementationSearcher
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.impl.NonBlockingReadActionImpl
import com.intellij.openapi.application.readAction
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.lsp.api.customization.LspCustomization
import com.intellij.platform.lsp.api.customization.LspGoToImplementationCustomizer
import com.intellij.platform.lsp.api.customization.LspGoToImplementationDisabled
import com.intellij.platform.lsp.api.customization.LspGoToImplementationSupport
import com.intellij.platform.lsp.common.UnansweredRequest
import com.intellij.platform.lsp.common.fakeLspIntegrationFixture
import com.intellij.platform.lsp.common.withPerformedAction
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightFixture
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.search.searches.DefinitionsScopedSearch
import com.intellij.testFramework.DumbModeTestUtils
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.common.waitUntilAssertSucceeds
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.util.Processor
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.eclipse.lsp4j.ConfigurationItem
import org.eclipse.lsp4j.ConfigurationParams
import org.eclipse.lsp4j.Location
import org.eclipse.lsp4j.LocationLink
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.ProgressParams
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException
import org.eclipse.lsp4j.jsonrpc.messages.Either
import org.eclipse.lsp4j.jsonrpc.messages.ResponseError
import org.eclipse.lsp4j.jsonrpc.messages.ResponseErrorCode
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertNotNull
import java.util.Collections
import kotlin.time.Duration.Companion.seconds

@TestApplication
internal class LspGoToImplementationTest {
  companion object {
    private val tempDirFixture = tempPathFixture()
    private val projectFixture = projectFixture(tempDirFixture, openAfterCreation = true)
    private val project by projectFixture

    @Suppress("unused")
    private val moduleFixture = projectFixture.moduleFixture(tempDirFixture, addPathToSourceRoot = true)
  }

  private val codeInsightFixture by codeInsightFixture(projectFixture, tempDirFixture)

  /**
   * Runs the same computation as the "Go To Implementation" action, without the target chooser popup.
   * The action gate in `LspImplementationDeclarationSearcher` reads the action from the thread context,
   * so [withPerformedAction] puts it there.
   */
  private suspend fun gotoImplementationData(): GotoTargetHandler.GotoData? {
    return withContext(Dispatchers.EDT) {
      withPerformedAction(IdeActions.ACTION_GOTO_IMPLEMENTATION) {
        GotoImplementationHandler().getSourceAndTargetElements(codeInsightFixture.editor, codeInsightFixture.file)
      }
    }
  }

  /**
   * Runs the search that fills the popup, `LspDefinitionsScopedSearcher` included, and feeds every target to [processor].
   * [gotoImplementationData] cannot check several targets: the first-batch searcher of the action stops at one element,
   * and only the background updater of the popup runs the full search. No fixture drives that updater, so a test of
   * several targets, of their order, or of a stopped search calls the search the way the updater does.
   */
  private suspend fun searchImplementationTargets(processor: Processor<in PsiElement>) {
    val source = withContext(Dispatchers.EDT) {
      withPerformedAction(IdeActions.ACTION_GOTO_IMPLEMENTATION) {
        TargetElementUtil.getInstance().findTargetElement(
          codeInsightFixture.editor, ImplementationSearcher.getFlags(), codeInsightFixture.editor.caretModel.offset)
      }
    }
    assertNotNull(source, "The LSP declaration searcher should provide the source element")
    readAction {
      DefinitionsScopedSearch.search(source).forEach(processor)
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
  inner class ImplementationSupported {
    private val fakeLspIntegration by projectFixture.fakeLspIntegrationFixture(
      configureServerCapabilities = {
        implementationProvider = Either.forLeft(true)
      },
    )

    @Test
    fun `server response as Location list becomes the navigation target`() = timeoutRunBlocking {
      // given
      val implFile = codeInsightFixture.addFileToProject("impl.txt", "class FooImpl : Foo").virtualFile
      val virtualFile = codeInsightFixture.configureByText("test.txt", "interface F<caret>oo").virtualFile
      val serverSession = fakeLspIntegration.serverSession(virtualFile)
      val fileUri = serverSession.fileUri(virtualFile)
      val implUri = serverSession.fileUri(implFile)

      serverSession.expectRequest(serverSession.IMPLEMENTATION, {
        it.textDocument.uri == fileUri && it.position == Position(0, 11)
      }) {
        Either.forLeft(listOf(Location(implUri, Range(Position(0, 6), Position(0, 13)))))
      }

      // when
      val gotoData = gotoImplementationData()

      // then
      assertNotNull(gotoData, "The action should get a source element and search for targets")
      assertEquals("Foo", (gotoData.source as PsiNamedElement).name, "The source element name is the word at the caret")
      assertEquals(1, gotoData.targets.size, "Actual targets: ${gotoData.targets.contentToString()}")
      val target = gotoData.targets[0]
      assertEquals(implFile, target.containingFile.virtualFile)
      assertEquals(6, target.textOffset, "Navigation should go to the start of the target selection range")
      assertNotNull(readAction { target.getIcon(0) }, "The popup row should show the target file icon")
      serverSession.awaitExpected()
    }

    @Test
    fun `caret at the end of the word sends the position inside the word`() = timeoutRunBlocking {
      // given
      val implFile = codeInsightFixture.addFileToProject("impl.txt", "class FooImpl : Foo").virtualFile
      val virtualFile = codeInsightFixture.configureByText("test.txt", "interface Foo<caret> {}").virtualFile
      val serverSession = fakeLspIntegration.serverSession(virtualFile)
      val fileUri = serverSession.fileUri(virtualFile)
      val implUri = serverSession.fileUri(implFile)

      // The platform adjusts the caret offset 13 to 12, the last character of `Foo`.
      serverSession.expectRequest(serverSession.IMPLEMENTATION, {
        it.textDocument.uri == fileUri && it.position == Position(0, 12)
      }) {
        Either.forLeft(listOf(Location(implUri, Range(Position(0, 6), Position(0, 13)))))
      }

      // when
      val gotoData = gotoImplementationData()

      // then
      assertNotNull(gotoData, "The action should work when the caret is right after the word")
      assertEquals("Foo", (gotoData.source as PsiNamedElement).name, "The source element name is the word before the caret")
      assertEquals(1, gotoData.targets.size, "Actual targets: ${gotoData.targets.contentToString()}")
      serverSession.awaitExpected()
    }

    @Test
    fun `server response as LocationLink list becomes the navigation target`() = timeoutRunBlocking {
      // given
      val implFile = codeInsightFixture.addFileToProject("impl.txt", "class FooImpl : Foo").virtualFile
      val virtualFile = codeInsightFixture.configureByText("test.txt", "interface F<caret>oo").virtualFile
      val serverSession = fakeLspIntegration.serverSession(virtualFile)
      val implUri = serverSession.fileUri(implFile)

      serverSession.expectRequest(serverSession.IMPLEMENTATION) {
        Either.forRight(listOf(LocationLink(implUri, Range(Position(0, 0), Position(0, 19)), Range(Position(0, 6), Position(0, 13)))))
      }

      // when
      val gotoData = gotoImplementationData()

      // then
      assertNotNull(gotoData)
      assertEquals(1, gotoData.targets.size, "Actual targets: ${gotoData.targets.contentToString()}")
      val target = gotoData.targets[0]
      assertEquals(implFile, target.containingFile.virtualFile)
      assertEquals(6, target.textOffset, "Navigation should go to the start of the target selection range")
      serverSession.awaitExpected()
    }

    /**
     * JetBrains Light holds every project in the dumb mode, see `UnifiedIdeDumbModeService`. The action is [com.intellij.openapi.project.DumbAware],
     * so the action system keeps it enabled there, and the index-free LSP search still answers.
     */
    @Test
    fun `the action works in the dumb mode`() = timeoutRunBlocking {
      assertTrue(ActionManager.getInstance().getAction(IdeActions.ACTION_GOTO_IMPLEMENTATION).isDumbAware,
                 "The action system disables an action that is not dumb aware for the whole dumb mode")

      val implFile = codeInsightFixture.addFileToProject("dumbImpl.txt", "class FooImpl : Foo").virtualFile
      val virtualFile = codeInsightFixture.configureByText("dumb.txt", "interface F<caret>oo").virtualFile
      val serverSession = fakeLspIntegration.serverSession(virtualFile)
      val implUri = serverSession.fileUri(implFile)

      serverSession.expectRequest(serverSession.IMPLEMENTATION) {
        Either.forLeft(listOf(Location(implUri, Range(Position(0, 6), Position(0, 13)))))
      }

      val token = DumbModeTestUtils.startEternalDumbModeTask(project)
      try {
        val gotoData = gotoImplementationData()

        assertNotNull(gotoData, "The action should get a source element in the dumb mode")
        assertEquals(1, gotoData.targets.size, "Actual targets: ${gotoData.targets.contentToString()}")
        assertEquals(implFile, gotoData.targets[0].containingFile.virtualFile)
      }
      finally {
        DumbModeTestUtils.endEternalDumbModeTaskAndWaitForSmartMode(project, token)
      }
      serverSession.awaitExpected()
    }

    @Test
    fun `partial result chunks become the navigation targets when the final response is empty`() = timeoutRunBlocking {
      val implFile1 = codeInsightFixture.addFileToProject("streamImpl1.txt", "class FooImpl1 : Foo").virtualFile
      val implFile2 = codeInsightFixture.addFileToProject("streamImpl2.txt", "class FooImpl2 : Foo").virtualFile
      val virtualFile = codeInsightFixture.configureByText("stream.txt", "interface F<caret>oo").virtualFile
      val serverSession = fakeLspIntegration.serverSession(virtualFile)
      val implUri1 = serverSession.fileUri(implFile1)
      val implUri2 = serverSession.fileUri(implFile2)

      serverSession.expectRequest(serverSession.IMPLEMENTATION) { params ->
        val token = checkNotNull(params.partialResultToken) { "the client sent no partialResultToken" }
        // One chunk with the `Location[]` payload and one with the `LocationLink[]` payload: the spec allows both
        serverSession.sendNotification(serverSession.PROGRESS) {
          ProgressParams(token, Either.forRight(listOf(Location(implUri1, Range(Position(0, 6), Position(0, 14))))))
        }
        serverSession.sendNotification(serverSession.PROGRESS) {
          ProgressParams(token, Either.forRight(listOf(
            LocationLink(implUri2, Range(Position(0, 0), Position(0, 20)), Range(Position(0, 6), Position(0, 14))))))
        }
        // A server that streams the results returns an empty final response
        Either.forLeft(emptyList())
      }

      val targets = Collections.synchronizedList(mutableListOf<PsiElement>())
      searchImplementationTargets(Processor { targets.add(it) })

      assertEquals(listOf(implFile1, implFile2), targets.map { it.containingFile.virtualFile },
                   "The targets should arrive in the chunk order")
      assertEquals(listOf(6, 6), targets.map { it.textOffset },
                   "Navigation should go to the start of the target selection range of each chunk")
      serverSession.awaitExpected()
    }

    @Test
    fun `a result in a chunk and in the final response becomes one navigation target`() = timeoutRunBlocking {
      val implFileA = codeInsightFixture.addFileToProject("dedupImplA.txt", "class FooImplA : Foo").virtualFile
      val implFileB = codeInsightFixture.addFileToProject("dedupImplB.txt", "class FooImplB : Foo").virtualFile
      val virtualFile = codeInsightFixture.configureByText("dedup.txt", "interface F<caret>oo").virtualFile
      val serverSession = fakeLspIntegration.serverSession(virtualFile)
      val locationA = Location(serverSession.fileUri(implFileA), Range(Position(0, 6), Position(0, 14)))
      val locationB = Location(serverSession.fileUri(implFileB), Range(Position(0, 6), Position(0, 14)))

      serverSession.expectRequest(serverSession.IMPLEMENTATION) { params ->
        val token = checkNotNull(params.partialResultToken) { "the client sent no partialResultToken" }
        serverSession.sendNotification(serverSession.PROGRESS) {
          ProgressParams(token, Either.forRight(listOf(locationA)))
        }
        // A misbehaving server repeats the streamed result in the final response
        Either.forLeft(listOf(locationA, locationB))
      }

      val targets = Collections.synchronizedList(mutableListOf<PsiElement>())
      searchImplementationTargets(Processor { targets.add(it) })

      assertEquals(listOf(implFileA, implFileB), targets.map { it.containingFile.virtualFile },
                   "The repeated result should reach the search once, the chunk first")
      serverSession.awaitExpected()
    }

    @Test
    fun `a server error keeps the targets from the chunks that arrived`() = timeoutRunBlocking {
      val implFile = codeInsightFixture.addFileToProject("errImpl.txt", "class FooImpl : Foo").virtualFile
      val virtualFile = codeInsightFixture.configureByText("err.txt", "interface F<caret>oo").virtualFile
      val serverSession = fakeLspIntegration.serverSession(virtualFile)
      val implUri = serverSession.fileUri(implFile)

      serverSession.expectRequest(serverSession.IMPLEMENTATION) { params ->
        val token = checkNotNull(params.partialResultToken) { "the client sent no partialResultToken" }
        serverSession.sendNotification(serverSession.PROGRESS) {
          ProgressParams(token, Either.forRight(listOf(Location(implUri, Range(Position(0, 6), Position(0, 13))))))
        }
        throw ResponseErrorException(ResponseError(ResponseErrorCode.RequestFailed, "the test error", null))
      }

      val gotoData = gotoImplementationData()

      assertNotNull(gotoData)
      assertEquals(1, gotoData.targets.size, "Actual targets: ${gotoData.targets.contentToString()}")
      assertEquals(implFile, gotoData.targets[0].containingFile.virtualFile)
      serverSession.awaitExpected()
    }

    @Test
    fun `a stopped search cancels the request on the server`() = timeoutRunBlocking(30.seconds) {
      val implFile = codeInsightFixture.addFileToProject("cancelImpl.txt", "class FooImpl : Foo").virtualFile
      val virtualFile = codeInsightFixture.configureByText("cancel.txt", "interface F<caret>oo").virtualFile
      val serverSession = fakeLspIntegration.serverSession(virtualFile)
      val implUri = serverSession.fileUri(implFile)

      val unanswered = UnansweredRequest()
      val tokenOfTheRequest = CompletableDeferred<Either<String, Int>>()
      serverSession.expectRequest(serverSession.IMPLEMENTATION) { params ->
        val token = checkNotNull(params.partialResultToken) { "the client sent no partialResultToken" }
        tokenOfTheRequest.complete(token)
        serverSession.sendNotification(serverSession.PROGRESS) {
          ProgressParams(token, Either.forRight(listOf(Location(implUri, Range(Position(0, 6), Position(0, 13))))))
        }
        unanswered.hold()
      }

      val processed = Collections.synchronizedList(mutableListOf<PsiElement>())
      // The search ends while the server still holds the final response: the element came from the chunk,
      // and the stopped processor acts as a closed popup
      searchImplementationTargets(Processor { element ->
        processed.add(element)
        false
      })
      assertEquals(1, processed.size, "The search should end after the processor stops it")

      waitUntilAssertSucceeds(message = "the client must cancel the abandoned request via $/cancelRequest") {
        assertTrue(unanswered.isCancelled)
      }

      // A late chunk must not reach the stopped search: its token is no longer registered
      serverSession.sendNotification(serverSession.PROGRESS) {
        ProgressParams(tokenOfTheRequest.getCompleted(), Either.forRight(listOf(Location(implUri, Range(Position(0, 0), Position(0, 1))))))
      }
      // The client answers a request on the thread that reads the notifications, so the answer proves that the chunk was handled
      serverSession.sendRequest(serverSession.CONFIGURATION) { ConfigurationParams(listOf(ConfigurationItem())) }
      assertEquals(1, processed.size, "A chunk of an unregistered token must not reach the processor")
    }
  }

  @Nested
  inner class ImplementationNotSupportedByServer {
    private val fakeLspIntegration by projectFixture.fakeLspIntegrationFixture()

    @Test
    fun `no request when the server has no implementation capability`() = timeoutRunBlocking {
      // given
      val virtualFile = codeInsightFixture.configureByText("test.txt", "interface F<caret>oo").virtualFile
      fakeLspIntegration.serverSession(virtualFile)

      // when
      val gotoData = gotoImplementationData()

      // then
      assertNull(gotoData, "The action should not get a source element in a plain text file")
    }
  }

  @Nested
  inner class ImplementationDisabledByCustomizer {
    private val fakeLspIntegration by projectFixture.fakeLspIntegrationFixture(
      lspCustomization = object : LspCustomization() {
        override val goToImplementationCustomizer: LspGoToImplementationCustomizer = LspGoToImplementationDisabled
      },
      configureServerCapabilities = {
        implementationProvider = Either.forLeft(true)
      },
    )

    @Test
    fun `no request when the customizer disables the feature`() = timeoutRunBlocking {
      // given
      val virtualFile = codeInsightFixture.configureByText("test.txt", "interface F<caret>oo").virtualFile
      fakeLspIntegration.serverSession(virtualFile)

      // when
      val gotoData = gotoImplementationData()

      // then
      assertNull(gotoData, "The action should not get a source element when the customizer disables the feature")
    }
  }

  @Nested
  inner class ShouldAskServerForImplementationsFalse {
    private val fakeLspIntegration by projectFixture.fakeLspIntegrationFixture(
      lspCustomization = object : LspCustomization() {
        override val goToImplementationCustomizer: LspGoToImplementationCustomizer = object : LspGoToImplementationSupport() {
          override fun shouldAskServerForImplementations(file: VirtualFile): Boolean = false
        }
      },
      configureServerCapabilities = {
        implementationProvider = Either.forLeft(true)
      },
    )

    @Test
    fun `no request when the customizer declines the file`() = timeoutRunBlocking {
      // given
      val virtualFile = codeInsightFixture.configureByText("test.txt", "interface F<caret>oo").virtualFile
      fakeLspIntegration.serverSession(virtualFile)

      // when
      val gotoData = gotoImplementationData()

      // then
      assertNull(gotoData, "The action should not get a source element when the customizer declines the file")
    }
  }
}
