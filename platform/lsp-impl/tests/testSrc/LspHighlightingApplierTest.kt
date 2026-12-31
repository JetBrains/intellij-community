package com.intellij.platform.lsp

import com.intellij.codeHighlighting.TextEditorHighlightingPassRegistrar
import com.intellij.codeInsight.daemon.DaemonCodeAnalyzer
import com.intellij.codeInsight.daemon.impl.DaemonCodeAnalyzerEx
import com.intellij.codeInsight.daemon.impl.HighlightInfo
import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.application.readAction
import com.intellij.openapi.application.writeAction
import com.intellij.openapi.command.writeCommandAction
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.ex.MarkupModelEx
import com.intellij.openapi.editor.ex.RangeHighlighterEx
import com.intellij.openapi.editor.impl.DocumentMarkupModel
import com.intellij.openapi.editor.impl.event.MarkupModelListener
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.ProperTextRange
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.lsp.common.FakeLspIntegration
import com.intellij.platform.lsp.common.FakeLspServerSession
import com.intellij.platform.lsp.common.fakeLspIntegrationFixture
import com.intellij.platform.lsp.impl.features.highlighting.LspHighlightingApplier
import com.intellij.platform.lsp.impl.features.highlighting.LspHighlightingPass
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightFixture
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiManager
import com.intellij.psi.impl.PsiDocumentManagerBase
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.common.waitUntilAssertSucceeds
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.eclipse.lsp4j.Diagnostic
import org.eclipse.lsp4j.DiagnosticSeverity
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.PublishDiagnosticsParams
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.Registration
import org.eclipse.lsp4j.RegistrationParams
import org.eclipse.lsp4j.SemanticTokens
import org.eclipse.lsp4j.SemanticTokensLegend
import org.eclipse.lsp4j.SemanticTokensWithRegistrationOptions
import org.eclipse.lsp4j.jsonrpc.messages.Either
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.milliseconds

/**
 * Covers the reactive apply path of [LspHighlightingApplier] and its races with [LspHighlightingPass].
 * No daemon runs here, so the markup changes only through [LspHighlightingApplier.scheduleHighlightingRefresh],
 * its debounced variant, and a pass that a test runs with [runPass].
 */
@TestApplication
internal class LspHighlightingApplierTest {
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
        semanticTokensProvider = SemanticTokensWithRegistrationOptions().apply {
          full = Either.forLeft(true)
          legend = SemanticTokensLegend(listOf("keyword"), emptyList())
        }
      },
    )

    @Test
    fun `local edit re-applies semantic token highlighters at adjusted offsets`(): Unit = timeoutRunBlocking {
      val session = openFileWithKeywordToken(fakeLspIntegration)
      val pendingPull = session.neverCompletingPull()
      try {
        writeCommandAction(project, "") {
          session.document.insertString(0, "xx")
        }
        waitUntilAssertSucceeds(message = "the token must re-apply at the edit-adjusted offsets") {
          assertEquals(listOf(TextRange(2, 7)), semanticTokenRanges(session.document))
        }
      }
      finally {
        pendingPull.cancel()
      }
    }

    @Test
    fun `edit burst coalesces into one collect`(): Unit = timeoutRunBlocking {
      val session = openFileWithKeywordToken(fakeLspIntegration)
      val pendingPull = session.neverCompletingPull()
      val applier = LspHighlightingApplier.getInstance(project)
      val collectCount = AtomicInteger()
      LspHighlightingApplier.editDebounceOverride = 500.milliseconds
      applier.afterCollectHook = { collectCount.incrementAndGet() }
      try {
        repeat(3) {
          writeCommandAction(project, "") {
            session.document.insertString(0, "x")
          }
        }
        // The highlighters follow the edits, so the offsets are right even before the refresh. Wait for the refresh itself.
        waitUntilAssertSucceeds(message = "the coalesced refresh must collect") {
          assertTrue(collectCount.get() >= 1)
        }
        waitUntilAssertSucceeds(message = "the coalesced refresh must apply the final offsets") {
          assertEquals(listOf(TextRange(3, 8)), semanticTokenRanges(session.document))
        }
        delay(500.milliseconds) // a second refresh would come within one more debounce window
        assertEquals(1, collectCount.get(), "the edit burst must coalesce into exactly one collect")
      }
      finally {
        LspHighlightingApplier.editDebounceOverride = null
        applier.afterCollectHook = null
        pendingPull.cancel()
      }
    }

    @Test
    fun `stale ranges collected before an edit are not applied after it`(): Unit = timeoutRunBlocking {
      val session = openFileWithKeywordToken(fakeLspIntegration)
      val pendingPull = session.neverCompletingPull()
      val applier = LspHighlightingApplier.getInstance(project)
      val addedRanges = ConcurrentLinkedQueue<TextRange>()
      val listenerDisposable = Disposer.newDisposable("LspHighlightingApplierTest")
      val editDone = AtomicBoolean()
      try {
        readAction {
          val markupModel = DocumentMarkupModel.forDocument(session.document, project, true) as MarkupModelEx
          markupModel.addMarkupModelListener(listenerDisposable, object : MarkupModelListener {
            override fun afterAdded(highlighter: RangeHighlighterEx) {
              if (HighlightInfo.fromRangeHighlighter(highlighter)?.severity == HighlightSeverity.TEXT_ATTRIBUTES) {
                addedRanges.add(highlighter.textRange)
              }
            }
          })
        }
        // One shot: edit between the collect and the EDT apply; the replacement refresh runs the hook again as a no-op.
        applier.afterCollectHook = hook@{
          if (!editDone.compareAndSet(false, true)) return@hook
          writeCommandAction(project, "") {
            session.document.insertString(0, "xx")
          }
        }
        applier.scheduleHighlightingRefresh(session.virtualFile)
        waitUntilAssertSucceeds(message = "the replacement refresh must apply the edit-adjusted offsets") {
          assertEquals(listOf(TextRange(2, 7)), semanticTokenRanges(session.document))
        }
        assertFalse(
          addedRanges.contains(TextRange(0, 5)),
          "ranges collected before the edit must never be applied after it: $addedRanges",
        )
      }
      finally {
        applier.afterCollectHook = null
        Disposer.dispose(listenerDisposable)
        pendingPull.cancel()
      }
    }

    @Test
    fun `a refresh that a later one overtook does not remove its highlighters`(): Unit = timeoutRunBlocking {
      val session = openFileWithKeywordToken(fakeLspIntegration)
      val pendingPull = session.neverCompletingPull()
      val applier = LspHighlightingApplier.getInstance(project)
      val cache = fakeLspIntegration.client.highlightingCacheRegistry.semanticTokensCache
      val olderCollected = CompletableDeferred<Unit>()
      val olderMayWrite = CompletableDeferred<Unit>()
      val newerCollected = CompletableDeferred<Unit>()
      try {
        // The older refresh takes the token from the cache and stops before its write.
        applier.afterCollectHook = {
          if (olderCollected.complete(Unit)) olderMayWrite.await() else newerCollected.complete(Unit)
        }
        applier.scheduleHighlightingRefresh(session.virtualFile)
        olderCollected.await()

        // The newer one finds no token and writes that.
        cache.clearCache()
        applier.scheduleHighlightingRefresh(session.virtualFile)
        newerCollected.await()
        waitUntilAssertSucceeds(message = "the newer refresh must remove the token") {
          assertEquals(emptyList<TextRange>(), semanticTokenRanges(session.document))
        }

        olderMayWrite.complete(Unit)
        delay(500.milliseconds) // the write follows at once, so it would come within this window
        assertEquals(emptyList<TextRange>(), semanticTokenRanges(session.document), "the older refresh must not write after the newer one")
      }
      finally {
        applier.afterCollectHook = null
        olderMayWrite.complete(Unit)
        pendingPull.cancel()
      }
    }

    @Test
    fun `a pass that waits for its turn to write writes the answer that came meanwhile`(): Unit = timeoutRunBlocking {
      TextEditorHighlightingPassRegistrar.getInstance(project)
      val applier = LspHighlightingApplier.getInstance(project)
      val serverSession = fakeLspIntegration.unstartedServerSession()
      val virtualFile = codeInsightFixture.addFileToProject("test.txt", "hello world").virtualFile
      val answerMayCome = CompletableDeferred<Unit>()
      serverSession.expectRequest(serverSession.SEMANTIC_TOKENS_FULL, { it.textDocument.uri == serverSession.fileUri(virtualFile) }) {
        answerMayCome.await()
        SemanticTokens(listOf(0, 0, 5, 0, 0))
      }
      codeInsightFixture.configureFromExistingVirtualFile(virtualFile)
      val document = codeInsightFixture.editor.document
      fakeLspIntegration.serverSession(virtualFile) // the client has the file open

      val lockIsHeld = CompletableDeferred<Unit>()
      val passMayWrite = CountDownLatch(1)
      val lockHolder = launch(Dispatchers.IO) {
        applier.withHighlightersLock {
          lockIsHeld.complete(Unit)
          passMayWrite.await()
        }
      }
      val answerIsInCache = CompletableDeferred<Unit>()
      val applierMayWrite = CompletableDeferred<Unit>()
      try {
        lockIsHeld.await()
        val pass = async(Dispatchers.Default) { runPass(virtualFile, document) }
        delay(500.milliseconds) // the pass comes to the lock
        // The applier writes only after the pass, so the markup shows what the pass wrote.
        applier.afterCollectHook = {
          if (readAction { fakeLspIntegration.client.highlightingCacheRegistry.semanticTokensCache.getHighlightings(virtualFile) }.isNotEmpty()) {
            answerIsInCache.complete(Unit)
          }
          applierMayWrite.await()
        }
        answerMayCome.complete(Unit)
        answerIsInCache.await()
        passMayWrite.countDown()
        pass.await()
        assertEquals(listOf(TextRange(0, 5)), semanticTokenRanges(document), "the pass must not write what it read before the answer")
      }
      finally {
        applier.afterCollectHook = null
        passMayWrite.countDown()
        answerMayCome.complete(Unit)
        applierMayWrite.complete(Unit)
        lockHolder.join()
      }
    }

    @Test
    fun `a refresh does not remove the highlighters of a pass of the same generation`(): Unit = timeoutRunBlocking {
      val session = openFileWithKeywordToken(fakeLspIntegration)
      val pendingPull = session.neverCompletingPull()
      val applier = LspHighlightingApplier.getInstance(project)
      val psiDocumentManager = PsiDocumentManager.getInstance(project) as PsiDocumentManagerBase
      val noBackgroundCommit = Disposer.newDisposable("LspHighlightingApplierTest no background commit")
      val editCollected = CompletableDeferred<Unit>()
      val refreshCollected = CompletableDeferred<Unit>()
      val refreshMayWrite = CompletableDeferred<Unit>()
      try {
        psiDocumentManager.disableBackgroundCommit(noBackgroundCommit)
        applier.afterCollectHook = { editCollected.complete(Unit) }
        writeCommandAction(project, "") {
          session.document.insertString(session.document.textLength, " tail")
        }
        editCollected.await()

        // The refresh of the diagnostic skips it, because it is outside the uncommitted PSI, and stops before its write.
        applier.afterCollectHook = {
          if (refreshCollected.complete(Unit)) refreshMayWrite.await()
        }
        session.serverSession.sendNotification(session.serverSession.PUBLISH_DIAGNOSTICS) {
          PublishDiagnosticsParams(session.uri, listOf(
            Diagnostic(Range(Position(0, 12), Position(0, 16)), "tail error", DiagnosticSeverity.Error, "fake")
          ))
        }
        refreshCollected.await()
        assertTrue(readAction { psiDocumentManager.isUncommited(session.document) }, "the refresh must collect before the commit")
        val generation = applier.currentGeneration(session.virtualFile)

        edtWriteAction { psiDocumentManager.commitDocument(session.document) }
        runPass(session.virtualFile, session.document)
        assertEquals(generation, applier.currentGeneration(session.virtualFile), "the pass must have the generation of the refresh")
        assertEquals(listOf(TextRange(12, 16)), errorRanges(session.document), "the pass must show the diagnostic")

        refreshMayWrite.complete(Unit)
        delay(500.milliseconds) // the write follows at once, so it would come within this window
        assertEquals(listOf(TextRange(12, 16)), errorRanges(session.document), "the refresh must not remove the diagnostic")
      }
      finally {
        applier.afterCollectHook = null
        refreshMayWrite.complete(Unit)
        Disposer.dispose(noBackgroundCommit)
        pendingPull.cancel()
      }
    }

    @Test
    fun `a daemon held by a live template defers the apply until it resumes`(): Unit = timeoutRunBlocking {
      val session = openFileWithKeywordToken(fakeLspIntegration)
      val pendingPull = session.neverCompletingPull()
      val applier = LspHighlightingApplier.getInstance(project)
      val hold = Disposer.newDisposable("LspHighlightingApplierTest hold")
      val collects = Channel<Unit>(Channel.UNLIMITED)
      try {
        writeAction {
          val markupModel = DocumentMarkupModel.forDocument(session.document, project, true)
          for (highlighter in markupModel.allHighlighters) {
            if (HighlightInfo.fromRangeHighlighter(highlighter)?.severity == HighlightSeverity.TEXT_ATTRIBUTES) {
              markupModel.removeHighlighter(highlighter)
            }
          }
        }
        // An inline rename holds the daemon in the same way, see runLiveTemplate in inplaceRename.kt.
        withContext(Dispatchers.EDT) { DaemonCodeAnalyzer.getInstance(project).disableUpdateByTimer(hold) }
        applier.afterCollectHook = { collects.send(Unit) }
        applier.scheduleHighlightingRefresh(session.virtualFile)
        collects.receive()
        delay(500.milliseconds) // the apply follows the collect at once, so an apply would come within this window
        assertEquals(emptyList<TextRange>(), semanticTokenRanges(session.document), "a held daemon must keep the cache out of the markup")

        withContext(Dispatchers.EDT) {
          Disposer.dispose(hold)
          // The release turns on the timer of the daemon. No daemon runs in this class, see the class KDoc.
          DaemonCodeAnalyzer.getInstance(project).setUpdateByTimerEnabled(false)
        }
        applier.scheduleHighlightingRefresh(session.virtualFile)
        waitUntilAssertSucceeds(message = "the refresh after the release must apply the cache") {
          assertEquals(listOf(TextRange(0, 5)), semanticTokenRanges(session.document))
        }
      }
      finally {
        applier.afterCollectHook = null
        withContext(Dispatchers.EDT) { Disposer.dispose(hold) }
        pendingPull.cancel()
      }
    }
  }

  @Nested
  inner class DynamicRegistration {
    private val fakeLspIntegration by projectFixture.fakeLspIntegrationFixture()

    @Test
    fun `semantic tokens use the legend of the dynamic registration`(): Unit = timeoutRunBlocking {
      // No daemon runs in this test: instantiate the pass registrar, so it assigns LspHighlightingApplier.GROUP_ID.
      TextEditorHighlightingPassRegistrar.getInstance(project)
      val applier = LspHighlightingApplier.getInstance(project)
      val didOpenRefreshCollected = CompletableDeferred<Unit>()
      applier.afterCollectHook = { didOpenRefreshCollected.complete(Unit) }
      try {
        val virtualFile = codeInsightFixture.configureByText("test.txt", "hello world").virtualFile
        val document = codeInsightFixture.editor.document
        val serverSession = fakeLspIntegration.serverSession(virtualFile)
        val uri = serverSession.fileUri(virtualFile)
        // The registration comes after the refresh of the opened file. So only the registration can trigger the pull.
        didOpenRefreshCollected.await()

        serverSession.expectRequest(serverSession.SEMANTIC_TOKENS_FULL, { it.textDocument.uri == uri }) {
          SemanticTokens(listOf(0, 0, 5, 0, 0))
        }
        // The legend exists only in this registration. Without it, the IDE cannot decode the token.
        val registrationOptions = SemanticTokensWithRegistrationOptions().apply {
          full = Either.forLeft(true)
          legend = SemanticTokensLegend(listOf("keyword"), emptyList())
        }
        serverSession.sendRequest(serverSession.REGISTER_CAPABILITY) {
          RegistrationParams(listOf(Registration("semantic-tokens", "textDocument/semanticTokens", registrationOptions)))
        }
        waitUntilAssertSucceeds(message = "the token must reach the markup") {
          assertEquals(listOf(TextRange(0, 5)), semanticTokenRanges(document))
        }
      }
      finally {
        applier.afterCollectHook = null
      }
    }

    @Test
    fun `semantic tokens are not requested when the dynamic registration does not support full documents`(): Unit = timeoutRunBlocking {
      val virtualFile = codeInsightFixture.configureByText("test.txt", "hello world").virtualFile
      val serverSession = fakeLspIntegration.serverSession(virtualFile)
      val client = fakeLspIntegration.client
      // The server supports only range requests. The IDE sends only full document requests.
      val registrationOptions = SemanticTokensWithRegistrationOptions().apply {
        full = Either.forLeft(false)
        range = Either.forLeft(true)
        legend = SemanticTokensLegend(listOf("keyword"), emptyList())
      }
      serverSession.sendRequest(serverSession.REGISTER_CAPABILITY) {
        RegistrationParams(listOf(Registration("semantic-tokens", "textDocument/semanticTokens", registrationOptions)))
      }

      // The cache sends `semanticTokens/full` from a coroutine. So the test checks the gate that schedules the request.
      assertFalse(readAction { client.highlightingCacheRegistry.semanticTokensCache.isSupportedForFile(virtualFile) },
                  "Expected no semanticTokens/full for a registration without full document support")
    }
  }

  private suspend fun runPass(virtualFile: VirtualFile, document: Document): Unit = readAction {
    val psiFile = checkNotNull(PsiManager.getInstance(project).findFile(virtualFile))
    DaemonCodeAnalyzerEx.getInstanceEx(project).runInsideAdditionalHighlightingSession(
      psiFile, null, ProperTextRange(0, document.textLength), false,
    ) { _ ->
      LspHighlightingPass(project, document, psiFile, virtualFile, editor = null)
        .doCollectInformation(checkNotNull(ProgressManager.getInstance().progressIndicator))
    }
  }

  private class TokenSession(
    val virtualFile: VirtualFile,
    val document: Document,
    val serverSession: FakeLspServerSession,
    val uri: String,
  )

  /**
   * Opens a file with one "keyword" token over (0,5), answers the pull that follows didOpen, and waits until the
   * applier brings the token to the markup.
   */
  private suspend fun CoroutineScope.openFileWithKeywordToken(fakeLspIntegration: FakeLspIntegration): TokenSession {
    // No daemon runs in this test: instantiate the pass registrar, so it assigns LspHighlightingApplier.GROUP_ID.
    TextEditorHighlightingPassRegistrar.getInstance(project)
    val serverSession = fakeLspIntegration.unstartedServerSession()
    val virtualFile = codeInsightFixture.addFileToProject("test.txt", "hello world").virtualFile
    val firstPull = serverSession.expectRequest(serverSession.SEMANTIC_TOKENS_FULL,
                                                { it.textDocument.uri == serverSession.fileUri(virtualFile) }) {
      SemanticTokens(listOf(0, 0, 5, 0, 0))
    }
    codeInsightFixture.configureFromExistingVirtualFile(virtualFile)
    val document = codeInsightFixture.editor.document
    firstPull.await()
    val uri = serverSession.fileUri(virtualFile)
    waitUntilAssertSucceeds(message = "the initial semantic token must reach the markup") {
      assertEquals(listOf(TextRange(0, 5)), semanticTokenRanges(document))
    }
    return TokenSession(virtualFile, document, serverSession, uri)
  }

  /** From here on, every apply must come from the pending-edit math: the next pull never completes. */
  private fun TokenSession.neverCompletingPull(): Deferred<Unit> =
    serverSession.expectRequest(serverSession.SEMANTIC_TOKENS_FULL, { it.textDocument.uri == uri }) { awaitCancellation() }

  private suspend fun semanticTokenRanges(document: Document): List<TextRange> = highlighterRanges(document, HighlightSeverity.TEXT_ATTRIBUTES)

  private suspend fun errorRanges(document: Document): List<TextRange> = highlighterRanges(document, HighlightSeverity.ERROR)

  private suspend fun highlighterRanges(document: Document, severity: HighlightSeverity): List<TextRange> = readAction {
    val markupModel = DocumentMarkupModel.forDocument(document, project, false) ?: return@readAction emptyList()
    markupModel.allHighlighters
      .filter { HighlightInfo.fromRangeHighlighter(it)?.severity == severity }
      .map { it.textRange }
      .sortedBy { it.startOffset }
  }
}
