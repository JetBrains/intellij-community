package com.intellij.platform.lsp

import com.intellij.codeHighlighting.TextEditorHighlightingPassRegistrar
import com.intellij.codeInsight.daemon.impl.DaemonCodeAnalyzerImpl
import com.intellij.idea.TestFor
import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.application.readAction
import com.intellij.openapi.command.writeCommandAction
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.impl.DocumentImpl
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileDocumentManagerListener
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileEditorOpenRequest
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.io.StreamUtil
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.lsp.api.LspClientManager
import com.intellij.platform.lsp.common.FakeLspServerSession
import com.intellij.platform.lsp.common.SpaceTokenizingFileType
import com.intellij.platform.lsp.common.UnansweredRequest
import com.intellij.platform.lsp.common.assertCustomPsiTree
import com.intellij.platform.lsp.common.fakeLspIntegrationFixture
import com.intellij.platform.lsp.common.problemFileHighlightFilterFixture
import com.intellij.platform.lsp.common.spaceTokenizingLanguageFixture
import com.intellij.platform.lsp.common.wolfFixture
import com.intellij.platform.lsp.impl.features.highlighting.LspHighlightingApplier
import com.intellij.platform.lsp.impl.features.highlightingCommon.LspHighlightingCache
import com.intellij.platform.lsp.testFramework.awaitDiagnosticsFromLspServer
import com.intellij.platform.lsp.testFramework.checkHighlightingRetrying
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightFixture
import com.intellij.problems.ProblemListener
import com.intellij.psi.PsiDocumentManager
import com.intellij.testFramework.ExpectedHighlightingData
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.common.waitUntilAssertSucceeds
import com.intellij.testFramework.fixtures.impl.CodeInsightTestFixtureImpl
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.util.ref.GCWatcher
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.eclipse.lsp4j.Diagnostic
import org.eclipse.lsp4j.DiagnosticCodeDescription
import org.eclipse.lsp4j.DiagnosticRegistrationOptions
import org.eclipse.lsp4j.DiagnosticSeverity
import org.eclipse.lsp4j.DocumentDiagnosticReport
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.PublishDiagnosticsParams
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.Registration
import org.eclipse.lsp4j.RegistrationParams
import org.eclipse.lsp4j.RelatedFullDocumentDiagnosticReport
import org.eclipse.lsp4j.RelatedUnchangedDocumentDiagnosticReport
import org.eclipse.lsp4j.Unregistration
import org.eclipse.lsp4j.UnregistrationParams
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException
import org.eclipse.lsp4j.jsonrpc.messages.ResponseError
import org.eclipse.lsp4j.jsonrpc.messages.ResponseErrorCode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import java.util.Collections
import kotlin.time.Duration.Companion.milliseconds


@TestApplication
internal class LspDiagnosticsTest {
  companion object {
    private val tempDirFixture = tempPathFixture()
    private val projectFixture = projectFixture(tempDirFixture, openAfterCreation = true)
    private val project by projectFixture

    @Suppress("unused")
    private val moduleFixture = projectFixture.moduleFixture(tempDirFixture, addPathToSourceRoot = true)
  }

  private val codeInsightFixture by codeInsightFixture(projectFixture, tempDirFixture)

  @Nested
  inner class PublishDiagnostics {
    private val fakeLspIntegration by projectFixture.fakeLspIntegrationFixture()

    @Test
    fun `diagnostic tooltips show the source and link the code`(): Unit = timeoutRunBlocking {
      val file = codeInsightFixture.configureByText("diagnosticTooltips.txt", "abcdef").virtualFile
      val server = fakeLspIntegration.serverSession(file)
      val message = "Expected <T>\n  in this expression"
      fun diagnostic(offset: Int, text: String, source: String? = null): Diagnostic =
        Diagnostic(Range(Position(0, offset), Position(0, offset + 1)), text, DiagnosticSeverity.Error, source)

      server.sendNotification(server.PUBLISH_DIAGNOSTICS) {
        PublishDiagnosticsParams(server.fileUri(file), listOf(
          diagnostic(0, message, "A&B").apply {
            setCode("rule<T>")
            codeDescription = DiagnosticCodeDescription("https://example.org/rules?id=1&lang=en")
          },
          diagnostic(1, "Source only", "linter"),
          diagnostic(2, "Numeric code").apply { setCode(0) },
          diagnostic(3, "No metadata"),
          diagnostic(4, "No link", "compiler").apply { setCode("syntax") },
          diagnostic(5, "Private URI").apply {
            setCode("rule")
            codeDescription = DiagnosticCodeDescription("custom:rule")
          },
        ))
      }

      waitUntilAssertSucceeds {
        val tooltips = codeInsightFixture.doHighlighting().associate { it.description to it.toolTip }
        assertEquals(setOf(message, "Source only", "Numeric code", "No metadata", "No link", "Private URI"), tooltips.keys)
        val linkedTooltip = tooltips.getValue(message)!!
        assertTrue(linkedTooltip.contains("Expected &lt;T&gt;<br/>\u00A0\u00A0in this expression"), linkedTooltip)
        val linkedCode = """<a href="https://example.org/rules?id=1&amp;lang=en">rule&lt;T&gt;</a>"""
        assertTrue(linkedTooltip.contains(linkedCode), linkedTooltip)
        assertTrue(StringUtil.stripHtml(linkedTooltip, false).endsWith("&nbsp;A&amp;B(rule&lt;T&gt;)"), linkedTooltip)
        fun tooltipText(description: String): String = StringUtil.stripHtml(tooltips.getValue(description)!!, false)
        assertEquals("Source only&nbsp;linter", tooltipText("Source only"))
        assertEquals("Numeric code&nbsp;0", tooltipText("Numeric code"))
        assertEquals("No metadata", tooltipText("No metadata"))
        assertEquals("No link&nbsp;compiler(syntax)", tooltipText("No link"))
        assertEquals("Private URI&nbsp;rule", tooltipText("Private URI"))
        assertTrue(tooltips.getValue("Private URI")!!.contains("""<a href="custom:rule">rule</a>"""))
      }
    }

    @Test
    fun `publish diagnostics twice for the same document version`() = timeoutRunBlocking {
      // the following line suppresses a read problem, second diagnostic can cancel running highlighting session, and we must fix it
      (codeInsightFixture as CodeInsightTestFixtureImpl).canChangeDocumentDuringHighlighting(true)

      val virtualFile = codeInsightFixture.configureByText("test.txt", """hello world""").virtualFile
      val expectedData = createExpectedDataFromText("""<error descr="foo">!</error>hello world""")
      val serverSession = fakeLspIntegration.serverSession(virtualFile)
      val uri = serverSession.fileUri(virtualFile)

      launch(start = CoroutineStart.UNDISPATCHED) {
        serverSession.expectNotification(serverSession.DID_CHANGE) { it.textDocument.uri == uri }.await()
        delay(200)
        serverSession.sendNotification(serverSession.PUBLISH_DIAGNOSTICS) {
          PublishDiagnosticsParams(uri, listOf(
            Diagnostic(Range(Position(0, 1), Position(0, 5)), "discarded", DiagnosticSeverity.Error, "fake")
          ))
        }
        delay(200)
        serverSession.sendNotification(serverSession.PUBLISH_DIAGNOSTICS) {
          PublishDiagnosticsParams(uri, listOf(
            Diagnostic(Range(Position(0, 0), Position(0, 1)), "foo", DiagnosticSeverity.Error, "fake")
          ))
        }
      }

      // register the client-side await first
      launch(start = CoroutineStart.UNDISPATCHED) {
        codeInsightFixture.checkHighlightingRetrying(expectedData)
      }

      // kick off the scenario
      codeInsightFixture.type("!")
    }

    @Test
    fun `zero-length diagnostics`(): Unit = timeoutRunBlocking {
      val virtualFile = codeInsightFixture.configureByText("test.txt", """
      <error descr="error 0"></error>line 0<EOLError descr="EOL error 0"></EOLError>
      <EOLError descr="EOL error 1"></EOLError>
      line 2<EOLError descr="EOL error 2"></EOLError>
      line 3<EOLError descr="EOF error"></EOLError><EOLError descr="EOL error 3"></EOLError>""".trimIndent()).virtualFile
      val serverSession = fakeLspIntegration.serverSession(virtualFile)

      val job = launch(start = CoroutineStart.LAZY) {
        serverSession.sendNotification(serverSession.PUBLISH_DIAGNOSTICS) {
          PublishDiagnosticsParams(serverSession.fileUri(virtualFile), listOf(
            Diagnostic(Range(Position(0, 0), Position(0, 0)), "error 0", DiagnosticSeverity.Error, null),
            Diagnostic(Range(Position(0, 6), Position(0, 6)), "EOL error 0", DiagnosticSeverity.Error, null),
            Diagnostic(Range(Position(1, 0), Position(1, 0)), "EOL error 1", DiagnosticSeverity.Error, null),
            Diagnostic(Range(Position(2, 100), Position(2, 200)), "EOL error 2", DiagnosticSeverity.Error, null),
            Diagnostic(Range(Position(3, 6), Position(3, 6)), "EOL error 3", DiagnosticSeverity.Error, null),
            Diagnostic(Range(Position(4, 0), Position(4, 0)), "EOF error", DiagnosticSeverity.Error, null),
            Diagnostic(Range(Position(5, 0), Position(5, 0)), "out of range -> ignored", DiagnosticSeverity.Error, null),
          ))
        }
      }

      launch(start = CoroutineStart.UNDISPATCHED) {
        codeInsightFixture.checkHighlightingRetrying()
      }

      job.start()
    }

    /**
     * Creates warnings, verifies them, then applies document edits.
     * Verifies the editor shows the surviving warnings at their adjusted positions.
     *
     * @see PullDiagnostics.`error range update on typing`
     */
    @Test
    fun `error range update on typing`(): Unit = timeoutRunBlocking {
      val virtualFile = codeInsightFixture.configureByText("test.txt", """
      <div class="
      <warning descr="w1">text-2xl</warning>
      <warning descr="w2">text-3xl</warning>
      <warning descr="w3">text-4xl</warning> <warning descr="w4">text-5xl</warning>
      <warning descr="w5">text-6xl</warning>
      <warning descr="w6">text-7xl</warning> <warning descr="w7">text-8xl</warning>
      <warning descr="w8">text-9xl</warning>
      "></div>""".trimIndent()).virtualFile
      val serverSession = fakeLspIntegration.serverSession(virtualFile)
      val uri = serverSession.fileUri(virtualFile)

      // Phase 1: publish 8 warnings and verify all are shown
      val publishJob = launch(start = CoroutineStart.LAZY) {
        serverSession.sendNotification(serverSession.PUBLISH_DIAGNOSTICS) {
          PublishDiagnosticsParams(uri, listOf(
            Diagnostic(Range(Position(1, 0), Position(1, 8)), "w1", DiagnosticSeverity.Warning, "fake"),
            Diagnostic(Range(Position(2, 0), Position(2, 8)), "w2", DiagnosticSeverity.Warning, "fake"),
            Diagnostic(Range(Position(3, 0), Position(3, 8)), "w3", DiagnosticSeverity.Warning, "fake"),
            Diagnostic(Range(Position(3, 9), Position(3, 17)), "w4", DiagnosticSeverity.Warning, "fake"),
            Diagnostic(Range(Position(4, 0), Position(4, 8)), "w5", DiagnosticSeverity.Warning, "fake"),
            Diagnostic(Range(Position(5, 0), Position(5, 8)), "w6", DiagnosticSeverity.Warning, "fake"),
            Diagnostic(Range(Position(5, 9), Position(5, 17)), "w7", DiagnosticSeverity.Warning, "fake"),
            Diagnostic(Range(Position(6, 0), Position(6, 8)), "w8", DiagnosticSeverity.Warning, "fake"),
          ))
        }
      }

      val initialCheck = async(start = CoroutineStart.UNDISPATCHED) {
        codeInsightFixture.checkHighlightingRetrying()
      }

      publishJob.start()
      initialCheck.await()

      // Phase 2: apply 5 edits that touch some diagnostics, then publish updated diagnostics
      writeCommandAction(project, "") {
        codeInsightFixture.editor.document.apply {
          insertString(14, "X")
          replaceString(24, 33, "Y") // remove text-3xl & \n
          insertString(42, "Q")
          insertString(51, "W")
          insertString(61, "\nfoo\nbar")
        }
      }

      val expectedData = createExpectedDataFromText("""
      <div class="
      <warning descr="w1">tXext-2xl</warning>
      tYext-4xl <warning descr="w4">text-5xl</warning>
      Q<warning descr="w5">text-6xl</warning>W
      <warning descr="w6">text-7xl</warning>
      foo
      bar <warning descr="w7">text-8xl</warning>
      <warning descr="w8">text-9xl</warning>
      "></div>""".trimIndent())

      (codeInsightFixture as CodeInsightTestFixtureImpl).collectAndCheckHighlighting(expectedData)
    }

    /**
     * A rename keeps the [VirtualFile], but changes its URI. After the rename, a push for the old URI finds no file.
     */
    @Test
    @TestFor(issues = ["IJPL-260427"])
    fun `diagnostics of the old URI go when the server clears them after a rename`(): Unit = timeoutRunBlocking {
      (codeInsightFixture as CodeInsightTestFixtureImpl).canChangeDocumentDuringHighlighting(true)

      val virtualFile = codeInsightFixture.configureByText("before.txt", "hello world").virtualFile
      val serverSession = fakeLspIntegration.serverSession(virtualFile)
      val oldUri = serverSession.fileUri(virtualFile)

      serverSession.sendNotification(serverSession.PUBLISH_DIAGNOSTICS) {
        PublishDiagnosticsParams(oldUri, listOf(
          Diagnostic(Range(Position(0, 0), Position(0, 5)), "stale", DiagnosticSeverity.Error, null)
        ))
      }
      checkHighlightingByPolling(createExpectedDataFromText("""<error descr="stale">hello</error> world"""))

      val didClose = serverSession.expectNotification(serverSession.DID_CLOSE) { it.textDocument.uri == oldUri }
      val didOpen = serverSession.expectNotification(serverSession.DID_OPEN) { it.textDocument.uri.endsWith("/after.txt") }
      writeCommandAction(project, "") {
        virtualFile.rename(this@LspDiagnosticsTest, "after.txt")
      }
      didClose.await()
      didOpen.await()
      val newUri = serverSession.fileUri(virtualFile)

      serverSession.sendNotification(serverSession.PUBLISH_DIAGNOSTICS) {
        PublishDiagnosticsParams(oldUri, emptyList())
      }
      serverSession.sendNotification(serverSession.PUBLISH_DIAGNOSTICS) {
        PublishDiagnosticsParams(newUri, listOf(
          Diagnostic(Range(Position(0, 6), Position(0, 11)), "fresh", DiagnosticSeverity.Error, null)
        ))
      }

      checkHighlightingByPolling(createExpectedDataFromText("""hello <error descr="fresh">world</error>"""))
    }

    /**
     * After the rename, a new file takes the old path. So the push that clears the old URI finds the new file, not the renamed one.
     */
    @Test
    @TestFor(issues = ["IJPL-260427"])
    fun `diagnostics of the old URI go when a new file takes the old path after a rename`(): Unit = timeoutRunBlocking {
      (codeInsightFixture as CodeInsightTestFixtureImpl).canChangeDocumentDuringHighlighting(true)

      val virtualFile = codeInsightFixture.configureByText("reused.txt", "hello world").virtualFile
      val serverSession = fakeLspIntegration.serverSession(virtualFile)
      val oldUri = serverSession.fileUri(virtualFile)

      serverSession.sendNotification(serverSession.PUBLISH_DIAGNOSTICS) {
        PublishDiagnosticsParams(oldUri, listOf(
          Diagnostic(Range(Position(0, 0), Position(0, 5)), "stale", DiagnosticSeverity.Error, null)
        ))
      }
      checkHighlightingByPolling(createExpectedDataFromText("""<error descr="stale">hello</error> world"""))

      val didClose = serverSession.expectNotification(serverSession.DID_CLOSE) { it.textDocument.uri == oldUri }
      val didOpen = serverSession.expectNotification(serverSession.DID_OPEN) { it.textDocument.uri.endsWith("/moved.txt") }
      writeCommandAction(project, "") {
        val dir = virtualFile.parent
        virtualFile.rename(this@LspDiagnosticsTest, "moved.txt")
        dir.createChildData(this@LspDiagnosticsTest, "reused.txt")
      }
      didClose.await()
      didOpen.await()
      val newUri = serverSession.fileUri(virtualFile)

      serverSession.sendNotification(serverSession.PUBLISH_DIAGNOSTICS) {
        PublishDiagnosticsParams(oldUri, emptyList())
      }
      serverSession.sendNotification(serverSession.PUBLISH_DIAGNOSTICS) {
        PublishDiagnosticsParams(newUri, listOf(
          Diagnostic(Range(Position(0, 6), Position(0, 11)), "fresh", DiagnosticSeverity.Error, null)
        ))
      }

      checkHighlightingByPolling(createExpectedDataFromText("""hello <error descr="fresh">world</error>"""))
    }

    @Test
    fun `a push for a file with no loaded document does not load it`(): Unit = timeoutRunBlocking {
      // No daemon runs in this test: instantiate the pass registrar, so it assigns LspHighlightingApplier.GROUP_ID.
      TextEditorHighlightingPassRegistrar.getInstance(project)
      val openFile = codeInsightFixture.configureByText("pushWithoutLoadOpen.txt", "hello world").virtualFile
      val openDocument = codeInsightFixture.editor.document
      val serverSession = fakeLspIntegration.serverSession(openFile)
      // A file written through the VFS has no document.
      val unopenedFile = edtWriteAction {
        openFile.parent.createChildData(this@LspDiagnosticsTest, "pushWithoutLoadUnopened.txt").also {
          it.setBinaryContent("hello world".toByteArray())
        }
      }
      assertNull(FileDocumentManager.getInstance().getCachedDocument(unopenedFile))
      val loadedFiles = Collections.synchronizedList(mutableListOf<VirtualFile>())
      ApplicationManager.getApplication().messageBus.connect(codeInsightFixture.testRootDisposable)
        .subscribe(FileDocumentManagerListener.TOPIC, object : FileDocumentManagerListener {
          override fun fileContentLoaded(file: VirtualFile, document: Document) {
            loadedFiles.add(file)
          }
        })

      val unopenedPushReceived = async(start = CoroutineStart.UNDISPATCHED) {
        awaitDiagnosticsFromLspServer(project, unopenedFile)
      }
      serverSession.sendNotification(serverSession.PUBLISH_DIAGNOSTICS) {
        PublishDiagnosticsParams(serverSession.fileUri(unopenedFile), listOf(
          Diagnostic(Range(Position(0, 0), Position(0, 5)), "unopened", DiagnosticSeverity.Error, null)
        ))
      }
      unopenedPushReceived.await()
      // The client schedules the refresh of a file before it reports the push, and the applier runs the refreshes
      // one after the other. So when the push for the open file reaches the markup, the other refresh has run.
      serverSession.sendNotification(serverSession.PUBLISH_DIAGNOSTICS) {
        PublishDiagnosticsParams(serverSession.fileUri(openFile), listOf(
          Diagnostic(Range(Position(0, 0), Position(0, 5)), "marker", DiagnosticSeverity.Error, null)
        ))
      }
      waitUntilAssertSucceeds(message = "the push for the open file must reach the markup") {
        assertEquals(listOf("marker"), readAction {
          DaemonCodeAnalyzerImpl.getHighlights(openDocument, HighlightSeverity.ERROR, project).map { it.description }
        })
      }

      assertEquals(emptyList<VirtualFile>(), loadedFiles.filter { it == unopenedFile })
    }
  }

  @Nested
  inner class PullDiagnostics {
    private val fakeLspIntegration by projectFixture.fakeLspIntegrationFixture(
      configureServerCapabilities = {
        diagnosticProvider = DiagnosticRegistrationOptions()
      },
    )

    @Test
    fun `basic pull diagnostics`(): Unit = timeoutRunBlocking {
      (codeInsightFixture as CodeInsightTestFixtureImpl).canChangeDocumentDuringHighlighting(true)

      val serverSession = fakeLspIntegration.unstartedServerSession()
      val (virtualFile, expectedData) = addFileWithExpectedHighlighting("test.txt", """
      <error descr="error message">hello</error> world
      """.trimIndent())

      serverSession.expectRequest(serverSession.DIAGNOSTIC, { it.textDocument.uri == serverSession.fileUri(virtualFile) }) {
        DocumentDiagnosticReport(RelatedFullDocumentDiagnosticReport(listOf(
          Diagnostic(Range(Position(0, 0), Position(0, 5)), "error message", DiagnosticSeverity.Error, null)
        )))
      }
      serverSession.openFile(virtualFile)

      checkHighlightingByPolling(expectedData)
    }

    @Test
    fun `zero-length pull diagnostics`(): Unit = timeoutRunBlocking {
      (codeInsightFixture as CodeInsightTestFixtureImpl).canChangeDocumentDuringHighlighting(true)

      val serverSession = fakeLspIntegration.unstartedServerSession()
      val (virtualFile, expectedData) = addFileWithExpectedHighlighting("test.txt", """
      <error descr="error 0"></error>line 0<EOLError descr="EOL error 0"></EOLError>
      <EOLError descr="EOL error 1"></EOLError>
      line 2<EOLError descr="EOL error 2"></EOLError>
      line 3<EOLError descr="EOF error"></EOLError><EOLError descr="EOL error 3"></EOLError>""".trimIndent())

      serverSession.expectRequest(serverSession.DIAGNOSTIC, { it.textDocument.uri == serverSession.fileUri(virtualFile) }) {
        DocumentDiagnosticReport(RelatedFullDocumentDiagnosticReport(listOf(
          Diagnostic(Range(Position(0, 0), Position(0, 0)), "error 0", DiagnosticSeverity.Error, null),
          Diagnostic(Range(Position(0, 6), Position(0, 6)), "EOL error 0", DiagnosticSeverity.Error, null),
          Diagnostic(Range(Position(1, 0), Position(1, 0)), "EOL error 1", DiagnosticSeverity.Error, null),
          Diagnostic(Range(Position(2, 100), Position(2, 200)), "EOL error 2", DiagnosticSeverity.Error, null),
          Diagnostic(Range(Position(3, 6), Position(3, 6)), "EOL error 3", DiagnosticSeverity.Error, null),
          Diagnostic(Range(Position(4, 0), Position(4, 0)), "EOF error", DiagnosticSeverity.Error, null),
          Diagnostic(Range(Position(5, 0), Position(5, 0)), "out of range -> ignored", DiagnosticSeverity.Error, null),
        )))
      }
      serverSession.openFile(virtualFile)

      checkHighlightingByPolling(expectedData)
    }

    @Test
    fun `empty pull response clears previously reported errors`(): Unit = timeoutRunBlocking {
      (codeInsightFixture as CodeInsightTestFixtureImpl).canChangeDocumentDuringHighlighting(true)

      val serverSession = fakeLspIntegration.unstartedServerSession()
      val (virtualFile, expectedData) = addFileWithExpectedHighlighting("test.txt", """
      <error descr="error">hello</error> world
      """.trimIndent())
      val uri by lazy { serverSession.fileUri(virtualFile) }

      // Phase 1: server reports an error.
      serverSession.expectRequest(serverSession.DIAGNOSTIC, { it.textDocument.uri == uri }) {
        DocumentDiagnosticReport(RelatedFullDocumentDiagnosticReport(listOf(
          Diagnostic(Range(Position(0, 0), Position(0, 5)), "error", DiagnosticSeverity.Error, null)
        )))
      }
      serverSession.openFile(virtualFile)

      checkHighlightingByPolling(expectedData)

      // Phase 2: edit the document, server replies with an empty diagnostics list.
      // The cache must apply that reply (clear the previous error), not treat the empty reply as "no response".
      serverSession.expectRequest(serverSession.DIAGNOSTIC, { it.textDocument.uri == uri }) {
        DocumentDiagnosticReport(RelatedFullDocumentDiagnosticReport(emptyList()))
      }
      writeCommandAction(project, "") {
        codeInsightFixture.editor.document.insertString(0, " ")
      }
      val noErrors = createExpectedDataFromText(" hello world")
      (codeInsightFixture as CodeInsightTestFixtureImpl).checkHighlightingRetrying(noErrors, initialCheck = true)
    }

    /**
     * Creates warnings, verifies them, then applies document edits.
     * Verifies the editor shows the surviving warnings at their adjusted positions.
     *
     * @see PublishDiagnostics.`error range update on typing`
     */
    @Test
    fun `error range update on typing`(): Unit = timeoutRunBlocking {
      (codeInsightFixture as CodeInsightTestFixtureImpl).canChangeDocumentDuringHighlighting(true)

      val serverSession = fakeLspIntegration.unstartedServerSession()
      val (virtualFile, initialData) = addFileWithExpectedHighlighting("test.txt", """
      <div class="
      <warning descr="w1">text-2xl</warning>
      <warning descr="w2">text-3xl</warning>
      <warning descr="w3">text-4xl</warning> <warning descr="w4">text-5xl</warning>
      <warning descr="w5">text-6xl</warning>
      <warning descr="w6">text-7xl</warning> <warning descr="w7">text-8xl</warning>
      <warning descr="w8">text-9xl</warning>
      "></div>""".trimIndent())

      // Phase 1: answer the initial pull with 8 warnings and verify all are shown.
      serverSession.expectRequest(serverSession.DIAGNOSTIC, { it.textDocument.uri == serverSession.fileUri(virtualFile) }) {
        DocumentDiagnosticReport(RelatedFullDocumentDiagnosticReport(listOf(
          Diagnostic(Range(Position(1, 0), Position(1, 8)), "w1", DiagnosticSeverity.Warning, null),
          Diagnostic(Range(Position(2, 0), Position(2, 8)), "w2", DiagnosticSeverity.Warning, null),
          Diagnostic(Range(Position(3, 0), Position(3, 8)), "w3", DiagnosticSeverity.Warning, null),
          Diagnostic(Range(Position(3, 9), Position(3, 17)), "w4", DiagnosticSeverity.Warning, null),
          Diagnostic(Range(Position(4, 0), Position(4, 8)), "w5", DiagnosticSeverity.Warning, null),
          Diagnostic(Range(Position(5, 0), Position(5, 8)), "w6", DiagnosticSeverity.Warning, null),
          Diagnostic(Range(Position(5, 9), Position(5, 17)), "w7", DiagnosticSeverity.Warning, null),
          Diagnostic(Range(Position(6, 0), Position(6, 8)), "w8", DiagnosticSeverity.Warning, null),
        )))
      }
      serverSession.openFile(virtualFile)

      checkHighlightingByPolling(initialData)

      // Phase 2: apply 5 edits; the cache's pending-edit adjustment must produce the same surviving
      // set as the publish variant of this test. No second pull response is registered so the
      // cache keeps serving the adjusted snapshot synchronously.
      writeCommandAction(project, "") {
        codeInsightFixture.editor.document.apply {
          insertString(14, "X")
          replaceString(24, 33, "Y") // remove text-3xl & \n
          insertString(42, "Q")
          insertString(51, "W")
          insertString(61, "\nfoo\nbar")
        }
      }

      val expectedData = createExpectedDataFromText("""
      <div class="
      <warning descr="w1">tXext-2xl</warning>
      tYext-4xl <warning descr="w4">text-5xl</warning>
      Q<warning descr="w5">text-6xl</warning>W
      <warning descr="w6">text-7xl</warning>
      foo
      bar <warning descr="w7">text-8xl</warning>
      <warning descr="w8">text-9xl</warning>
      "></div>""".trimIndent())

      (codeInsightFixture as CodeInsightTestFixtureImpl).collectAndCheckHighlighting(expectedData)
    }

    @Test
    fun `failed pull does not block the next pull`(): Unit = timeoutRunBlocking {
      (codeInsightFixture as CodeInsightTestFixtureImpl).canChangeDocumentDuringHighlighting(true)

      val serverSession = fakeLspIntegration.unstartedServerSession()
      val (virtualFile, expectedData) = addFileWithExpectedHighlighting("test.txt", """
      <error descr="error">hello</error> world
      """.trimIndent())
      val uri by lazy { serverSession.fileUri(virtualFile) }

      // Phase 1: the server answers the first pull with an error response.
      serverSession.expectRequest(serverSession.DIAGNOSTIC, { it.textDocument.uri == uri }) {
        throw ResponseErrorException(ResponseError(ResponseErrorCode.InternalError, "simulated server error", null))
      }

      // Phase 2: the next pull must still go out, without any PSI change in between.
      serverSession.expectRequest(serverSession.DIAGNOSTIC, { it.textDocument.uri == uri }) {
        DocumentDiagnosticReport(RelatedFullDocumentDiagnosticReport(listOf(
          Diagnostic(Range(Position(0, 0), Position(0, 5)), "error", DiagnosticSeverity.Error, null)
        )))
      }
      serverSession.openFile(virtualFile)

      // The PSI never changes in this test, so the daemon runs the LSP pass only once.
      // Re-trigger the cache read the same way the reactive path does.
      val fixture = codeInsightFixture as CodeInsightTestFixtureImpl
      waitUntilAssertSucceeds {
        LspHighlightingApplier.getInstance(project).scheduleHighlightingRefresh(virtualFile)
        fixture.collectAndCheckHighlighting(expectedData)
      }
    }

    @Test
    fun `pull response survives a change in another file`(): Unit = timeoutRunBlocking {
      (codeInsightFixture as CodeInsightTestFixtureImpl).canChangeDocumentDuringHighlighting(true)

      val otherFile = codeInsightFixture.addFileToProject("other.txt", "other").virtualFile
      val serverSession = fakeLspIntegration.unstartedServerSession()
      val virtualFile = codeInsightFixture.addFileToProject("test.txt", "hello world").virtualFile
      val uri by lazy { serverSession.fileUri(virtualFile) }

      val pendingResponse = CompletableDeferred<DocumentDiagnosticReport>()
      val requestArrived = serverSession.expectRequest(serverSession.DIAGNOSTIC, { it.textDocument.uri == uri }) { pendingResponse.await() }
      serverSession.openFile(virtualFile)

      // Trigger the pull. No diagnostics are expected while the response is pending.
      (codeInsightFixture as CodeInsightTestFixtureImpl).collectAndCheckHighlighting(createExpectedDataFromText("hello world"))
      requestArrived.await()

      // A change in another file bumps the global PSI modification count while the request is in flight.
      // The edit leaves other.txt unsaved, so the client opens it on the server and pulls its diagnostics too.
      serverSession.expectRequest(serverSession.DIAGNOSTIC, { it.textDocument.uri == serverSession.fileUri(otherFile) }) {
        DocumentDiagnosticReport(RelatedFullDocumentDiagnosticReport(emptyList()))
      }
      writeCommandAction(project, "") {
        val otherDocument = FileDocumentManager.getInstance().getDocument(otherFile)!!
        otherDocument.insertString(0, "x")
        PsiDocumentManager.getInstance(project).commitDocument(otherDocument)
      }

      // The response must be applied: test.txt itself did not change, so the ranges are still valid.
      pendingResponse.complete(DocumentDiagnosticReport(RelatedFullDocumentDiagnosticReport(listOf(
        Diagnostic(Range(Position(0, 0), Position(0, 5)), "error", DiagnosticSeverity.Error, null)
      ))))

      val expected = createExpectedDataFromText("""<error descr="error">hello</error> world""")
      waitUntilAssertSucceeds {
        (codeInsightFixture as CodeInsightTestFixtureImpl).collectAndCheckHighlighting(expected)
      }
    }

    /**
     * An undo restores the old document stamp. The server saw the edit and the undo, so its answer for the restored text
     * can differ from the cached one, and the client pulls again.
     */
    @Test
    @TestFor(issues = ["IDEA-396906"])
    fun `undo that restores the document stamp triggers a pull`(): Unit = timeoutRunBlocking {
      (codeInsightFixture as CodeInsightTestFixtureImpl).canChangeDocumentDuringHighlighting(true)

      val serverSession = fakeLspIntegration.unstartedServerSession()
      val (virtualFile, initialData) = addFileWithExpectedHighlighting("test.txt", """
      <error descr="before undo">hello</error> world
      """.trimIndent())
      val uri by lazy { serverSession.fileUri(virtualFile) }

      serverSession.expectRequest(serverSession.DIAGNOSTIC, { it.textDocument.uri == uri }) {
        DocumentDiagnosticReport(RelatedFullDocumentDiagnosticReport(listOf(
          Diagnostic(Range(Position(0, 0), Position(0, 5)), "before undo", DiagnosticSeverity.Error, null)
        )))
      }
      serverSession.openFile(virtualFile)
      checkHighlightingByPolling(initialData)

      serverSession.expectRequest(serverSession.DIAGNOSTIC, { it.textDocument.uri == uri }) {
        DocumentDiagnosticReport(RelatedFullDocumentDiagnosticReport(listOf(
          Diagnostic(Range(Position(0, 0), Position(0, 5)), "after undo", DiagnosticSeverity.Error, null)
        )))
      }
      writeCommandAction(project, "") {
        val document = codeInsightFixture.editor.document as DocumentImpl
        val stamp = document.modificationStamp
        document.insertString(0, "x")
        // The undo of the insertion, as EditorChangeAction does it.
        document.replaceString(0, 1, 0, "", stamp)
      }

      val expected = createExpectedDataFromText("""<error descr="after undo">hello</error> world""")
      checkHighlightingByPolling(expected)
    }

    @Test
    fun `superseded pull is cancelled on the server`(): Unit = timeoutRunBlocking {
      (codeInsightFixture as CodeInsightTestFixtureImpl).canChangeDocumentDuringHighlighting(true)

      val serverSession = fakeLspIntegration.unstartedServerSession()
      val virtualFile = codeInsightFixture.addFileToProject("test.txt", "hello world").virtualFile
      val uri by lazy { serverSession.fileUri(virtualFile) }

      val pendingResponse = UnansweredRequest()
      val firstRequestArrived = serverSession.expectRequest(serverSession.DIAGNOSTIC, { it.textDocument.uri == uri }) { pendingResponse.hold() }
      serverSession.openFile(virtualFile)

      (codeInsightFixture as CodeInsightTestFixtureImpl).collectAndCheckHighlighting(createExpectedDataFromText("hello world"))
      firstRequestArrived.await()

      // The edit makes the pending pull obsolete. The client must cancel it and send a new pull.
      serverSession.expectRequest(serverSession.DIAGNOSTIC, { it.textDocument.uri == uri }) {
        DocumentDiagnosticReport(RelatedFullDocumentDiagnosticReport(listOf(
          Diagnostic(Range(Position(0, 1), Position(0, 6)), "error", DiagnosticSeverity.Error, null)
        )))
      }
      writeCommandAction(project, "") {
        codeInsightFixture.editor.document.insertString(0, " ")
      }

      val expected = createExpectedDataFromText(""" <error descr="error">hello</error> world""")
      (codeInsightFixture as CodeInsightTestFixtureImpl).checkHighlightingRetrying(expected, initialCheck = true)

      waitUntilAssertSucceeds(message = "the client must cancel the superseded pull via $/cancelRequest") {
        assertTrue(pendingResponse.isCancelled)
      }
    }

    @Test
    fun `previousResultId is sent on the next pull`(): Unit = timeoutRunBlocking {
      (codeInsightFixture as CodeInsightTestFixtureImpl).canChangeDocumentDuringHighlighting(true)

      val serverSession = fakeLspIntegration.unstartedServerSession()
      val (virtualFile, expectedData) = addFileWithExpectedHighlighting("test.txt", """
      <error descr="error">hello</error> world
      """.trimIndent())
      val uri by lazy { serverSession.fileUri(virtualFile) }

      serverSession.expectRequest(serverSession.DIAGNOSTIC, { it.textDocument.uri == uri && it.previousResultId == null }) {
        DocumentDiagnosticReport(RelatedFullDocumentDiagnosticReport(listOf(
          Diagnostic(Range(Position(0, 0), Position(0, 5)), "error", DiagnosticSeverity.Error, null)
        )).apply { resultId = "r1" })
      }
      serverSession.openFile(virtualFile)
      checkHighlightingByPolling(expectedData)

      // The next pull must carry the resultId of the accepted report.
      serverSession.expectRequest(serverSession.DIAGNOSTIC, { it.textDocument.uri == uri && it.previousResultId == "r1" }) {
        DocumentDiagnosticReport(RelatedFullDocumentDiagnosticReport(emptyList()).apply { resultId = "r2" })
      }
      writeCommandAction(project, "") {
        codeInsightFixture.editor.document.insertString(0, " ")
      }
      val noErrors = createExpectedDataFromText(" hello world")
      (codeInsightFixture as CodeInsightTestFixtureImpl).checkHighlightingRetrying(noErrors, initialCheck = true)
    }

    @Test
    fun `unchanged report keeps the diagnostics`(): Unit = timeoutRunBlocking {
      (codeInsightFixture as CodeInsightTestFixtureImpl).canChangeDocumentDuringHighlighting(true)

      val serverSession = fakeLspIntegration.unstartedServerSession()
      val (virtualFile, expectedData) = addFileWithExpectedHighlighting("test.txt", """
      <error descr="error">hello</error> world
      """.trimIndent())
      val uri by lazy { serverSession.fileUri(virtualFile) }

      serverSession.expectRequest(serverSession.DIAGNOSTIC, { it.textDocument.uri == uri && it.previousResultId == null }) {
        DocumentDiagnosticReport(RelatedFullDocumentDiagnosticReport(listOf(
          Diagnostic(Range(Position(0, 0), Position(0, 5)), "error", DiagnosticSeverity.Error, null)
        )).apply { resultId = "r1" })
      }
      serverSession.openFile(virtualFile)
      checkHighlightingByPolling(expectedData)

      // An edit of this document marks the cache stale, and the server answers "unchanged".
      // The trailing append leaves the cached range in place.
      val unchangedRequest = serverSession.expectRequest(serverSession.DIAGNOSTIC, { it.textDocument.uri == uri && it.previousResultId == "r1" }) {
        DocumentDiagnosticReport(RelatedUnchangedDocumentDiagnosticReport("r1"))
      }
      writeCommandAction(project, "") {
        val document = codeInsightFixture.editor.document
        document.insertString(document.textLength, " ")
        PsiDocumentManager.getInstance(project).commitDocument(document)
      }

      // Trigger the pull. The cached error must stay visible while the pull is in flight.
      val expected = createExpectedDataFromText("""<error descr="error">hello</error> world """)
      waitUntilAssertSucceeds {
        (codeInsightFixture as CodeInsightTestFixtureImpl).collectAndCheckHighlighting(expected)
      }
      unchangedRequest.await()
      delay(500.milliseconds) // give the "unchanged" confirmation time to reach the cache

      // The error must survive the "unchanged" report.
      (codeInsightFixture as CodeInsightTestFixtureImpl).collectAndCheckHighlighting(expected)
    }

    @Test
    fun `rapid re-triggers with a PSI change in between coalesce into one pull`(): Unit = timeoutRunBlocking {
      (codeInsightFixture as CodeInsightTestFixtureImpl).canChangeDocumentDuringHighlighting(true)

      val serverSession = fakeLspIntegration.unstartedServerSession()
      val virtualFile = codeInsightFixture.addFileToProject("test.txt", "hello world").virtualFile
      val uri by lazy { serverSession.fileUri(virtualFile) }

      // Phase 1: establish a cached snapshot, so the burst below is not the "first pull" that skips the delay.
      // The test reads the cache directly: collectAndCheckHighlighting bumps the PSI counter on every call
      // and would keep producing extra pulls.
      serverSession.expectRequest(serverSession.DIAGNOSTIC, { it.textDocument.uri == uri }) {
        DocumentDiagnosticReport(RelatedFullDocumentDiagnosticReport(listOf(
          Diagnostic(Range(Position(0, 0), Position(0, 5)), "initial", DiagnosticSeverity.Error, null)
        )))
      }
      serverSession.openFile(virtualFile)
      val client = fakeLspIntegration.client
      withContext(Dispatchers.IO) { readAction { client.getDiagnosticsAndQuickFixes(virtualFile) } }
      waitUntilAssertSucceeds(message = "the initial pull result must reach the cache") {
        assertTrue(readAction { client.getDiagnosticsAndQuickFixes(virtualFile) }.isNotEmpty())
      }

      // Widen the quiescence window so the burst below reliably lands inside it.
      LspHighlightingCache.quiescenceDelayOverride = 500.milliseconds
      try {
        // Both expectations up front: the coalesced pull matches the first one; a second pull would match the tripwire.
        val coalescedPull = serverSession.expectRequest(serverSession.DIAGNOSTIC, { it.textDocument.uri == uri }) {
          DocumentDiagnosticReport(RelatedFullDocumentDiagnosticReport(emptyList()))
        }
        val tripwire = serverSession.expectRequest(serverSession.DIAGNOSTIC, { it.textDocument.uri == uri }) { awaitCancellation() }

        // The burst that used to produce "send, $/cancelRequest, re-send": edit, trigger, edit, trigger.
        writeCommandAction(project, "") {
          codeInsightFixture.editor.document.insertString(0, " ")
          PsiDocumentManager.getInstance(project).commitAllDocuments()
        }
        withContext(Dispatchers.IO) { readAction { client.getDiagnosticsAndQuickFixes(virtualFile) } }
        writeCommandAction(project, "") {
          codeInsightFixture.editor.document.insertString(0, " ")
          PsiDocumentManager.getInstance(project).commitAllDocuments()
        }
        withContext(Dispatchers.IO) { readAction { client.getDiagnosticsAndQuickFixes(virtualFile) } }

        coalescedPull.await()
        delay(500.milliseconds) // one full extra quiescence window of grace
        assertFalse(tripwire.isCompleted, "the burst must coalesce into exactly one pull")
        tripwire.cancel()
      }
      finally {
        LspHighlightingCache.quiescenceDelayOverride = null
      }
    }

    @Test
    fun `workspace diagnostic refresh supersedes the in-flight pull`(): Unit = timeoutRunBlocking {
      (codeInsightFixture as CodeInsightTestFixtureImpl).canChangeDocumentDuringHighlighting(true)

      val serverSession = fakeLspIntegration.unstartedServerSession()
      val virtualFile = codeInsightFixture.addFileToProject("test.txt", "hello world").virtualFile
      val uri by lazy { serverSession.fileUri(virtualFile) }

      // Hold the first pull pending.
      val pendingResponse = UnansweredRequest()
      val firstRequestArrived = serverSession.expectRequest(serverSession.DIAGNOSTIC, { it.textDocument.uri == uri }) { pendingResponse.hold() }
      serverSession.openFile(virtualFile)
      val client = fakeLspIntegration.client
      withContext(Dispatchers.IO) { readAction { client.getDiagnosticsAndQuickFixes(virtualFile) } }
      firstRequestArrived.await()

      // The forced re-pull must go out even though a pull is in flight, and it must carry no previousResultId.
      serverSession.expectRequest(serverSession.DIAGNOSTIC, { it.textDocument.uri == uri && it.previousResultId == null }) {
        DocumentDiagnosticReport(RelatedFullDocumentDiagnosticReport(listOf(
          Diagnostic(Range(Position(0, 0), Position(0, 5)), "fresh", DiagnosticSeverity.Error, null)
        )))
      }
      serverSession.sendRequest(serverSession.WORKSPACE_DIAGNOSTIC_REFRESH) { }

      waitUntilAssertSucceeds(message = "the forced refresh must cancel the in-flight pull") {
        assertTrue(pendingResponse.isCancelled)
      }
      val expected = createExpectedDataFromText("""<error descr="fresh">hello</error> world""")
      waitUntilAssertSucceeds {
        (codeInsightFixture as CodeInsightTestFixtureImpl).collectAndCheckHighlighting(expected)
      }
    }

    @Test
    fun `unexpected unchanged report settles the cache`(): Unit = timeoutRunBlocking {
      (codeInsightFixture as CodeInsightTestFixtureImpl).canChangeDocumentDuringHighlighting(true)

      val serverSession = fakeLspIntegration.unstartedServerSession()
      val virtualFile = codeInsightFixture.addFileToProject("test.txt", "hello world").virtualFile
      val uri by lazy { serverSession.fileUri(virtualFile) }

      // Phase 1: a full report without a resultId, so the next pull carries no previousResultId.
      serverSession.expectRequest(serverSession.DIAGNOSTIC, { it.textDocument.uri == uri }) {
        DocumentDiagnosticReport(RelatedFullDocumentDiagnosticReport(listOf(
          Diagnostic(Range(Position(0, 0), Position(0, 5)), "error", DiagnosticSeverity.Error, null)
        )))
      }
      serverSession.openFile(virtualFile)
      val client = fakeLspIntegration.client
      withContext(Dispatchers.IO) { readAction { client.getDiagnosticsAndQuickFixes(virtualFile) } }
      waitUntilAssertSucceeds(message = "the initial pull result must reach the cache") {
        assertTrue(readAction { client.getDiagnosticsAndQuickFixes(virtualFile) }.isNotEmpty())
      }

      // Phase 2: an edit of this document makes the cache stale. The server answers "unchanged"
      // although no previousResultId was sent - non-conforming, but tolerated.
      val unchangedRequest = serverSession.expectRequest(serverSession.DIAGNOSTIC, { it.textDocument.uri == uri && it.previousResultId == null }) {
        DocumentDiagnosticReport(RelatedUnchangedDocumentDiagnosticReport("unexpected"))
      }
      writeCommandAction(project, "") {
        val document = codeInsightFixture.editor.document
        document.insertString(document.textLength, " ")
        PsiDocumentManager.getInstance(project).commitDocument(document)
      }
      withContext(Dispatchers.IO) { readAction { client.getDiagnosticsAndQuickFixes(virtualFile) } }
      unchangedRequest.await()
      delay(500.milliseconds) // let the confirmation reach the cache

      // The cache must settle: a further read keeps the diagnostics and sends no new pull.
      val tripwire = serverSession.expectRequest(serverSession.DIAGNOSTIC, { it.textDocument.uri == uri }) { awaitCancellation() }
      assertTrue(withContext(Dispatchers.IO) { readAction { client.getDiagnosticsAndQuickFixes(virtualFile) } }.isNotEmpty())
      delay(500.milliseconds)
      assertFalse(tripwire.isCompleted, "the cache must not re-pull after an accepted unchanged report")
      tripwire.cancel()
    }

    /**
     * A pull-only server sends no `publishDiagnostics`. The client owns the initial pull,
     * so the diagnostics of a just-opened file must arrive without a highlighting pass.
     */
    @Test
    fun `file open triggers the initial pull without a highlighting pass`(): Unit = timeoutRunBlocking {
      // The first file only starts the server; its own on-open pull is not interesting here.
      val serverSession = fakeLspIntegration.unstartedServerSession()
      val firstFile = codeInsightFixture.addFileToProject("first.txt", "hello").virtualFile
      serverSession.expectRequest(serverSession.DIAGNOSTIC, { it.textDocument.uri == serverSession.fileUri(firstFile) }) {
        DocumentDiagnosticReport(RelatedFullDocumentDiagnosticReport(emptyList()))
      }
      serverSession.openFile(firstFile)

      val newFile = codeInsightFixture.addFileToProject("new.txt", "hello world").virtualFile
      serverSession.expectRequest(serverSession.DIAGNOSTIC, { it.textDocument.uri == serverSession.fileUri(newFile) }) {
        DocumentDiagnosticReport(RelatedFullDocumentDiagnosticReport(listOf(
          Diagnostic(Range(Position(0, 0), Position(0, 5)), "on-open error", DiagnosticSeverity.Error, null)
        )))
      }

      val diagnosticsArrived = async(start = CoroutineStart.UNDISPATCHED) {
        awaitDiagnosticsFromLspServer(project, newFile)
      }
      withContext(Dispatchers.EDT) {
        codeInsightFixture.openFileInEditor(newFile)
      }
      diagnosticsArrived.await()

      val client = fakeLspIntegration.client
      assertTrue(
        readAction { client.getDiagnosticsAndQuickFixes(newFile) }.isNotEmpty(),
        "the diagnostics of a just-opened file must be pulled without a highlighting pass",
      )
    }

    @Test
    fun `workspace diagnostic refresh triggers a full re-pull`(): Unit = timeoutRunBlocking {
      (codeInsightFixture as CodeInsightTestFixtureImpl).canChangeDocumentDuringHighlighting(true)

      val serverSession = fakeLspIntegration.unstartedServerSession()
      val (virtualFile, expectedData) = addFileWithExpectedHighlighting("test.txt", """
      <error descr="stale">hello</error> world
      """.trimIndent())
      val uri by lazy { serverSession.fileUri(virtualFile) }

      serverSession.expectRequest(serverSession.DIAGNOSTIC, { it.textDocument.uri == uri && it.previousResultId == null }) {
        DocumentDiagnosticReport(RelatedFullDocumentDiagnosticReport(listOf(
          Diagnostic(Range(Position(0, 0), Position(0, 5)), "stale", DiagnosticSeverity.Error, null)
        )).apply { resultId = "r1" })
      }
      serverSession.openFile(virtualFile)
      checkHighlightingByPolling(expectedData)

      // The forced re-pull must not send previousResultId, so the server answers with a full report.
      serverSession.expectRequest(serverSession.DIAGNOSTIC, { it.textDocument.uri == uri && it.previousResultId == null }) {
        DocumentDiagnosticReport(RelatedFullDocumentDiagnosticReport(listOf(
          Diagnostic(Range(Position(0, 0), Position(0, 5)), "fresh", DiagnosticSeverity.Error, null)
        )))
      }
      serverSession.sendRequest(serverSession.WORKSPACE_DIAGNOSTIC_REFRESH) { }

      // No document edit happened. The fresh diagnostics must arrive anyway.
      val expected = createExpectedDataFromText("""<error descr="fresh">hello</error> world""")
      waitUntilAssertSucceeds {
        (codeInsightFixture as CodeInsightTestFixtureImpl).collectAndCheckHighlighting(expected)
      }
    }

    /**
     * A new `textDocument/diagnostic` registration replaces the previous one, so the results pulled through the
     * previous one are stale. The client pulls again for the open files and sends no `previousResultId`, as
     * vscode-languageclient does. A server can use this instead of `workspace/diagnostic/refresh`.
     */
    @Test
    @TestFor(issues = ["IJPL-256620"])
    fun `re-registering the diagnostic capability triggers a full re-pull`(): Unit = timeoutRunBlocking {
      (codeInsightFixture as CodeInsightTestFixtureImpl).canChangeDocumentDuringHighlighting(true)

      val serverSession = fakeLspIntegration.unstartedServerSession()
      val (virtualFile, expectedData) = addFileWithExpectedHighlighting("test.txt", """
      <error descr="stale">hello</error> world
      """.trimIndent())
      val uri by lazy { serverSession.fileUri(virtualFile) }

      serverSession.expectRequest(serverSession.DIAGNOSTIC, { it.textDocument.uri == uri && it.previousResultId == null }) {
        DocumentDiagnosticReport(RelatedFullDocumentDiagnosticReport(listOf(
          Diagnostic(Range(Position(0, 0), Position(0, 5)), "stale", DiagnosticSeverity.Error, null)
        )).apply { resultId = "r1" })
      }
      serverSession.openFile(virtualFile)
      checkHighlightingByPolling(expectedData)

      // The re-pull forced by the new registration must not send previousResultId either.
      serverSession.expectRequest(serverSession.DIAGNOSTIC, { it.textDocument.uri == uri && it.previousResultId == null }) {
        DocumentDiagnosticReport(RelatedFullDocumentDiagnosticReport(listOf(
          Diagnostic(Range(Position(0, 0), Position(0, 5)), "fresh", DiagnosticSeverity.Error, null)
        )))
      }
      serverSession.sendRequest(serverSession.UNREGISTER_CAPABILITY) {
        UnregistrationParams(listOf(Unregistration("diagnostic-id", "textDocument/diagnostic")))
      }
      serverSession.sendRequest(serverSession.REGISTER_CAPABILITY) {
        RegistrationParams(listOf(Registration("diagnostic-id", "textDocument/diagnostic", DiagnosticRegistrationOptions())))
      }

      val expected = createExpectedDataFromText("""<error descr="fresh">hello</error> world""")
      waitUntilAssertSucceeds {
        (codeInsightFixture as CodeInsightTestFixtureImpl).collectAndCheckHighlighting(expected)
      }
    }

    /**
     * [com.intellij.platform.lsp.api.LspClient.invalidateServerResults]: the IDE changed what the server bases
     * its answers on, so nothing it answered before can be trusted, and no server request says so.
     */
    @Test
    @TestFor(issues = ["IJPL-256620"])
    fun `invalidating server results triggers a full re-pull`(): Unit = timeoutRunBlocking {
      (codeInsightFixture as CodeInsightTestFixtureImpl).canChangeDocumentDuringHighlighting(true)

      val serverSession = fakeLspIntegration.unstartedServerSession()
      val (virtualFile, expectedData) = addFileWithExpectedHighlighting("test.txt", """
      <error descr="stale">hello</error> world
      """.trimIndent())
      val uri by lazy { serverSession.fileUri(virtualFile) }

      serverSession.expectRequest(serverSession.DIAGNOSTIC, { it.textDocument.uri == uri && it.previousResultId == null }) {
        DocumentDiagnosticReport(RelatedFullDocumentDiagnosticReport(listOf(
          Diagnostic(Range(Position(0, 0), Position(0, 5)), "stale", DiagnosticSeverity.Error, null)
        )).apply { resultId = "r1" })
      }
      serverSession.openFile(virtualFile)
      checkHighlightingByPolling(expectedData)

      serverSession.expectRequest(serverSession.DIAGNOSTIC, { it.textDocument.uri == uri && it.previousResultId == null }) {
        DocumentDiagnosticReport(RelatedFullDocumentDiagnosticReport(listOf(
          Diagnostic(Range(Position(0, 0), Position(0, 5)), "fresh", DiagnosticSeverity.Error, null)
        )))
      }
      fakeLspIntegration.client.invalidateServerResults()

      val expected = createExpectedDataFromText("""<error descr="fresh">hello</error> world""")
      waitUntilAssertSucceeds {
        (codeInsightFixture as CodeInsightTestFixtureImpl).collectAndCheckHighlighting(expected)
      }
    }

    /**
     * The reopened document keeps its stamp, so only `didClose` tells the client that the server may answer
     * differently now, for example after a change in another file.
     */
    @Test
    @TestFor(issues = ["IJPL-256855"])
    fun `reopened file triggers a full re-pull`(): Unit = timeoutRunBlocking {
      (codeInsightFixture as CodeInsightTestFixtureImpl).canChangeDocumentDuringHighlighting(true)

      // No highlighting markup in the file: stripping it would leave the document unsaved, and no didClose is sent for that.
      val serverSession = fakeLspIntegration.unstartedServerSession()
      val virtualFile = codeInsightFixture.addFileToProject("test.txt", "hello world").virtualFile
      val uri by lazy { serverSession.fileUri(virtualFile) }

      serverSession.expectRequest(serverSession.DIAGNOSTIC, { it.textDocument.uri == uri && it.previousResultId == null }) {
        DocumentDiagnosticReport(RelatedFullDocumentDiagnosticReport(listOf(
          Diagnostic(Range(Position(0, 0), Position(0, 5)), "stale", DiagnosticSeverity.Error, null)
        )).apply { resultId = "r1" })
      }
      serverSession.openFile(virtualFile)
      checkHighlightingByPolling(createExpectedDataFromText("""<error descr="stale">hello</error> world"""))

      val didClose = serverSession.expectNotification(serverSession.DID_CLOSE) { it.textDocument.uri == uri }
      withContext(Dispatchers.EDT) {
        FileEditorManager.getInstance(project).closeFile(virtualFile)
      }
      didClose.await()

      serverSession.expectRequest(serverSession.DIAGNOSTIC, { it.textDocument.uri == uri && it.previousResultId == null }) {
        DocumentDiagnosticReport(RelatedFullDocumentDiagnosticReport(listOf(
          Diagnostic(Range(Position(0, 0), Position(0, 5)), "fresh", DiagnosticSeverity.Error, null)
        )))
      }
      withContext(Dispatchers.EDT) {
        codeInsightFixture.openFileInEditor(virtualFile)
      }

      val expected = createExpectedDataFromText("""<error descr="fresh">hello</error> world""")
      waitUntilAssertSucceeds {
        (codeInsightFixture as CodeInsightTestFixtureImpl).collectAndCheckHighlighting(expected)
      }
    }
  }

  @Nested
  inner class WolfTheProblemSolverInterop {
    private val fakeLspIntegration by projectFixture.fakeLspIntegrationFixture(
      configureServerCapabilities = {
        diagnosticProvider = DiagnosticRegistrationOptions()
      },
    )

    private val filterFixture = projectFixture.problemFileHighlightFilterFixture()
    private val wolf by wolfFixture(projectFixture, filterFixture)

    @Test
    fun `error diagnostics are reported to WolfTheProblemSolver`(): Unit = timeoutRunBlocking {
      (codeInsightFixture as CodeInsightTestFixtureImpl).canChangeDocumentDuringHighlighting(true)

      val serverSession = fakeLspIntegration.unstartedServerSession()
      val (virtualFile, expectedData) = addFileWithExpectedHighlighting("test.txt", """
      <error descr="error">hello</error> world
      """.trimIndent())

      serverSession.expectRequest(serverSession.DIAGNOSTIC, { it.textDocument.uri == serverSession.fileUri(virtualFile) }) {
        DocumentDiagnosticReport(RelatedFullDocumentDiagnosticReport(listOf(
          Diagnostic(Range(Position(0, 0), Position(0, 5)), "error", DiagnosticSeverity.Error, null)
        )))
      }
      serverSession.openFile(virtualFile)

      checkHighlightingByPolling(expectedData)

      // reportErrorsToWolf runs asynchronously after highlights are applied to the editor
      waitUntilAssertSucceeds(message = "File with error diagnostics should be reported as a problem file") {
        assertTrue(wolf.isProblemFile(virtualFile))
      }
    }

    @Test
    fun `no problemsChanged fires when LSP server reports no diagnostics`(): Unit = timeoutRunBlocking {
      (codeInsightFixture as CodeInsightTestFixtureImpl).canChangeDocumentDuringHighlighting(true)

      val serverSession = fakeLspIntegration.unstartedServerSession()
      val (virtualFile, expectedData) = addFileWithExpectedHighlighting("test.txt", "hello world")

      serverSession.expectRequest(serverSession.DIAGNOSTIC, { it.textDocument.uri == serverSession.fileUri(virtualFile) }) {
        DocumentDiagnosticReport(RelatedFullDocumentDiagnosticReport(emptyList()))
      }
      serverSession.openFile(virtualFile)

      val recorder = ProblemEventRecorder().subscribe(project, codeInsightFixture.testRootDisposable)

      checkHighlightingByPolling(expectedData)

      // The pass calls reportErrorsToWolf asynchronously after applying highlights; give it time to run
      // so any spurious event would be observed.
      delay(500)

      assertEquals(emptySet<VirtualFile>(), recorder.appeared)
      assertEquals(emptySet<VirtualFile>(), recorder.changed,
                   "clearProblemsFromExternalSource must not fire problemsChanged when the LSP source was never registered")
      assertEquals(emptySet<VirtualFile>(), recorder.disappeared)
    }

    @Test
    fun `Wolf reflects errors that appear and then get cleared by a fresh server response`(): Unit = timeoutRunBlocking {
      (codeInsightFixture as CodeInsightTestFixtureImpl).canChangeDocumentDuringHighlighting(true)

      val serverSession = fakeLspIntegration.unstartedServerSession()
      val (virtualFile, expectedData) = addFileWithExpectedHighlighting("test.txt", """
      <error descr="error">hello</error> world
      """.trimIndent())
      val uri by lazy { serverSession.fileUri(virtualFile) }

      // Phase 1: server reports an error.
      serverSession.expectRequest(serverSession.DIAGNOSTIC, { it.textDocument.uri == uri }) {
        DocumentDiagnosticReport(RelatedFullDocumentDiagnosticReport(listOf(
          Diagnostic(Range(Position(0, 0), Position(0, 5)), "error", DiagnosticSeverity.Error, null)
        )))
      }
      serverSession.openFile(virtualFile)

      checkHighlightingByPolling(expectedData)

      waitUntilAssertSucceeds(message = "Wolf must register the file after the first error diagnostic") {
        assertTrue(wolf.isProblemFile(virtualFile))
      }

      // Phase 2: edit the document and have the server reply with no diagnostics.
      serverSession.expectRequest(serverSession.DIAGNOSTIC, { it.textDocument.uri == uri }) {
        DocumentDiagnosticReport(RelatedFullDocumentDiagnosticReport(emptyList()))
      }
      writeCommandAction(project, "") {
        codeInsightFixture.editor.document.insertString(0, " ")
      }
      val noErrors = createExpectedDataFromText(" hello world")
      (codeInsightFixture as CodeInsightTestFixtureImpl).checkHighlightingRetrying(noErrors, initialCheck = true)

      waitUntilAssertSucceeds(message = "Wolf must unregister the file once the LSP errors are cleared") {
        assertFalse(wolf.isProblemFile(virtualFile))
      }
    }

    /**
     * After the user clears the entire file, the cache returns pending-edit-adjusted (empty) diagnostics even though
     * the server hasn't responded with anything new. The pass's Wolf write must still go through, otherwise Wolf would
     * stay stale (errors registered) until the server eventually responded.
     */
    @Test
    fun `Wolf clears via pending-edit-adjusted snapshot without waiting for new server diagnostics`(): Unit = timeoutRunBlocking {
      (codeInsightFixture as CodeInsightTestFixtureImpl).canChangeDocumentDuringHighlighting(true)

      val serverSession = fakeLspIntegration.unstartedServerSession()
      val (virtualFile, expectedData) = addFileWithExpectedHighlighting("test.txt", """
      <error descr="error">hello</error> world
      """.trimIndent())
      val uri by lazy { serverSession.fileUri(virtualFile) }

      // Phase 1: the server answers a single pull with an error; reactive path writes Wolf and bumps the gen.
      serverSession.expectRequest(serverSession.DIAGNOSTIC, { it.textDocument.uri == uri }) {
        DocumentDiagnosticReport(RelatedFullDocumentDiagnosticReport(listOf(
          Diagnostic(Range(Position(0, 0), Position(0, 5)), "error", DiagnosticSeverity.Error, null)
        )))
      }
      serverSession.openFile(virtualFile)

      checkHighlightingByPolling(expectedData)

      waitUntilAssertSucceeds(message = "Wolf must register the file after the initial pull") {
        assertTrue(wolf.isProblemFile(virtualFile))
      }

      // Phase 2: delete the document. Do NOT register a second pull response — the next pull returns null,
      // which short-circuits the cache before any refresh / gen bump. The only remaining
      // path to clearing Wolf is the pass's pending-edit-adjusted (empty) snapshot at the same observedGen.
      writeCommandAction(project, "") {
        codeInsightFixture.editor.document.setText("")
      }
      val noErrors = createExpectedDataFromText("")
      (codeInsightFixture as CodeInsightTestFixtureImpl).collectAndCheckHighlighting(noErrors)

      waitUntilAssertSucceeds(
        message = "Wolf must unregister the file from the pass's pending-edit-driven write, without a new server response"
      ) {
        assertFalse(wolf.isProblemFile(virtualFile))
      }
    }

    @Test
    fun `a push for a closed file with no loaded document clears its problem mark`(): Unit = timeoutRunBlocking {
      // No daemon runs in this test: instantiate the pass registrar, so it assigns LspHighlightingApplier.GROUP_ID.
      TextEditorHighlightingPassRegistrar.getInstance(project)
      val serverSession = fakeLspIntegration.unstartedServerSession()
      val virtualFile = codeInsightFixture.addFileToProject("closedWithMark.txt", "hello world").virtualFile
      val uri by lazy { serverSession.fileUri(virtualFile) }
      serverSession.expectRequest(serverSession.DIAGNOSTIC, { it.textDocument.uri == uri }) {
        DocumentDiagnosticReport(RelatedFullDocumentDiagnosticReport(listOf(
          Diagnostic(Range(Position(0, 0), Position(0, 5)), "error", DiagnosticSeverity.Error, null)
        )))
      }
      val didOpen = serverSession.expectNotification(serverSession.DID_OPEN) { it.textDocument.uri == uri }
      // Not through the fixture: its editor would keep the document after the close.
      FileEditorManager.getInstance(project).openFile(virtualFile, FileEditorOpenRequest.defaults())
      didOpen.await()
      waitUntilAssertSucceeds(message = "Wolf must register the file after the pull") {
        assertTrue(wolf.isProblemFile(virtualFile))
      }

      val didClose = serverSession.expectNotification(serverSession.DID_CLOSE) { it.textDocument.uri == uri }
      withContext(Dispatchers.EDT) {
        FileEditorManager.getInstance(project).closeFile(virtualFile)
      }
      didClose.await()
      awaitDocumentCollected(virtualFile)
      assertTrue(wolf.isProblemFile(virtualFile), "the close alone must not clear the mark")

      serverSession.sendNotification(serverSession.PUBLISH_DIAGNOSTICS) {
        PublishDiagnosticsParams(uri, listOf(
          Diagnostic(Range(Position(0, 0), Position(0, 5)), "error", DiagnosticSeverity.Error, null)
        ))
      }
      waitUntilAssertSucceeds(message = "Wolf must unregister a file that no client has open") {
        assertFalse(wolf.isProblemFile(virtualFile))
      }
    }
  }

  /**
   * Tests that LSP diagnostics with ranges not aligned to PsiElement boundaries are highlighted correctly.
   * Uses [SpaceTokenizingLanguage][com.intellij.platform.lsp.common.SpaceTokenizingLanguage] where each word is a separate PsiElement.
   */
  @Nested
  inner class MismatchedPsiElementRanges {
    @Suppress("unused")
    private val spaceTokenizingLang = spaceTokenizingLanguageFixture()

    private val fakeLspIntegration by projectFixture.fakeLspIntegrationFixture(
      configureServerCapabilities = {
        diagnosticProvider = DiagnosticRegistrationOptions()
      },
    )

    @Test
    fun `diagnostic range partially covers a single word element`(): Unit = timeoutRunBlocking {
      (codeInsightFixture as CodeInsightTestFixtureImpl).canChangeDocumentDuringHighlighting(true)

      val serverSession = fakeLspIntegration.unstartedServerSession()
      val (text, expectedData) = stripHighlightingMarkup("""
      he<error descr="mid-word error">ll</error>o <error descr="boundary error">wor</error>ld foo
      """.trimIndent())

      // The file exists only once configureByText creates it, so the predicate matches its extension
      val extension = ".${SpaceTokenizingFileType.defaultExtension}"
      serverSession.expectRequest(serverSession.DIAGNOSTIC, { it.textDocument.uri.endsWith(extension) }) {
        DocumentDiagnosticReport(RelatedFullDocumentDiagnosticReport(listOf(
          Diagnostic(Range(Position(0, 2), Position(0, 4)), "mid-word error", DiagnosticSeverity.Error, null),
          Diagnostic(Range(Position(0, 6), Position(0, 9)), "boundary error", DiagnosticSeverity.Error, null),
        )))
      }
      assertCustomPsiTree(codeInsightFixture.configureByText(SpaceTokenizingFileType, text))

      checkHighlightingByPolling(expectedData)
    }

    @Test
    fun `diagnostic range spans across word elements and whitespace`(): Unit = timeoutRunBlocking {
      (codeInsightFixture as CodeInsightTestFixtureImpl).canChangeDocumentDuringHighlighting(true)

      val serverSession = fakeLspIntegration.unstartedServerSession()
      val (text, expectedData) = stripHighlightingMarkup("""
      hel<error descr="cross-boundary error">lo wo</error>rld<error descr="trailing error"> foo</error>
      """.trimIndent())

      // The file exists only once configureByText creates it, so the predicate matches its extension
      val extension = ".${SpaceTokenizingFileType.defaultExtension}"
      serverSession.expectRequest(serverSession.DIAGNOSTIC, { it.textDocument.uri.endsWith(extension) }) {
        DocumentDiagnosticReport(RelatedFullDocumentDiagnosticReport(listOf(
          Diagnostic(Range(Position(0, 3), Position(0, 8)), "cross-boundary error", DiagnosticSeverity.Error, null),
          Diagnostic(Range(Position(0, 11), Position(0, 15)), "trailing error", DiagnosticSeverity.Error, null),
        )))
      }
      assertCustomPsiTree(codeInsightFixture.configureByText(SpaceTokenizingFileType, text))

      checkHighlightingByPolling(expectedData)
    }
  }

  @Nested
  inner class DiagnosticsClearedOnServerStop {
    private val fakeLspIntegration by projectFixture.fakeLspIntegrationFixture()

    @Test
    fun `diagnostics are cleared when the server stops`(): Unit = timeoutRunBlocking {
      val virtualFile = codeInsightFixture.configureByText("test.txt", """
      <error descr="test error">hello</error> world
      """.trimIndent()).virtualFile
      val serverSession = fakeLspIntegration.serverSession(virtualFile)
      val uri = serverSession.fileUri(virtualFile)

      val publishJob = launch(start = CoroutineStart.LAZY) {
        serverSession.sendNotification(serverSession.PUBLISH_DIAGNOSTICS) {
          PublishDiagnosticsParams(uri, listOf(
            Diagnostic(Range(Position(0, 0), Position(0, 5)), "test error", DiagnosticSeverity.Error, "fake")
          ))
        }
      }

      val verifyDiagnosticsShown = async(start = CoroutineStart.UNDISPATCHED) {
        codeInsightFixture.checkHighlightingRetrying()
      }
      publishJob.start()
      verifyDiagnosticsShown.await()

      LspClientManager.getInstance(project).stopClients(fakeLspIntegration.providerClass)

      val expectedClean = createExpectedDataFromText("hello world")
      (codeInsightFixture as CodeInsightTestFixtureImpl).collectAndCheckHighlighting(expectedClean)
    }
  }

  /**
   * The reactive apply can run after the user typed but before the daemon reparsed the file.
   * The live document already contains the freshly typed text, but the committed PsiFile — which
   * `AnnotationBuilder.range` validates against — is still shorter. A diagnostic in the typed tail
   * shouldn't throw "Range must be inside element being annotated".
   */
  @Nested
  inner class UncommittedPsiReparse {
    private val fakeLspIntegration by projectFixture.fakeLspIntegrationFixture()

    @Test
    fun `diagnostic in not-yet-reparsed region is skipped without exception`(): Unit = timeoutRunBlocking {
      val fixture = codeInsightFixture as CodeInsightTestFixtureImpl
      fixture.canChangeDocumentDuringHighlighting(true)

      val psiFile = fixture.configureByText("test.txt", "hello world")
      val virtualFile = psiFile.virtualFile
      val document = fixture.editor.document
      val serverSession = fakeLspIntegration.serverSession(virtualFile)
      val uri = serverSession.fileUri(virtualFile)

      // Publish a diagnostic on "world" while the PSI is still consistent
      val diagnosticsArrived = async(start = CoroutineStart.UNDISPATCHED) {
        awaitDiagnosticsFromLspServer(project, virtualFile)
      }
      serverSession.sendNotification(serverSession.PUBLISH_DIAGNOSTICS) {
        PublishDiagnosticsParams(uri, listOf(
          Diagnostic(Range(Position(0, 6), Position(0, 11)), "moving error", DiagnosticSeverity.Error, "fake")
        ))
      }
      diagnosticsArrived.await()
      fixture.collectAndCheckHighlighting(createExpectedDataFromText("hello <error>world</error>"))

      // Insert text before the diagnostic and collect highlights inside the same write action, so no reparse
      // (which needs its own write action) can run in between. The cached range follows the edit into the
      // not-yet-reparsed tail, past the committed PsiFile that AnnotationBuilder.range validates against.
      // This is the reactive collection path from the crash stacktrace (collectHighlightInfos -> createAnnotation).
      val psiDocumentManager = PsiDocumentManager.getInstance(project)
      val uncommitedTextRange = psiFile.textRange
      val highlights = writeCommandAction(project, "") {
        document.insertString(0, "prefix line\n")
        assertTrue(psiDocumentManager.isUncommited(document), "PSI must be uncommitted when highlights are collected")
        assertTrue(document.textLength > uncommitedTextRange.endOffset, "document must outgrow committed PSI")
        LspHighlightingApplier.getInstance(project).collectHighlightInfos(psiFile, virtualFile, document)
      }
      assertTrue(
        highlights.none { it.endOffset > uncommitedTextRange.endOffset },
        "no highlight may point past the committed PSI: $highlights",
      )
    }

    @Test
    fun `diagnostic in freshly typed region is shown after reparse`(): Unit = timeoutRunBlocking {
      val fixture = codeInsightFixture as CodeInsightTestFixtureImpl
      fixture.canChangeDocumentDuringHighlighting(true)

      val virtualFile = fixture.configureByText("test.txt", "hello world").virtualFile
      val serverSession = fakeLspIntegration.serverSession(virtualFile)
      val uri = serverSession.fileUri(virtualFile)

      writeCommandAction(project, "") {
        fixture.editor.document.insertString(fixture.editor.document.textLength, "\nBOOM")
      }

      serverSession.sendNotification(serverSession.PUBLISH_DIAGNOSTICS) {
        PublishDiagnosticsParams(uri, listOf(
          Diagnostic(Range(Position(1, 0), Position(1, 4)), "boom error", DiagnosticSeverity.Error, "fake")
        ))
      }

      val expected = createExpectedDataFromText("hello world\n<error descr=\"boom error\">BOOM</error>")
      // checkHighlightingRetrying calls commitAllDocuments so this test doesn't really check the reactive path, but it triggers the pass
      fixture.checkHighlightingRetrying(expected, initialCheck = true)
    }
  }

  private fun createExpectedDataFromText(afterText: String): ExpectedHighlightingData = stripHighlightingMarkup(afterText).second

  /**
   * Creates [name] with [markupText] without its expected-highlighting markup, and returns the file and the expected highlighting.
   * The server gets the text without the markup in didOpen, so the pull right after didOpen is for the final text.
   */
  private fun addFileWithExpectedHighlighting(name: String, markupText: String): Pair<VirtualFile, ExpectedHighlightingData> {
    val (text, data) = stripHighlightingMarkup(markupText)
    return codeInsightFixture.addFileToProject(name, text).virtualFile to data
  }

  /** Returns [markupText] without its expected-highlighting markup, and the expected highlighting. */
  private fun stripHighlightingMarkup(markupText: String): Pair<String, ExpectedHighlightingData> {
    val document = DocumentImpl(StreamUtil.convertSeparators(markupText))
    val data = ExpectedHighlightingData(document, true, true, false)
    data.init()
    return document.text to data
  }

  /** Opens [file] in the editor and waits until the server got didOpen for it. */
  private suspend fun FakeLspServerSession.openFile(file: VirtualFile) {
    val opened = expectNotification(DID_OPEN) { it.textDocument.uri == fileUri(file) }
    codeInsightFixture.configureFromExistingVirtualFile(file)
    opened.await()
  }

  /**
   * Waits on another thread until the document of [file] is collected.
   * Only the non-suspending [documentWatcher] has the document in a local, so no continuation keeps it.
   */
  private suspend fun awaitDocumentCollected(file: VirtualFile) {
    val watcher = documentWatcher(file)
    withContext(Dispatchers.IO) { watcher.ensureCollectedWithinTimeout(10_000) }
  }

  private fun documentWatcher(file: VirtualFile): GCWatcher =
    GCWatcher.tracking(listOfNotNull(FileDocumentManager.getInstance().getCachedDocument(file)))

  private suspend fun checkHighlightingByPolling(data: ExpectedHighlightingData) {
    waitUntilAssertSucceeds {
      (codeInsightFixture as CodeInsightTestFixtureImpl).collectAndCheckHighlighting(data)
    }
  }
}

private class ProblemEventRecorder : ProblemListener {
  val appeared: MutableSet<VirtualFile> = Collections.synchronizedSet(mutableSetOf())
  val changed: MutableSet<VirtualFile> = Collections.synchronizedSet(mutableSetOf())
  val disappeared: MutableSet<VirtualFile> = Collections.synchronizedSet(mutableSetOf())

  fun subscribe(project: Project, parent: Disposable): ProblemEventRecorder {
    project.messageBus.connect(parent).subscribe(ProblemListener.TOPIC, this)
    return this
  }

  override fun problemsAppeared(file: VirtualFile) { appeared.add(file) }
  override fun problemsChanged(file: VirtualFile) { changed.add(file) }
  override fun problemsDisappeared(file: VirtualFile) { disappeared.add(file) }
}
