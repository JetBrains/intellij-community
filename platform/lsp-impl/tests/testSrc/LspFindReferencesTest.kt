// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.lsp

import com.intellij.find.actions.FindUsagesAction
import com.intellij.find.usages.api.Usage
import com.intellij.find.usages.api.UsageOptions
import com.intellij.find.usages.impl.AllSearchOptions
import com.intellij.find.usages.impl.DefaultUsageSearchParameters
import com.intellij.find.usages.impl.buildUsageViewQuery
import com.intellij.model.search.SearchService
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.editor.ex.util.EditorUtil
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.lsp.api.customization.LspCustomization
import com.intellij.platform.lsp.api.customization.LspFindReferencesCustomizer
import com.intellij.platform.lsp.api.customization.LspFindReferencesDisabled
import com.intellij.platform.lsp.api.customization.LspFindReferencesSupport
import com.intellij.platform.lsp.common.UnansweredRequest
import com.intellij.platform.lsp.common.fakeLspIntegrationFixture
import com.intellij.platform.lsp.common.nullResponse
import com.intellij.platform.lsp.impl.features.usages.LspSearchTarget
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightFixture
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.testFramework.DumbModeTestUtils
import com.intellij.testFramework.TestActionEvent
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.common.waitUntilAssertSucceeds
import com.intellij.testFramework.fixtures.impl.CodeInsightTestFixtureImpl
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.usages.UsageInfo2UsageAdapter
import com.intellij.usages.UsageViewManager
import com.intellij.usages.impl.UsageViewImpl
import com.intellij.util.IconUtil
import com.intellij.util.Processor
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.eclipse.lsp4j.ConfigurationItem
import org.eclipse.lsp4j.ConfigurationParams
import org.eclipse.lsp4j.Location
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.ProgressParams
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException
import org.eclipse.lsp4j.jsonrpc.messages.Either
import org.eclipse.lsp4j.jsonrpc.messages.ResponseError
import org.eclipse.lsp4j.jsonrpc.messages.ResponseErrorCode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import java.util.Collections
import kotlin.time.Duration.Companion.seconds

@TestApplication
internal class LspFindReferencesTest {
  companion object {
    private val tempDirFixture = tempPathFixture()
    private val projectFixture = projectFixture(tempDirFixture, openAfterCreation = true)

    @Suppress("unused")
    private val moduleFixture = projectFixture.moduleFixture(tempDirFixture, addPathToSourceRoot = true)
  }

  private val codeInsightFixture by codeInsightFixture(projectFixture, tempDirFixture)

  /** The search targets that the Find Usages and Show Usages actions get from the editor. */
  private suspend fun lspSearchTargets(): List<LspSearchTarget> = withContext(Dispatchers.EDT) {
    val dataContext = EditorUtil.getEditorDataContext(codeInsightFixture.editor)
    FindUsagesAction.SEARCH_TARGETS.getData(dataContext).orEmpty().filterIsInstance<LspSearchTarget>()
  }

  /**
   * Searches for the usages of the LSP search target at the caret, as Find Usages does, and returns the text of the usage view tree.
   * The project name in the text is replaced with `<project>`.
   */
  private suspend fun findUsages(): String {
    val target = lspSearchTargets().single()
    val text = withContext(Dispatchers.Default) { codeInsightFixture.getUsageViewTreeTextRepresentation(target) }
    return normalized(text)
  }

  /**
   * Runs the Find Usages action in the editor and returns the text of the usage view tree that the action opens.
   * The action opens no usage view when there are no usages, and jumps to the usage when there is one,
   * so give the server at least two usages, and use [findUsages] when there are none.
   */
  private suspend fun findUsagesUsingAction(): String = withContext(Dispatchers.Default) {
    codeInsightFixture.testFindUsagesUsingAction()
    val usageView = withContext(Dispatchers.EDT) {
      UsageViewManager.getInstance(codeInsightFixture.project).selectedUsageView as UsageViewImpl
    }
    normalized((codeInsightFixture as CodeInsightTestFixtureImpl).getUsageViewTreeTextRepresentation(usageView))
  }

  private fun normalized(usageViewText: String): String =
    usageViewText.replace(codeInsightFixture.project.name, "<project>").lines().joinToString("\n") { it.trimEnd() }.trimEnd()

  /** Updates the Find Usages action with the data context of the editor, as the IDE does before it shows the action. */
  private suspend fun isFindUsagesEnabled(): Boolean = withContext(Dispatchers.EDT) {
    val action = ActionManager.getInstance().getAction(IdeActions.ACTION_FIND_USAGES)
    val event = TestActionEvent.createTestEvent(action, EditorUtil.getEditorDataContext(codeInsightFixture.editor))
    ActionUtil.updateAction(action, event)
    event.presentation.isEnabled
  }

  @Nested
  inner class ReferencesSupported {
    private val fakeLspIntegration by projectFixture.fakeLspIntegrationFixture(
      configureServerCapabilities = {
        referencesProvider = Either.forLeft(true)
      },
    )

    @Test
    fun `usages in the open file and in a file not open in an editor are listed`() = timeoutRunBlocking {
      val otherFile = codeInsightFixture.addFileToProject("other.txt", "use world here").virtualFile
      val virtualFile = codeInsightFixture.configureByText("twoFiles.txt", "hello wor<caret>ld\nworld again").virtualFile
      val serverSession = fakeLspIntegration.serverSession(virtualFile)
      val fileUri = serverSession.fileUri(virtualFile)
      val otherUri = serverSession.fileUri(otherFile)

      serverSession.expectRequest(serverSession.REFERENCES, {
        it.textDocument.uri == fileUri && it.position == Position(0, 9) && it.context.isIncludeDeclaration
      }) {
        listOf(
          Location(fileUri, Range(Position(0, 6), Position(0, 11))),
          Location(fileUri, Range(Position(1, 0), Position(1, 5))),
          Location(otherUri, Range(Position(0, 4), Position(0, 9))),
        )
      }

      val usages = findUsagesUsingAction()

      serverSession.awaitExpected()
      assertEquals("""
        <root> (3)
         Targets
          twoFiles.txt:1:10
         Usages in Project Files (3)
          <project> (3)
            (3)
            other.txt (1)
             1use world here
            twoFiles.txt (2)
             1hello world
             2world again
      """.trimIndent(), usages)
    }

    @Test
    fun `locations in an unknown file or outside the document are skipped`() = timeoutRunBlocking {
      val virtualFile = codeInsightFixture.configureByText("skipped.txt", "hello wor<caret>ld\nworld").virtualFile
      val serverSession = fakeLspIntegration.serverSession(virtualFile)
      val fileUri = serverSession.fileUri(virtualFile)
      val unknownUri = fileUri.substringBeforeLast('/') + "/missing.txt"

      serverSession.expectRequest(serverSession.REFERENCES, { it.textDocument.uri == fileUri }) {
        listOf(
          Location(unknownUri, Range(Position(0, 0), Position(0, 5))),
          Location(fileUri, Range(Position(5, 0), Position(5, 3))),
          Location(fileUri, Range(Position(0, 6), Position(0, 11))),
          Location(fileUri, Range(Position(1, 0), Position(1, 5))),
        )
      }

      val usages = findUsagesUsingAction()

      serverSession.awaitExpected()
      assertEquals("""
        <root> (2)
         Targets
          skipped.txt:1:10
         Usages in Project Files (2)
          <project> (2)
            (2)
            skipped.txt (2)
             1hello world
             2world
      """.trimIndent(), usages)
    }

    @Test
    fun `null response gives no usages`() = timeoutRunBlocking {
      val virtualFile = codeInsightFixture.configureByText("nullResponse.txt", "hello wor<caret>ld").virtualFile
      val serverSession = fakeLspIntegration.serverSession(virtualFile)

      serverSession.expectRequest(serverSession.REFERENCES) { nullResponse() }

      val text = findUsages()

      serverSession.awaitExpected()
      assertEquals(noUsagesView("nullResponse.txt:1:10"), text)
    }

    @Test
    fun `empty response gives no usages`() = timeoutRunBlocking {
      val virtualFile = codeInsightFixture.configureByText("emptyResponse.txt", "hello wor<caret>ld").virtualFile
      val serverSession = fakeLspIntegration.serverSession(virtualFile)

      serverSession.expectRequest(serverSession.REFERENCES) { emptyList() }

      val text = findUsages()

      serverSession.awaitExpected()
      assertEquals(noUsagesView("emptyResponse.txt:1:10"), text)
    }

    @Test
    fun `error response gives no usages, and the next search asks again`() = timeoutRunBlocking {
      val virtualFile = codeInsightFixture.configureByText("errorResponse.txt", "hello wor<caret>ld\nworld").virtualFile
      val serverSession = fakeLspIntegration.serverSession(virtualFile)
      val fileUri = serverSession.fileUri(virtualFile)

      serverSession.expectRequest(serverSession.REFERENCES) {
        throw ResponseErrorException(ResponseError(ResponseErrorCode.InternalError, "references failed", null))
      }

      val textAfterError = findUsages()
      serverSession.awaitExpected()

      serverSession.expectRequest(serverSession.REFERENCES) {
        listOf(
          Location(fileUri, Range(Position(0, 6), Position(0, 11))),
          Location(fileUri, Range(Position(1, 0), Position(1, 5))),
        )
      }
      val usagesAfterRetry = findUsagesUsingAction()

      serverSession.awaitExpected()
      assertEquals(noUsagesView("errorResponse.txt:1:10"), textAfterError)
      assertEquals("""
        <root> (2)
         Targets
          errorResponse.txt:1:10
         Usages in Project Files (2)
          <project> (2)
            (2)
            errorResponse.txt (2)
             1hello world
             2world
      """.trimIndent(), usagesAfterRetry)
    }

    @Test
    fun `usage view shows the file name and the one-based position of the search target`() = timeoutRunBlocking {
      val virtualFile = codeInsightFixture.configureByText("presentation.txt", "hello\nwor<caret>ld\nworld").virtualFile
      val serverSession = fakeLspIntegration.serverSession(virtualFile)
      val fileUri = serverSession.fileUri(virtualFile)

      serverSession.expectRequest(serverSession.REFERENCES, { it.position == Position(1, 3) }) {
        listOf(
          Location(fileUri, Range(Position(1, 0), Position(1, 5))),
          Location(fileUri, Range(Position(2, 0), Position(2, 5))),
        )
      }

      val enabled = isFindUsagesEnabled()
      val text = findUsagesUsingAction()

      serverSession.awaitExpected()
      assertTrue(enabled, "Find Usages should be enabled at an LSP search target")
      assertEquals("""
        <root> (2)
         Targets
          presentation.txt:2:4
         Usages in Project Files (2)
          <project> (2)
            (2)
            presentation.txt (2)
             2world
             3world
      """.trimIndent(), text)
    }

    @Test
    fun `a usage row takes the icon of the file`() = timeoutRunBlocking {
      val virtualFile = codeInsightFixture.configureByText("rowIcon.txt", "hello wor<caret>ld\nworld").virtualFile
      val serverSession = fakeLspIntegration.serverSession(virtualFile)
      val fileUri = serverSession.fileUri(virtualFile)

      serverSession.expectRequest(serverSession.REFERENCES) {
        listOf(Location(fileUri, Range(Position(0, 6), Position(0, 11))))
      }

      // No fixture reads a row icon, so this builds the usage view query that the Show Usages popup runs
      val target = lspSearchTargets().single()
      val project = codeInsightFixture.project
      val allOptions = AllSearchOptions(UsageOptions.createOptions(GlobalSearchScope.projectScope(project)), textSearch = null)
      val usage = withContext(Dispatchers.Default) {
        buildUsageViewQuery(project, target, allOptions).findAll().single() as UsageInfo2UsageAdapter
      }

      serverSession.awaitExpected()
      val (rowIcon, fileIcon) = readAction {
        usage.updateCachedPresentation()
        usage.icon to IconUtil.computeFileIcon(virtualFile, 0, project)
      }
      assertEquals(fileIcon, rowIcon, "The usage row must take the icon of the file, because the usage element has no icon")
    }

    @Test
    fun `references are requested in the dumb mode`() = timeoutRunBlocking {
      val virtualFile = codeInsightFixture.configureByText("dumbMode.txt", "hello wor<caret>ld").virtualFile
      val serverSession = fakeLspIntegration.serverSession(virtualFile)
      val fileUri = serverSession.fileUri(virtualFile)

      serverSession.expectRequest(serverSession.REFERENCES, { it.textDocument.uri == fileUri }) {
        emptyList()
      }

      // The target must be dumb-aware: the dumb mode drops every other search target, and JetBrains Light never leaves it
      val searchTarget = lspSearchTargets().single()
      assertTrue(DumbService.isDumbAware(searchTarget))

      // SearchService applies the dumb filter to the searchers, so a non-dumb-aware LspUsageSearcher sends no request here
      val project = codeInsightFixture.project
      val params = DefaultUsageSearchParameters(project, searchTarget, GlobalSearchScope.projectScope(project))
      DumbModeTestUtils.runInDumbModeSynchronously(project) {
        SearchService.getInstance().searchParameters(params).forEach { true }
      }

      serverSession.awaitExpected()
    }
  }

  @Nested
  inner class PartialResults {
    private val fakeLspIntegration by projectFixture.fakeLspIntegrationFixture(
      configureServerCapabilities = {
        referencesProvider = Either.forLeft(true)
      },
    )

    @Test
    fun `partial result chunks become the usages when the final response is empty`() = timeoutRunBlocking {
      val otherFile = codeInsightFixture.addFileToProject("chunkOther.txt", "use world here").virtualFile
      val virtualFile = codeInsightFixture.configureByText("chunks.txt", "hello wor<caret>ld\nworld again").virtualFile
      val serverSession = fakeLspIntegration.serverSession(virtualFile)
      val fileUri = serverSession.fileUri(virtualFile)
      val otherUri = serverSession.fileUri(otherFile)

      serverSession.expectRequest(serverSession.REFERENCES) { params ->
        val token = checkNotNull(params.partialResultToken) { "the client sent no partialResultToken" }
        serverSession.sendNotification(serverSession.PROGRESS) {
          ProgressParams(token, Either.forRight(listOf(
            Location(fileUri, Range(Position(0, 6), Position(0, 11))),
            Location(fileUri, Range(Position(1, 0), Position(1, 5))))))
        }
        serverSession.sendNotification(serverSession.PROGRESS) {
          ProgressParams(token, Either.forRight(listOf(Location(otherUri, Range(Position(0, 4), Position(0, 9))))))
        }
        // A server that streams the results returns an empty final response
        emptyList()
      }

      val usages = findUsagesUsingAction()

      serverSession.awaitExpected()
      assertEquals("""
        <root> (3)
         Targets
          chunks.txt:1:10
         Usages in Project Files (3)
          <project> (3)
            (3)
            chunkOther.txt (1)
             1use world here
            chunks.txt (2)
             1hello world
             2world again
      """.trimIndent(), usages)
    }

    @Test
    fun `a reference in a chunk and in the final response becomes one usage`() = timeoutRunBlocking {
      val virtualFile = codeInsightFixture.configureByText("chunkDedupe.txt", "hello wor<caret>ld\nworld").virtualFile
      val serverSession = fakeLspIntegration.serverSession(virtualFile)
      val fileUri = serverSession.fileUri(virtualFile)
      val repeated = Location(fileUri, Range(Position(0, 6), Position(0, 11)))

      serverSession.expectRequest(serverSession.REFERENCES) { params ->
        val token = checkNotNull(params.partialResultToken) { "the client sent no partialResultToken" }
        serverSession.sendNotification(serverSession.PROGRESS) {
          ProgressParams(token, Either.forRight(listOf(repeated)))
        }
        // A misbehaving server repeats the streamed result in the final response
        listOf(repeated, Location(fileUri, Range(Position(1, 0), Position(1, 5))))
      }

      val usages = findUsagesUsingAction()

      serverSession.awaitExpected()
      assertEquals("""
        <root> (2)
         Targets
          chunkDedupe.txt:1:10
         Usages in Project Files (2)
          <project> (2)
            (2)
            chunkDedupe.txt (2)
             1hello world
             2world
      """.trimIndent(), usages)
    }

    @Test
    fun `a server error keeps the usages from the chunks that arrived`() = timeoutRunBlocking {
      val virtualFile = codeInsightFixture.configureByText("chunkError.txt", "hello wor<caret>ld\nworld").virtualFile
      val serverSession = fakeLspIntegration.serverSession(virtualFile)
      val fileUri = serverSession.fileUri(virtualFile)

      serverSession.expectRequest(serverSession.REFERENCES) { params ->
        val token = checkNotNull(params.partialResultToken) { "the client sent no partialResultToken" }
        serverSession.sendNotification(serverSession.PROGRESS) {
          ProgressParams(token, Either.forRight(listOf(
            Location(fileUri, Range(Position(0, 6), Position(0, 11))),
            Location(fileUri, Range(Position(1, 0), Position(1, 5))))))
        }
        throw ResponseErrorException(ResponseError(ResponseErrorCode.InternalError, "the test error", null))
      }

      val usages = findUsagesUsingAction()

      serverSession.awaitExpected()
      assertEquals("""
        <root> (2)
         Targets
          chunkError.txt:1:10
         Usages in Project Files (2)
          <project> (2)
            (2)
            chunkError.txt (2)
             1hello world
             2world
      """.trimIndent(), usages)
    }

    @Test
    fun `a stopped search cancels the request on the server`() = timeoutRunBlocking(30.seconds) {
      val virtualFile = codeInsightFixture.configureByText("chunkCancel.txt", "hello wor<caret>ld\nworld").virtualFile
      val serverSession = fakeLspIntegration.serverSession(virtualFile)
      val fileUri = serverSession.fileUri(virtualFile)

      val unanswered = UnansweredRequest()
      val tokenOfTheRequest = CompletableDeferred<Either<String, Int>>()
      serverSession.expectRequest(serverSession.REFERENCES) { params ->
        val token = checkNotNull(params.partialResultToken) { "the client sent no partialResultToken" }
        tokenOfTheRequest.complete(token)
        serverSession.sendNotification(serverSession.PROGRESS) {
          ProgressParams(token, Either.forRight(listOf(Location(fileUri, Range(Position(0, 6), Position(0, 11))))))
        }
        unanswered.hold()
      }

      // No fixture closes the usage popup after the first row. So this runs the search that the popup runs,
      // `LspUsageSearcher` included, and stops after the first usage, as a closed popup does.
      val searchTarget = lspSearchTargets().single()
      val project = codeInsightFixture.project
      val processed = Collections.synchronizedList(mutableListOf<Usage>())
      withContext(Dispatchers.Default) {
        val params = DefaultUsageSearchParameters(project, searchTarget, GlobalSearchScope.projectScope(project))
        SearchService.getInstance().searchParameters(params).forEach(Processor { usage ->
          processed.add(usage)
          false
        })
      }
      // The search ended while the server still holds the final response: the usage came from the chunk
      assertEquals(1, processed.size, "The search should end after the processor stops it")

      waitUntilAssertSucceeds(message = "the client must cancel the abandoned request via $/cancelRequest") {
        assertTrue(unanswered.isCancelled)
      }

      // A late chunk must not reach the stopped search: its token is no longer registered
      serverSession.sendNotification(serverSession.PROGRESS) {
        ProgressParams(tokenOfTheRequest.getCompleted(), Either.forRight(listOf(Location(fileUri, Range(Position(1, 0), Position(1, 5))))))
      }
      // The client answers a request on the thread that reads the notifications, so the answer proves that the chunk was handled
      serverSession.sendRequest(serverSession.CONFIGURATION) { ConfigurationParams(listOf(ConfigurationItem())) }
      assertEquals(1, processed.size, "A chunk of an unregistered token must not reach the processor")
    }
  }

  @Nested
  inner class ReferencesNotSupportedByServer {
    private val fakeLspIntegration by projectFixture.fakeLspIntegrationFixture()

    @Test
    fun `no search target when the server has no references capability`() = timeoutRunBlocking {
      val virtualFile = codeInsightFixture.configureByText("noCapability.txt", "hello wor<caret>ld").virtualFile
      fakeLspIntegration.serverSession(virtualFile)

      val enabled = isFindUsagesEnabled()

      assertFalse(enabled, "Find Usages should be disabled without an LSP search target")
    }
  }

  @Nested
  inner class ReferencesDisabledByCustomizer {
    private val fakeLspIntegration by projectFixture.fakeLspIntegrationFixture(
      lspCustomization = object : LspCustomization() {
        override val findReferencesCustomizer: LspFindReferencesCustomizer = LspFindReferencesDisabled
      },
      configureServerCapabilities = {
        referencesProvider = Either.forLeft(true)
      },
    )

    @Test
    fun `no search target when the customizer disables the feature`() = timeoutRunBlocking {
      val virtualFile = codeInsightFixture.configureByText("disabled.txt", "hello wor<caret>ld").virtualFile
      fakeLspIntegration.serverSession(virtualFile)

      val enabled = isFindUsagesEnabled()

      assertFalse(enabled, "Find Usages should be disabled without an LSP search target")
    }
  }

  @Nested
  inner class ShouldIncludeDeclarationFalse {
    private val fakeLspIntegration by projectFixture.fakeLspIntegrationFixture(
      lspCustomization = object : LspCustomization() {
        override val findReferencesCustomizer: LspFindReferencesCustomizer = object : LspFindReferencesSupport() {
          override fun shouldIncludeDeclaration(file: VirtualFile): Boolean = false
        }
      },
      configureServerCapabilities = {
        referencesProvider = Either.forLeft(true)
      },
    )

    @Test
    fun `the request asks for the references without the declaration`() = timeoutRunBlocking {
      val virtualFile = codeInsightFixture.configureByText("noDeclaration.txt", "hello wor<caret>ld\nworld").virtualFile
      val serverSession = fakeLspIntegration.serverSession(virtualFile)
      val fileUri = serverSession.fileUri(virtualFile)

      serverSession.expectRequest(serverSession.REFERENCES, { it.textDocument.uri == fileUri && !it.context.isIncludeDeclaration }) {
        listOf(Location(fileUri, Range(Position(1, 0), Position(1, 5))))
      }

      val usages = findUsages()

      serverSession.awaitExpected()
      assertEquals("""
        <root> (1)
         Targets
          noDeclaration.txt:1:10
         Usages (1)
          <project> (1)
            (1)
            noDeclaration.txt (1)
             2world
      """.trimIndent(), usages)
    }
  }

  @Nested
  inner class ShouldAskServerForReferencesFalse {
    private val fakeLspIntegration by projectFixture.fakeLspIntegrationFixture(
      lspCustomization = object : LspCustomization() {
        override val findReferencesCustomizer: LspFindReferencesCustomizer = object : LspFindReferencesSupport() {
          override fun shouldAskServerForReferences(file: VirtualFile): Boolean = false
        }
      },
      configureServerCapabilities = {
        referencesProvider = Either.forLeft(true)
      },
    )

    @Test
    fun `no search target when the customizer declines the file`() = timeoutRunBlocking {
      val virtualFile = codeInsightFixture.configureByText("declined.txt", "hello wor<caret>ld").virtualFile
      fakeLspIntegration.serverSession(virtualFile)

      val enabled = isFindUsagesEnabled()

      assertFalse(enabled, "Find Usages should be disabled without an LSP search target")
    }
  }
}

private fun noUsagesView(target: String): String = "<root> (0)\n Targets\n  $target"
