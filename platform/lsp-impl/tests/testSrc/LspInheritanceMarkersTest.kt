package com.intellij.platform.lsp

import com.intellij.codeInsight.daemon.GutterIconNavigationHandler
import com.intellij.codeInsight.daemon.LineMarkerInfo.LineMarkerGutterIconRenderer
import com.intellij.codeInsight.daemon.impl.DaemonCodeAnalyzerEx
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.command.writeCommandAction
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.ui.popup.JBPopup
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.lsp.api.customization.LspCustomization
import com.intellij.platform.lsp.api.customization.LspDocumentSymbolCustomizer
import com.intellij.platform.lsp.api.customization.LspDocumentSymbolDisabled
import com.intellij.platform.lsp.api.customization.LspGoToImplementationCustomizer
import com.intellij.platform.lsp.api.customization.LspGoToImplementationSupport
import com.intellij.platform.lsp.api.customization.LspInheritanceMarkersCustomizer
import com.intellij.platform.lsp.api.customization.LspInheritanceMarkersSupport
import com.intellij.platform.lsp.api.customization.LspTypeHierarchyCustomizer
import com.intellij.platform.lsp.api.customization.LspTypeHierarchySupport
import com.intellij.platform.lsp.common.FakeLspServerSession
import com.intellij.platform.lsp.common.UnansweredRequest
import com.intellij.platform.lsp.common.fakeLspIntegrationFixture
import com.intellij.platform.lsp.impl.features.highlightingCommon.LspHighlightingCache
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightFixture
import com.intellij.psi.PsiElement
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.common.waitUntilAssertSucceeds
import com.intellij.testFramework.fixtures.impl.CodeInsightTestFixtureImpl
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.ui.SimpleColoredComponent
import com.intellij.ui.UiInterceptors
import com.intellij.util.ui.UIUtil
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.eclipse.lsp4j.DocumentSymbol
import org.eclipse.lsp4j.DocumentSymbolRegistrationOptions
import org.eclipse.lsp4j.ImplementationRegistrationOptions
import org.eclipse.lsp4j.Location
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.Registration
import org.eclipse.lsp4j.RegistrationParams
import org.eclipse.lsp4j.SymbolKind
import org.eclipse.lsp4j.TextDocumentContentRegistrationOptions
import org.eclipse.lsp4j.TextDocumentContentResult
import org.eclipse.lsp4j.TypeHierarchyItem
import org.eclipse.lsp4j.TypeHierarchyRegistrationOptions
import org.eclipse.lsp4j.WorkspaceServerCapabilities
import org.eclipse.lsp4j.jsonrpc.messages.Either
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import javax.swing.JList
import kotlin.time.Duration

@TestApplication
internal class LspInheritanceMarkersTest {
  companion object {
    private val tempDirFixture = tempPathFixture()
    private val projectFixture = projectFixture(tempDirFixture, openAfterCreation = true)
    private val project by projectFixture

    @Suppress("unused")
    private val moduleFixture = projectFixture.moduleFixture(tempDirFixture, addPathToSourceRoot = true)
  }

  private val codeInsightFixture by codeInsightFixture(projectFixture, tempDirFixture)

  @BeforeEach
  fun setUp() {
    LspHighlightingCache.quiescenceDelayOverride = Duration.ZERO
  }

  @AfterEach
  fun tearDown() {
    LspHighlightingCache.quiescenceDelayOverride = null
  }

  /**
   * A marker response can arrive while a test highlighting pass still runs.
   * The daemon restart from [com.intellij.platform.lsp.impl.features.LspFeaturesRefreshing.restartDaemonForFile]
   * then counts as a model change for the strict test assertion.
   * Allow it, like the other reactive LSP feature tests do.
   */
  private fun configureFile(name: String, text: String): VirtualFile {
    (codeInsightFixture as CodeInsightTestFixtureImpl).canChangeDocumentDuringHighlighting(true)
    return codeInsightFixture.configureByText(name, text).virtualFile
  }

  /**
   * Opens [virtualFile] in the editor, like [configureFile], and waits until the server got didOpen.
   * The client pulls the markers right after didOpen, so the test first creates the file and sets up the expectations
   * on an unstarted [serverSession]. The server starts when the file opens, so the expectations read the URI of the file lazily.
   */
  private suspend fun openFile(serverSession: FakeLspServerSession, virtualFile: VirtualFile) {
    (codeInsightFixture as CodeInsightTestFixtureImpl).canChangeDocumentDuringHighlighting(true)
    val opened = serverSession.expectNotification(serverSession.DID_OPEN) { it.textDocument.uri == serverSession.fileUri(virtualFile) }
    codeInsightFixture.configureFromExistingVirtualFile(virtualFile)
    opened.await()
  }

  private suspend fun gutterTooltips(): List<String?> {
    // findAllGutters runs highlighting itself, so it must stay outside the read action.
    val gutters = codeInsightFixture.findAllGutters()
    return readAction { gutters.map { it.tooltipText } }
  }

  @Nested
  inner class StaticRegistration {
    private val fakeLspIntegration by projectFixture.fakeLspIntegrationFixture(
      lspCustomization = InheritanceMarkersTestCustomization(),
      configureServerCapabilities = {
        documentSymbolProvider = Either.forLeft(true)
        implementationProvider = Either.forLeft(true)
        typeHierarchyProvider = Either.forLeft(true)
      },
    )

    @Test
    fun `method of a subtyped class gets the overridden marker`() = timeoutRunBlocking {
      val serverSession = fakeLspIntegration.unstartedServerSession()
      val virtualFile = codeInsightFixture.addFileToProject("markers1.txt", "class C { fun foo() }").virtualFile
      val fileUri by lazy { serverSession.fileUri(virtualFile) }

      serverSession.expectRequest(serverSession.DOCUMENT_SYMBOL, { it.textDocument.uri == fileUri }) {
        val member = methodSymbol("foo", selectionRange = range(0, 14, 0, 17))
        listOf(Either.forRight(classSymbol("C", SymbolKind.Class, range(0, 6, 0, 7), member)))
      }
      serverSession.expectRequest(serverSession.PREPARE_TYPE_HIERARCHY, { it.position == Position(0, 6) }) {
        listOf(typeHierarchyItem("C", fileUri, range(0, 6, 0, 7)))
      }
      serverSession.expectRequest(serverSession.TYPE_HIERARCHY_SUBTYPES) {
        listOf(typeHierarchyItem("Sub", fileUri, range(0, 8, 0, 9)))
      }
      serverSession.expectRequest(serverSession.IMPLEMENTATION, { it.position == Position(0, 14) }) {
        Either.forLeft(listOf(Location(fileUri, range(0, 10, 0, 11))))
      }

      openFile(serverSession, virtualFile)
      waitUntilAssertSucceeds(message = "The gutter markers are not shown") {
        codeInsightFixture.doHighlighting()
        assertEquals(listOf("Has subtypes", "Is overridden"), gutterTooltips().sortedBy { it })
      }
      serverSession.awaitExpected()
    }

    @Test
    fun `interface and its member get the implemented markers`() = timeoutRunBlocking {
      val serverSession = fakeLspIntegration.unstartedServerSession()
      val virtualFile = codeInsightFixture.addFileToProject("markers2.txt", "interface I { fun m() }").virtualFile
      val fileUri by lazy { serverSession.fileUri(virtualFile) }

      serverSession.expectRequest(serverSession.DOCUMENT_SYMBOL, { it.textDocument.uri == fileUri }) {
        val member = methodSymbol("m", selectionRange = range(0, 18, 0, 19))
        listOf(Either.forRight(classSymbol("I", SymbolKind.Interface, range(0, 10, 0, 11), member)))
      }
      serverSession.expectRequest(serverSession.IMPLEMENTATION, { it.position == Position(0, 18) }) {
        Either.forLeft(listOf(Location(fileUri, range(0, 0, 0, 1))))
      }
      serverSession.expectRequest(serverSession.PREPARE_TYPE_HIERARCHY, { it.position == Position(0, 10) }) {
        listOf(typeHierarchyItem("I", fileUri, range(0, 10, 0, 11)))
      }
      serverSession.expectRequest(serverSession.TYPE_HIERARCHY_SUBTYPES) {
        listOf(typeHierarchyItem("Impl", fileUri, range(0, 14, 0, 15)))
      }

      openFile(serverSession, virtualFile)
      waitUntilAssertSucceeds(message = "The gutter markers are not shown") {
        codeInsightFixture.doHighlighting()
        assertEquals(listOf("Has implementations", "Has implementations"), gutterTooltips())
      }
      serverSession.awaitExpected()
    }

    @Test
    fun `markers are pulled without a highlighting pass when the file opens before the server runs`() = timeoutRunBlocking {
      val serverSession = fakeLspIntegration.unstartedServerSession()
      val virtualFile = codeInsightFixture.addFileToProject("beforeServer.txt", "interface I { fun m() }").virtualFile
      val fileUri by lazy { serverSession.fileUri(virtualFile) }

      serverSession.expectRequest(serverSession.DOCUMENT_SYMBOL, { it.textDocument.uri == fileUri }) {
        val member = methodSymbol("m", selectionRange = range(0, 18, 0, 19))
        listOf(Either.forRight(classSymbol("I", SymbolKind.Interface, range(0, 10, 0, 11), member)))
      }
      serverSession.expectRequest(serverSession.IMPLEMENTATION, { it.position == Position(0, 18) }) {
        Either.forLeft(listOf(Location(fileUri, range(0, 0, 0, 1))))
      }
      serverSession.expectRequest(serverSession.PREPARE_TYPE_HIERARCHY, { it.position == Position(0, 10) }) {
        listOf(typeHierarchyItem("I", fileUri, range(0, 10, 0, 11)))
      }
      serverSession.expectRequest(serverSession.TYPE_HIERARCHY_SUBTYPES) {
        listOf(typeHierarchyItem("Impl", fileUri, range(0, 14, 0, 15)))
      }

      openFile(serverSession, virtualFile)
      serverSession.awaitExpected()

      waitUntilAssertSucceeds(message = "The gutter markers are not shown") {
        assertEquals(listOf("Has implementations", "Has implementations"), gutterTooltips())
      }
    }

    @Test
    fun `empty results produce no markers`() = timeoutRunBlocking {
      val serverSession = fakeLspIntegration.unstartedServerSession()
      val virtualFile = codeInsightFixture.addFileToProject("markers3.txt", "interface I { fun m() }").virtualFile
      val fileUri by lazy { serverSession.fileUri(virtualFile) }

      serverSession.expectRequest(serverSession.DOCUMENT_SYMBOL, { it.textDocument.uri == fileUri }) {
        val member = methodSymbol("m", selectionRange = range(0, 18, 0, 19))
        listOf(Either.forRight(classSymbol("I", SymbolKind.Interface, range(0, 10, 0, 11), member)))
      }
      serverSession.expectRequest(serverSession.IMPLEMENTATION, { it.position == Position(0, 18) }) {
        Either.forLeft(emptyList())
      }
      serverSession.expectRequest(serverSession.PREPARE_TYPE_HIERARCHY, { it.position == Position(0, 10) }) {
        listOf(typeHierarchyItem("I", fileUri, range(0, 10, 0, 11)))
      }
      serverSession.expectRequest(serverSession.TYPE_HIERARCHY_SUBTYPES) { emptyList() }

      openFile(serverSession, virtualFile)
      codeInsightFixture.doHighlighting()
      serverSession.awaitExpected()

      codeInsightFixture.doHighlighting()
      assertTrue(gutterTooltips().isEmpty(), "No gutter markers expected for empty results")
    }

    @Test
    fun `class without subtypes suppresses its method queries`() = timeoutRunBlocking {
      val serverSession = fakeLspIntegration.unstartedServerSession()
      val virtualFile = codeInsightFixture.addFileToProject("markers7.txt", "class C { fun foo() }").virtualFile
      val fileUri by lazy { serverSession.fileUri(virtualFile) }

      serverSession.expectRequest(serverSession.DOCUMENT_SYMBOL, { it.textDocument.uri == fileUri }) {
        val member = methodSymbol("foo", selectionRange = range(0, 14, 0, 17))
        listOf(Either.forRight(classSymbol("C", SymbolKind.Class, range(0, 6, 0, 7), member)))
      }
      serverSession.expectRequest(serverSession.PREPARE_TYPE_HIERARCHY, { it.position == Position(0, 6) }) {
        listOf(typeHierarchyItem("C", fileUri, range(0, 6, 0, 7)))
      }
      serverSession.expectRequest(serverSession.TYPE_HIERARCHY_SUBTYPES) { emptyList() }
      val implementationRequested = serverSession.expectRequest(serverSession.IMPLEMENTATION) { Either.forLeft(emptyList()) }

      openFile(serverSession, virtualFile)
      codeInsightFixture.doHighlighting()
      delay(500)

      assertFalse(implementationRequested.isCompleted, "A method of a class without subtypes must not be queried")
      assertTrue(gutterTooltips().isEmpty())
      // Releases the never-matched expectation, so the test scope can finish.
      implementationRequested.cancel()
    }

    @Test
    fun `top-level function is not queried`() = timeoutRunBlocking {
      val serverSession = fakeLspIntegration.unstartedServerSession()
      val virtualFile = codeInsightFixture.addFileToProject("markers8.txt", "fun foo() {}").virtualFile
      val fileUri by lazy { serverSession.fileUri(virtualFile) }

      serverSession.expectRequest(serverSession.DOCUMENT_SYMBOL, { it.textDocument.uri == fileUri }) {
        listOf(Either.forRight(methodSymbol("foo", selectionRange = range(0, 4, 0, 7))))
      }
      val implementationRequested = serverSession.expectRequest(serverSession.IMPLEMENTATION) { Either.forLeft(emptyList()) }

      openFile(serverSession, virtualFile)
      codeInsightFixture.doHighlighting()
      delay(500)

      assertFalse(implementationRequested.isCompleted, "A top-level function must not be queried")
      assertTrue(gutterTooltips().isEmpty())
      // Releases the never-matched expectation, so the test scope can finish.
      implementationRequested.cancel()
    }

    @Test
    fun `no requests when the customizer forbids the file`() = timeoutRunBlocking {
      val serverSession = fakeLspIntegration.unstartedServerSession()
      val virtualFile = codeInsightFixture.addFileToProject("disabled.txt", "fun foo() {}").virtualFile

      val documentSymbolRequested = serverSession.expectRequest(serverSession.DOCUMENT_SYMBOL) { emptyList() }

      openFile(serverSession, virtualFile)
      codeInsightFixture.doHighlighting()
      delay(500)

      assertFalse(documentSymbolRequested.isCompleted, "documentSymbol must not be requested for a forbidden file")
      assertTrue(gutterTooltips().isEmpty())
      // Releases the never-matched expectation, so the test scope can finish.
      documentSymbolRequested.cancel()
    }

    @Test
    fun `no implementation requests in a file that the go to implementation customizer declines`() = timeoutRunBlocking {
      val serverSession = fakeLspIntegration.unstartedServerSession()
      val virtualFile = codeInsightFixture.addFileToProject("noImplementations1.txt", "interface I { fun m() }").virtualFile
      val fileUri by lazy { serverSession.fileUri(virtualFile) }

      serverSession.expectRequest(serverSession.DOCUMENT_SYMBOL, { it.textDocument.uri == fileUri }) {
        val member = methodSymbol("m", selectionRange = range(0, 18, 0, 19))
        listOf(Either.forRight(classSymbol("I", SymbolKind.Interface, range(0, 10, 0, 11), member)))
      }
      serverSession.expectRequest(serverSession.PREPARE_TYPE_HIERARCHY, { it.position == Position(0, 10) }) {
        listOf(typeHierarchyItem("I", fileUri, range(0, 10, 0, 11)))
      }
      serverSession.expectRequest(serverSession.TYPE_HIERARCHY_SUBTYPES) {
        listOf(typeHierarchyItem("Impl", fileUri, range(0, 14, 0, 15)))
      }
      val implementationRequested = serverSession.expectRequest(serverSession.IMPLEMENTATION) {
        Either.forLeft(listOf(Location(fileUri, range(0, 0, 0, 1))))
      }

      openFile(serverSession, virtualFile)
      waitUntilAssertSucceeds(message = "The marker of the interface is not shown") {
        codeInsightFixture.doHighlighting()
        assertEquals(listOf("Has implementations"), gutterTooltips())
      }

      assertFalse(implementationRequested.isCompleted, "The member must not be queried in a declined file")
      // Releases the never-matched expectation, so the test scope can finish.
      implementationRequested.cancel()
    }

    @Test
    fun `no type hierarchy requests in a file that the type hierarchy customizer declines`() = timeoutRunBlocking {
      val serverSession = fakeLspIntegration.unstartedServerSession()
      val virtualFile = codeInsightFixture.addFileToProject("noTypeHierarchy1.txt", "interface I { fun m() }").virtualFile
      val fileUri by lazy { serverSession.fileUri(virtualFile) }

      serverSession.expectRequest(serverSession.DOCUMENT_SYMBOL, { it.textDocument.uri == fileUri }) {
        val member = methodSymbol("m", selectionRange = range(0, 18, 0, 19))
        listOf(Either.forRight(classSymbol("I", SymbolKind.Interface, range(0, 10, 0, 11), member)))
      }
      serverSession.expectRequest(serverSession.IMPLEMENTATION, { it.position == Position(0, 18) }) {
        Either.forLeft(listOf(Location(fileUri, range(0, 0, 0, 1))))
      }
      val prepareRequested = serverSession.expectRequest(serverSession.PREPARE_TYPE_HIERARCHY) {
        listOf(typeHierarchyItem("I", fileUri, range(0, 10, 0, 11)))
      }

      openFile(serverSession, virtualFile)
      waitUntilAssertSucceeds(message = "The marker of the member is not shown") {
        codeInsightFixture.doHighlighting()
        assertEquals(listOf("Has implementations"), gutterTooltips())
      }

      assertFalse(prepareRequested.isCompleted, "The interface must not be queried in a declined file")
      // Releases the never-matched expectation, so the test scope can finish.
      prepareRequested.cancel()
    }

    @Test
    fun `symbol count over the cap suppresses per-symbol requests`() = timeoutRunBlocking {
      val serverSession = fakeLspIntegration.unstartedServerSession()
      val virtualFile = codeInsightFixture.addFileToProject("markers4.txt", "x".repeat(250)).virtualFile
      val fileUri by lazy { serverSession.fileUri(virtualFile) }

      serverSession.expectRequest(serverSession.DOCUMENT_SYMBOL, { it.textDocument.uri == fileUri }) {
        val members = (2..202).map { i -> methodSymbol("m$i", selectionRange = range(0, i, 0, i + 1)) }
        listOf(Either.forRight(classSymbol("I", SymbolKind.Interface, range(0, 0, 0, 1), *members.toTypedArray())))
      }
      val prepareRequested = serverSession.expectRequest(serverSession.PREPARE_TYPE_HIERARCHY) { emptyList() }
      val implementationRequested = serverSession.expectRequest(serverSession.IMPLEMENTATION) { Either.forLeft(emptyList()) }

      openFile(serverSession, virtualFile)
      codeInsightFixture.doHighlighting()
      delay(500)

      assertFalse(prepareRequested.isCompleted, "No per-symbol request expected over the symbol cap")
      assertFalse(implementationRequested.isCompleted, "No per-symbol request expected over the symbol cap")
      assertTrue(gutterTooltips().isEmpty())
      // Releases the never-matched expectations, so the test scope can finish.
      prepareRequested.cancel()
      implementationRequested.cancel()
    }

    @Test
    fun `typing cancels the in-flight batch and a new pull follows`() = timeoutRunBlocking {
      val serverSession = fakeLspIntegration.unstartedServerSession()
      val virtualFile = codeInsightFixture.addFileToProject("markers5.txt", "interface I { fun m() }").virtualFile
      val fileUri by lazy { serverSession.fileUri(virtualFile) }

      serverSession.expectRequest(serverSession.DOCUMENT_SYMBOL, { it.textDocument.uri == fileUri }) {
        val member = methodSymbol("m", selectionRange = range(0, 18, 0, 19))
        listOf(Either.forRight(classSymbol("I", SymbolKind.Interface, range(0, 10, 0, 11), member)))
      }
      serverSession.expectRequest(serverSession.PREPARE_TYPE_HIERARCHY, { it.position == Position(0, 10) }) {
        listOf(typeHierarchyItem("I", fileUri, range(0, 10, 0, 11)))
      }
      serverSession.expectRequest(serverSession.TYPE_HIERARCHY_SUBTYPES) { emptyList() }
      val pendingImplementation = UnansweredRequest()
      val implementationRequested = serverSession.expectRequest(serverSession.IMPLEMENTATION) { pendingImplementation.hold() }

      openFile(serverSession, virtualFile)
      codeInsightFixture.doHighlighting()
      implementationRequested.await()

      // The second pull round for the edited document.
      serverSession.expectRequest(serverSession.DOCUMENT_SYMBOL, { it.textDocument.uri == fileUri }) {
        val member = methodSymbol("m", selectionRange = range(0, 18, 0, 19))
        listOf(Either.forRight(classSymbol("I", SymbolKind.Interface, range(0, 10, 0, 11), member)))
      }
      serverSession.expectRequest(serverSession.PREPARE_TYPE_HIERARCHY, { it.position == Position(0, 10) }) {
        listOf(typeHierarchyItem("I", fileUri, range(0, 10, 0, 11)))
      }
      serverSession.expectRequest(serverSession.TYPE_HIERARCHY_SUBTYPES) { emptyList() }
      serverSession.expectRequest(serverSession.IMPLEMENTATION, { it.position == Position(0, 18) }) {
        Either.forLeft(listOf(Location(fileUri, range(0, 0, 0, 1))))
      }

      writeCommandAction(project, "typing") {
        codeInsightFixture.editor.document.insertString(codeInsightFixture.editor.document.textLength, " ")
      }

      waitUntilAssertSucceeds(message = "The in-flight request is not cancelled") {
        codeInsightFixture.doHighlighting()
        assertTrue(pendingImplementation.isCancelled, "The client must cancel the stale in-flight request")
      }
      waitUntilAssertSucceeds(message = "The gutter marker is not shown after the second pull") {
        codeInsightFixture.doHighlighting()
        assertEquals(listOf("Has implementations"), gutterTooltips())
      }
      serverSession.awaitExpected()
    }

    @Test
    fun `gutter click re-requests the targets and navigates`() = timeoutRunBlocking {
      val serverSession = fakeLspIntegration.unstartedServerSession()
      val virtualFile = codeInsightFixture.addFileToProject("markers6.txt", "interface I { fun m() }").virtualFile
      val fileUri by lazy { serverSession.fileUri(virtualFile) }

      serverSession.expectRequest(serverSession.DOCUMENT_SYMBOL, { it.textDocument.uri == fileUri }) {
        val member = methodSymbol("m", selectionRange = range(0, 18, 0, 19))
        listOf(Either.forRight(classSymbol("I", SymbolKind.Interface, range(0, 10, 0, 11), member)))
      }
      serverSession.expectRequest(serverSession.PREPARE_TYPE_HIERARCHY, { it.position == Position(0, 10) }) {
        listOf(typeHierarchyItem("I", fileUri, range(0, 10, 0, 11)))
      }
      serverSession.expectRequest(serverSession.TYPE_HIERARCHY_SUBTYPES) { emptyList() }
      serverSession.expectRequest(serverSession.IMPLEMENTATION, { it.position == Position(0, 18) }) {
        Either.forLeft(listOf(Location(fileUri, range(0, 3, 0, 4))))
      }

      openFile(serverSession, virtualFile)
      waitUntilAssertSucceeds(message = "The gutter marker is not shown") {
        codeInsightFixture.doHighlighting()
        assertEquals(1, gutterTooltips().size)
      }

      // The click handler re-requests the targets for freshness.
      serverSession.expectRequest(serverSession.IMPLEMENTATION, { it.position == Position(0, 18) }) {
        Either.forLeft(listOf(Location(fileUri, range(0, 3, 0, 4))))
      }

      val renderer = codeInsightFixture.findAllGutters().single() as LineMarkerGutterIconRenderer<*>
      val (handler, anchor) = readAction {
        val info = renderer.lineMarkerInfo
        @Suppress("UNCHECKED_CAST")
        (info.navigationHandler as GutterIconNavigationHandler<PsiElement>) to info.element
      }
      handler.navigate(null, anchor)

      waitUntilAssertSucceeds(message = "The editor caret did not move to the target") {
        val editor = FileEditorManager.getInstance(project).selectedTextEditor
        assertEquals(Position(0, 3), editor?.caretModel?.logicalPosition?.let { Position(it.line, it.column) })
      }
      serverSession.awaitExpected()
    }
  }

  @Nested
  inner class LibraryTargets {
    private val fakeLspIntegration by projectFixture.fakeLspIntegrationFixture(
      lspCustomization = InheritanceMarkersTestCustomization(),
      configureServerCapabilities = {
        documentSymbolProvider = Either.forLeft(true)
        implementationProvider = Either.forLeft(true)
        typeHierarchyProvider = Either.forLeft(true)
        workspace = WorkspaceServerCapabilities().apply {
          textDocumentContent = TextDocumentContentRegistrationOptions(listOf("jrt"))
        }
      },
    )

    @Test
    fun `gutter click opens a library target with the text from the server`() = timeoutRunBlocking {
      val serverSession = fakeLspIntegration.unstartedServerSession()
      val virtualFile = codeInsightFixture.addFileToProject("markers7.txt", "interface I { fun m() }").virtualFile
      val fileUri by lazy { serverSession.fileUri(virtualFile) }
      val targetUri = "jrt://jdk/java.base/com/foo/Impl.class"
      val target = Location(targetUri, range(1, 2, 1, 3))

      serverSession.expectRequest(serverSession.DOCUMENT_SYMBOL, { it.textDocument.uri == fileUri }) {
        val member = methodSymbol("m", selectionRange = range(0, 18, 0, 19))
        listOf(Either.forRight(classSymbol("I", SymbolKind.Interface, range(0, 10, 0, 11), member)))
      }
      serverSession.expectRequest(serverSession.PREPARE_TYPE_HIERARCHY, { it.position == Position(0, 10) }) {
        listOf(typeHierarchyItem("I", fileUri, range(0, 10, 0, 11)))
      }
      serverSession.expectRequest(serverSession.TYPE_HIERARCHY_SUBTYPES) { emptyList() }
      serverSession.expectRequest(serverSession.IMPLEMENTATION, { it.position == Position(0, 18) }) {
        Either.forLeft(listOf(target))
      }

      openFile(serverSession, virtualFile)
      waitUntilAssertSucceeds(message = "The gutter marker is not shown") {
        codeInsightFixture.doHighlighting()
        assertEquals(1, gutterTooltips().size)
      }

      serverSession.expectRequest(serverSession.IMPLEMENTATION, { it.position == Position(0, 18) }) {
        Either.forLeft(listOf(target))
      }
      serverSession.expectRequest(serverSession.TEXT_DOCUMENT_CONTENT, { it.uri == targetUri }) {
        TextDocumentContentResult("class Impl {\n  m() {}\n}")
      }
      // the editor of the library target pulls its own markers
      serverSession.expectRequest(serverSession.DOCUMENT_SYMBOL, { it.textDocument.uri == targetUri }) { emptyList() }

      val renderer = codeInsightFixture.findAllGutters().single() as LineMarkerGutterIconRenderer<*>
      val (handler, anchor) = readAction {
        val info = renderer.lineMarkerInfo
        @Suppress("UNCHECKED_CAST")
        (info.navigationHandler as GutterIconNavigationHandler<PsiElement>) to info.element
      }
      handler.navigate(null, anchor)

      waitUntilAssertSucceeds(message = "The editor did not open the library target at the caret position") {
        val editor = FileEditorManager.getInstance(project).selectedTextEditor
        assertEquals("Impl.class", editor?.virtualFile?.name)
        assertEquals(Position(1, 2), editor?.caretModel?.logicalPosition?.let { Position(it.line, it.column) })
      }
      serverSession.awaitExpected()
    }

    @Test
    fun `gutter popup shows library targets with the text from the server`() = timeoutRunBlocking {
      val serverSession = fakeLspIntegration.unstartedServerSession()
      val virtualFile = codeInsightFixture.addFileToProject("markers8.txt", "interface I { fun m() }").virtualFile
      val fileUri by lazy { serverSession.fileUri(virtualFile) }
      val targetUri1 = "jrt://jdk/java.base/com/foo/Impl1.class"
      val targetUri2 = "jrt://jdk/java.base/com/foo/Impl2.class"
      val targets = listOf(Location(targetUri1, range(1, 2, 1, 3)), Location(targetUri2, range(0, 6, 0, 11)))

      serverSession.expectRequest(serverSession.DOCUMENT_SYMBOL, { it.textDocument.uri == fileUri }) {
        val member = methodSymbol("m", selectionRange = range(0, 18, 0, 19))
        listOf(Either.forRight(classSymbol("I", SymbolKind.Interface, range(0, 10, 0, 11), member)))
      }
      serverSession.expectRequest(serverSession.PREPARE_TYPE_HIERARCHY, { it.position == Position(0, 10) }) {
        listOf(typeHierarchyItem("I", fileUri, range(0, 10, 0, 11)))
      }
      serverSession.expectRequest(serverSession.TYPE_HIERARCHY_SUBTYPES) { emptyList() }
      serverSession.expectRequest(serverSession.IMPLEMENTATION, { it.position == Position(0, 18) }) {
        Either.forLeft(targets)
      }

      openFile(serverSession, virtualFile)
      waitUntilAssertSucceeds(message = "The gutter marker is not shown") {
        codeInsightFixture.doHighlighting()
        assertEquals(1, gutterTooltips().size)
      }

      serverSession.expectRequest(serverSession.IMPLEMENTATION, { it.position == Position(0, 18) }) {
        Either.forLeft(targets)
      }
      serverSession.expectRequest(serverSession.TEXT_DOCUMENT_CONTENT, { it.uri == targetUri1 }) {
        TextDocumentContentResult("class Impl1 {\n  m() {}\n}")
      }
      serverSession.expectRequest(serverSession.TEXT_DOCUMENT_CONTENT, { it.uri == targetUri2 }) {
        TextDocumentContentResult("class Impl2 {}")
      }

      val rows = CompletableDeferred<List<String>>()
      UiInterceptors.register(object : UiInterceptors.UiInterceptor<JBPopup>(JBPopup::class.java) {
        override fun doIntercept(component: JBPopup) {
          @Suppress("UNCHECKED_CAST")
          val list = UIUtil.findComponentOfType(component.content, JList::class.java) as JList<Any>
          rows.complete((0 until list.model.size).map { index ->
            val cell = list.cellRenderer.getListCellRendererComponent(list, list.model.getElementAt(index), index, false, false)
            (cell as SimpleColoredComponent).getCharSequence(false).toString()
          })
          Disposer.dispose(component)
        }
      })
      try {
        val renderer = codeInsightFixture.findAllGutters().single() as LineMarkerGutterIconRenderer<*>
        val (handler, anchor) = readAction {
          val info = renderer.lineMarkerInfo
          @Suppress("UNCHECKED_CAST")
          (info.navigationHandler as GutterIconNavigationHandler<PsiElement>) to info.element
        }
        handler.navigate(null, anchor)

        assertEquals(listOf("m() {} Impl1.class:2", "class Impl2 {} Impl2.class:1"), rows.await())
      }
      finally {
        UiInterceptors.clear()
      }
      serverSession.awaitExpected()
    }
  }

  @Nested
  inner class DynamicRegistration {
    private val fakeLspIntegration by projectFixture.fakeLspIntegrationFixture(
      lspCustomization = InheritanceMarkersTestCustomization(),
    )

    private val documentSymbolRegistration =
      Registration("document-symbol", "textDocument/documentSymbol", DocumentSymbolRegistrationOptions())
    private val typeHierarchyRegistration =
      Registration("type-hierarchy", "textDocument/prepareTypeHierarchy", TypeHierarchyRegistrationOptions())
    private val implementationRegistration =
      Registration("implementation", "textDocument/implementation", ImplementationRegistrationOptions())

    @Test
    fun `implementation registration adds the member marker`() = timeoutRunBlocking {
      val virtualFile = configureFile("dynamic1.txt", "interface I { fun m() }")
      val serverSession = fakeLspIntegration.serverSession(virtualFile)
      val fileUri = serverSession.fileUri(virtualFile)

      serverSession.expectInterfaceSymbols(fileUri)
      serverSession.expectInterfaceSubtypes(fileUri)
      serverSession.register(documentSymbolRegistration, typeHierarchyRegistration)
      waitUntilAssertSucceeds(message = "The marker of the interface is not shown") {
        codeInsightFixture.doHighlighting()
        assertEquals(listOf("Has implementations"), gutterTooltips())
      }
      serverSession.awaitExpected()

      // The cached markers are for the current document. Only the registration can make the IDE pull again.
      serverSession.expectInterfaceSymbols(fileUri)
      serverSession.expectInterfaceSubtypes(fileUri)
      serverSession.expectMemberImplementations(fileUri)
      serverSession.register(implementationRegistration)
      waitUntilAssertSucceeds(message = "The marker of the member is not shown after the registration") {
        codeInsightFixture.doHighlighting()
        assertEquals(listOf("Has implementations", "Has implementations"), gutterTooltips())
      }
      serverSession.awaitExpected()
    }

    @Test
    fun `type hierarchy registration adds the interface marker`() = timeoutRunBlocking {
      val virtualFile = configureFile("dynamic2.txt", "interface I { fun m() }")
      val serverSession = fakeLspIntegration.serverSession(virtualFile)
      val fileUri = serverSession.fileUri(virtualFile)

      serverSession.expectInterfaceSymbols(fileUri)
      serverSession.expectMemberImplementations(fileUri)
      serverSession.register(documentSymbolRegistration, implementationRegistration)
      waitUntilAssertSucceeds(message = "The marker of the member is not shown") {
        codeInsightFixture.doHighlighting()
        assertEquals(listOf("Has implementations"), gutterTooltips())
      }
      serverSession.awaitExpected()

      // The cached markers are for the current document. Only the registration can make the IDE pull again.
      serverSession.expectInterfaceSymbols(fileUri)
      serverSession.expectMemberImplementations(fileUri)
      serverSession.expectInterfaceSubtypes(fileUri)
      serverSession.register(typeHierarchyRegistration)
      waitUntilAssertSucceeds(message = "The marker of the interface is not shown after the registration") {
        codeInsightFixture.doHighlighting()
        assertEquals(listOf("Has implementations", "Has implementations"), gutterTooltips())
      }
      serverSession.awaitExpected()
    }

    @Test
    fun `document symbol registration restarts the daemon for the file`() = timeoutRunBlocking {
      val virtualFile = configureFile("dynamic3.txt", "interface I { fun m() }")
      val serverSession = fakeLspIntegration.serverSession(virtualFile)
      val fileUri = serverSession.fileUri(virtualFile)

      // Without documentSymbol, the IDE pulls no markers, so the cache keeps no markers for the file.
      serverSession.register(typeHierarchyRegistration, implementationRegistration)
      waitUntilAssertSucceeds(message = "The highlighting does not complete") {
        codeInsightFixture.doHighlighting()
        assertTrue(isHighlightingCompleted(virtualFile))
      }
      assertTrue(gutterTooltips().isEmpty(), "No gutter markers expected without documentSymbol")

      // The test framework runs the daemon only on doHighlighting(). So only the registration can make the file dirty.
      serverSession.expectInterfaceSymbols(fileUri)
      serverSession.expectInterfaceSubtypes(fileUri)
      serverSession.expectMemberImplementations(fileUri)
      serverSession.register(documentSymbolRegistration)
      waitUntilAssertSucceeds(message = "The registration does not restart the daemon for the file") {
        assertFalse(isHighlightingCompleted(virtualFile))
      }
      waitUntilAssertSucceeds(message = "The markers are not shown after the registration") {
        codeInsightFixture.doHighlighting()
        assertEquals(listOf("Has implementations", "Has implementations"), gutterTooltips())
      }
      serverSession.awaitExpected()
    }

    private suspend fun isHighlightingCompleted(virtualFile: VirtualFile): Boolean = withContext(Dispatchers.EDT) {
      val fileEditor = FileEditorManager.getInstance(project).getSelectedEditor(virtualFile) ?: return@withContext false
      DaemonCodeAnalyzerEx.isHighlightingCompleted(fileEditor, project)
    }

    private suspend fun FakeLspServerSession.register(vararg registrations: Registration) {
      sendRequest(REGISTER_CAPABILITY) { RegistrationParams(registrations.toList()) }
    }

    private fun FakeLspServerSession.expectInterfaceSymbols(fileUri: String) {
      expectRequest(DOCUMENT_SYMBOL, { it.textDocument.uri == fileUri }) {
        val member = methodSymbol("m", selectionRange = range(0, 18, 0, 19))
        listOf(Either.forRight(classSymbol("I", SymbolKind.Interface, range(0, 10, 0, 11), member)))
      }
    }

    private fun FakeLspServerSession.expectInterfaceSubtypes(fileUri: String) {
      expectRequest(PREPARE_TYPE_HIERARCHY, { it.position == Position(0, 10) }) {
        listOf(typeHierarchyItem("I", fileUri, range(0, 10, 0, 11)))
      }
      expectRequest(TYPE_HIERARCHY_SUBTYPES) {
        listOf(typeHierarchyItem("Impl", fileUri, range(0, 14, 0, 15)))
      }
    }

    private fun FakeLspServerSession.expectMemberImplementations(fileUri: String) {
      expectRequest(IMPLEMENTATION, { it.position == Position(0, 18) }) {
        Either.forLeft(listOf(Location(fileUri, range(0, 0, 0, 1))))
      }
    }
  }

  private fun methodSymbol(name: String, selectionRange: Range): DocumentSymbol =
    DocumentSymbol(name, SymbolKind.Method, selectionRange, selectionRange)

  private fun classSymbol(name: String, kind: SymbolKind, selectionRange: Range, vararg members: DocumentSymbol): DocumentSymbol =
    DocumentSymbol(name, kind, selectionRange, selectionRange).apply {
      children = members.toMutableList()
    }

  private fun typeHierarchyItem(name: String, uri: String, itemRange: Range): TypeHierarchyItem =
    TypeHierarchyItem(name, SymbolKind.Interface, uri, itemRange, itemRange)

  private fun range(startLine: Int, startChar: Int, endLine: Int, endChar: Int): Range =
    Range(Position(startLine, startChar), Position(endLine, endChar))
}

private class InheritanceMarkersTestCustomization : LspCustomization() {
  // Keeps the breadcrumbs and structure view features off.
  // Their documentSymbol requests would consume the expectations that the marker pulls need.
  override val documentSymbolCustomizer: LspDocumentSymbolCustomizer = LspDocumentSymbolDisabled

  override val inheritanceMarkersCustomizer: LspInheritanceMarkersCustomizer = object : LspInheritanceMarkersSupport() {
    override fun shouldAskServerForMarkers(file: VirtualFile): Boolean = !file.name.startsWith("disabled")
  }

  override val goToImplementationCustomizer: LspGoToImplementationCustomizer = object : LspGoToImplementationSupport() {
    override fun shouldAskServerForImplementations(file: VirtualFile): Boolean = !file.name.startsWith("noImplementations")
  }

  override val typeHierarchyCustomizer: LspTypeHierarchyCustomizer = object : LspTypeHierarchySupport() {
    override fun shouldAskServerForTypeHierarchy(file: VirtualFile): Boolean = !file.name.startsWith("noTypeHierarchy")
  }
}
