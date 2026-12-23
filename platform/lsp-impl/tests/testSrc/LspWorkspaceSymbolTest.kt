// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.lsp

import com.intellij.ide.projectView.PresentationData
import com.intellij.ide.util.gotoByName.ChooseByNamePopup
import com.intellij.ide.util.gotoByName.GotoClassModel2
import com.intellij.ide.util.gotoByName.GotoSymbolModel2
import com.intellij.navigation.ChooseByNameContributor
import com.intellij.navigation.ChooseByNameContributorEx
import com.intellij.navigation.GotoClassContributor
import com.intellij.navigation.ItemPresentation
import com.intellij.navigation.NavigationItem
import com.intellij.openapi.application.EDT
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.lsp.common.FakeLspServerSession
import com.intellij.platform.lsp.common.UnansweredRequest
import com.intellij.platform.lsp.common.fakeLspIntegrationFixture
import com.intellij.platform.lsp.impl.features.workspaceSymbol.LspWorkspaceSymbolContributor
import com.intellij.platform.lsp.testFramework.awaitFileOpenedByLspServer
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightFixture
import com.intellij.psi.PsiElement
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.testFramework.awaitPendingNavigationAndEditorOpen
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.common.waitUntilAssertSucceeds
import com.intellij.testFramework.junit5.RegistryKey
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.util.Processor
import com.intellij.util.indexing.FindSymbolParameters
import com.intellij.util.indexing.IdFilter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.eclipse.lsp4j.ConfigurationItem
import org.eclipse.lsp4j.ConfigurationParams
import org.eclipse.lsp4j.Location
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.ProgressParams
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.Registration
import org.eclipse.lsp4j.RegistrationParams
import org.eclipse.lsp4j.SymbolInformation
import org.eclipse.lsp4j.SymbolKind
import org.eclipse.lsp4j.WorkspaceSymbol
import org.eclipse.lsp4j.WorkspaceSymbolLocation
import org.eclipse.lsp4j.WorkspaceSymbolOptions
import org.eclipse.lsp4j.WorkspaceSymbolRegistrationOptions
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException
import org.eclipse.lsp4j.jsonrpc.messages.Either
import org.eclipse.lsp4j.jsonrpc.messages.ResponseError
import org.eclipse.lsp4j.jsonrpc.messages.ResponseErrorCode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertNotNull

@TestApplication
internal class LspWorkspaceSymbolTest {
  companion object {
    private val tempDirFixture = tempPathFixture()
    private val projectFixture = projectFixture(tempDirFixture, openAfterCreation = true)
    private val project by projectFixture

    @Suppress("unused")
    private val moduleFixture = projectFixture.moduleFixture(tempDirFixture, addPathToSourceRoot = true)
  }

  private val codeInsightFixture by codeInsightFixture(projectFixture, tempDirFixture)

  /**
   * Each nested class declares its own fixture.
   * Only [StaticResolveProvider] starts a server that has the static resolve provider.
   */
  private fun workspaceSymbolIntegrationFixture(supportsResolve: Boolean = false) =
    projectFixture.fakeLspIntegrationFixture(
      configureServerCapabilities = {
        workspaceSymbolProvider = if (supportsResolve) Either.forRight(WorkspaceSymbolOptions(true)) else Either.forLeft(true)
      },
    )

  private fun expectResolveRequest(serverSession: FakeLspServerSession, targetFile: VirtualFile) {
    val targetUri = serverSession.fileUri(targetFile)
    serverSession.expectRequest(serverSession.WORKSPACE_SYMBOL_RESOLVE,
                                { it.name == "LazySymbol" && it.location.right?.uri == targetUri }) {
      it.apply { location = Either.forLeft(Location(targetUri, Range(Position(1, 2), Position(1, 6)))) }
    }
  }

  /** The server returns a symbol that has a URI and no range. The test navigates to the symbol from the Go to Symbol popup. */
  private suspend fun navigateToSymbolWithoutRange(serverSession: FakeLspServerSession, targetFile: VirtualFile) {
    expectSymbolWithoutRange(serverSession, targetFile)
    navigateFromGotoSymbolPopup("LazySymbol")
  }

  private fun expectSymbolWithoutRange(serverSession: FakeLspServerSession, targetFile: VirtualFile) {
    val targetUri = serverSession.fileUri(targetFile)
    serverSession.expectRequest(serverSession.WORKSPACE_SYMBOL, { it.query == "LazySymbol" }) {
      Either.forRight(listOf(
        WorkspaceSymbol().apply {
          name = "LazySymbol"
          kind = SymbolKind.Function
          location = Either.forRight(WorkspaceSymbolLocation(targetUri))
        }
      ))
    }
  }

  private suspend fun navigateFromGotoSymbolPopup(query: String) {
    val navigationItem = findInGotoSymbolPopup(query)
    withContext(Dispatchers.EDT) {
      navigationItem.navigate(true)
    }
  }

  private suspend fun findInGotoSymbolPopup(query: String): NavigationItem {
    val model = GotoSymbolModel2(project, codeInsightFixture.testRootDisposable)
    val popup = withContext(Dispatchers.EDT) {
      ChooseByNamePopup.createPopup(project, model, null as PsiElement?, "")
    }

    try {
      return withContext(Dispatchers.EDT) {
        popup.calcPopupElements(query, false).single() as NavigationItem
      }
    }
    finally {
      withContext(Dispatchers.EDT) {
        popup.close(false)
      }
    }
  }

  private suspend fun checkNavigation(targetFile: VirtualFile, offset: Int) {
    waitUntilAssertSucceeds(message = "The navigation should open the file of the symbol") {
      withContext(Dispatchers.EDT) {
        val editor = FileEditorManager.getInstance(project).selectedTextEditor
        assertEquals(targetFile.url, editor?.virtualFile?.url)
        assertEquals(offset, editor?.caretModel?.offset)
      }
    }
  }

  @Nested
  inner class GotoSymbol {
    private val fakeLspIntegration by workspaceSymbolIntegrationFixture()

    @Test
    fun `Go to Symbol finds copied method references`() = checkCopiedMethodReferences()

    @Test
    @RegistryKey(key = "search.everywhere.streamed.contributors", value = "false")
    fun `Go to Symbol finds copied method references without streaming`() = checkCopiedMethodReferences()

    private fun checkCopiedMethodReferences() = timeoutRunBlocking {
      val virtualFile = codeInsightFixture.configureByText("copied_reference_trigger.txt", "").virtualFile
      val targetFile = codeInsightFixture.addFileToProject("copied_reference_target.txt", "method\n").virtualFile
      val serverSession = fakeLspIntegration.serverSession(virtualFile)
      val fileUri = serverSession.fileUri(targetFile)

      for ((query, symbolName) in listOf(
        "demo.A.B#work" to "demo.A.B.work",
        "demo.KA.KB#kwork" to "demo.KA.KB.kwork",
        "demo.A.B#work(int)" to "demo.A.B.work",
        "B#work" to "demo.A.B.work",
        "demo.A.B.work" to "demo.A.B.work",
        "demo.KA.KB.kwork" to "demo.KA.KB.kwork",
      )) {
        serverSession.expectRequest(serverSession.WORKSPACE_SYMBOL, { it.query == query }) { params ->
          val symbol = WorkspaceSymbol().apply {
            name = symbolName
            kind = SymbolKind.Method
            location = Either.forLeft(Location(fileUri, Range(Position(0, 0), Position(0, 6))))
          }
          val token = checkNotNull(params.partialResultToken)
          serverSession.sendNotification(serverSession.PROGRESS) {
            ProgressParams(token, Either.forRight(listOf(symbol)))
          }
          Either.forRight(emptyList())
        }

        val results = calcGotoSymbolElements(query)

        assertEquals(listOf(symbolName), results.map { (it as NavigationItem).name }, query)
        serverSession.awaitExpected()
        withContext(Dispatchers.EDT) {
          (results.single() as NavigationItem).navigate(true)
        }
        project.awaitPendingNavigationAndEditorOpen()
        checkNavigation(targetFile, 0)
      }
    }

    /**
     * `LspGoToSymbolContributor` gives `#` to every Go to Symbol model, of any project, so the separator must not cost a
     * contributor of another language its own `#`: a name can have one, e.g. a Kotlin name in backticks or a temp table
     * of SQL Server. The qualified form that the separator is for must work for such a contributor too.
     */
    @Test
    fun `the hash separator keeps the symbols of another contributor`() = timeoutRunBlocking {
      val contributor = HashNameSymbolContributor(mapOf("read#Value" to "pkg.Box.read#Value", "work" to "pkg.Box.work"))
      ChooseByNameContributor.SYMBOL_EP_NAME.point.registerExtension(contributor, codeInsightFixture.testRootDisposable)

      val separators = GotoSymbolModel2(project, codeInsightFixture.testRootDisposable).separators.toList()
      assertTrue("#" in separators, "Go to Symbol must read `#` as a separator, got ${'$'}separators")

      assertEquals(listOf("read#Value"), calcGotoSymbolElements("read#Value").map { (it as NavigationItem).name })
      assertEquals(listOf("work"), calcGotoSymbolElements("Box#work").map { (it as NavigationItem).name })
      assertEquals(listOf("work"), calcGotoSymbolElements("pkg.Box#work").map { (it as NavigationItem).name })
    }

    @Test
    fun `LSP server returns SymbolInformation`() = timeoutRunBlocking {
      val virtualFile = codeInsightFixture.configureByText("test.txt", "").virtualFile
      val serverSession = fakeLspIntegration.serverSession(virtualFile)
      val fileUri = serverSession.fileUri(virtualFile)

      serverSession.expectRequest(serverSession.WORKSPACE_SYMBOL, { it.query == "MyClass" }) {
        Either.forLeft(listOf(
          SymbolInformation().apply {
            name = "MyClass"
            kind = SymbolKind.Class
            location = Location(fileUri, Range(Position(0, 0), Position(0, 7)))
          }
        ))
      }

      val model = GotoSymbolModel2(project, codeInsightFixture.testRootDisposable)
      val popup = withContext(Dispatchers.EDT) {
        ChooseByNamePopup.createPopup(project, model, null as PsiElement?, "")
      }

      try {
        val results = withContext(Dispatchers.EDT) {
          popup.calcPopupElements("MyClass", false)
        }

        serverSession.awaitExpected()
        assertEquals(1, results.size)

        val navigationItem = results[0] as NavigationItem
        assertEquals("MyClass", navigationItem.name)

        val presentation = navigationItem.presentation
        assertNotNull(presentation)
        assertEquals("MyClass", presentation.presentableText)
        assertEquals("test.txt", presentation.locationString)
      }
      finally {
        withContext(Dispatchers.EDT) {
          popup.close(false)
        }
      }
    }

    @Test
    fun `LSP server returns WorkspaceSymbol`() = timeoutRunBlocking {
      val virtualFile = codeInsightFixture.configureByText("workspace_symbol.txt", "").virtualFile
      val serverSession = fakeLspIntegration.serverSession(virtualFile)
      val fileUri = serverSession.fileUri(virtualFile)

      serverSession.expectRequest(serverSession.WORKSPACE_SYMBOL, { it.query == "MyFunction" }) {
        Either.forRight(listOf(
          WorkspaceSymbol().apply {
            name = "MyFunction"
            kind = SymbolKind.Function
            location = Either.forLeft(Location(fileUri, Range(Position(1, 0), Position(1, 10))))
          }
        ))
      }

      val model = GotoSymbolModel2(project, codeInsightFixture.testRootDisposable)
      val popup = withContext(Dispatchers.EDT) {
        ChooseByNamePopup.createPopup(project, model, null as PsiElement?, "")
      }

      try {
        val results = withContext(Dispatchers.EDT) {
          popup.calcPopupElements("MyFunction", false)
        }

        serverSession.awaitExpected()
        assertEquals(1, results.size)

        val navigationItem = results[0] as NavigationItem
        assertEquals("MyFunction", navigationItem.name)

        val presentation = navigationItem.presentation
        assertNotNull(presentation)
        assertEquals("MyFunction", presentation.presentableText)
        assertEquals("workspace_symbol.txt", presentation.locationString)
      }
      finally {
        withContext(Dispatchers.EDT) {
          popup.close(false)
        }
      }
    }

    @Test
    fun `LSP server returns multiple WorkspaceSymbol results`() = timeoutRunBlocking {
      val virtualFile = codeInsightFixture.configureByText("trigger.txt", "").virtualFile
      val file1 = codeInsightFixture.addFileToProject("request.txt", "").virtualFile
      val file2 = codeInsightFixture.addFileToProject("response.txt", "").virtualFile
      val file3 = codeInsightFixture.addFileToProject("error.txt", "").virtualFile
      val serverSession = fakeLspIntegration.serverSession(virtualFile)

      serverSession.expectRequest(serverSession.WORKSPACE_SYMBOL, { it.query == "Handler" }) {
        Either.forRight(listOf(
          WorkspaceSymbol().apply {
            name = "RequestHandler"
            kind = SymbolKind.Class
            location = Either.forLeft(
              Location(
                serverSession.fileUri(file1),
                Range(Position(0, 0), Position(0, 14))
              )
            )
          },
          WorkspaceSymbol().apply {
            name = "ResponseHandler"
            kind = SymbolKind.Class
            location = Either.forLeft(
              Location(
                serverSession.fileUri(file2),
                Range(Position(5, 0), Position(5, 15))
              )
            )
          },
          WorkspaceSymbol().apply {
            name = "ErrorHandler"
            kind = SymbolKind.Function
            location = Either.forLeft(
              Location(
                serverSession.fileUri(file3),
                Range(Position(10, 0), Position(10, 12))
              )
            )
          }
        ))
      }

      val model = GotoSymbolModel2(project, codeInsightFixture.testRootDisposable)
      val popup = withContext(Dispatchers.EDT) {
        ChooseByNamePopup.createPopup(project, model, null as PsiElement?, "")
      }

      try {
        val results = withContext(Dispatchers.EDT) {
          popup.calcPopupElements("Handler", false)
        }

        serverSession.awaitExpected()
        assertEquals(3, results.size)

        val sortedResults = results.sortedBy { (it as NavigationItem).name }

        val navigationItem1 = sortedResults[0] as NavigationItem
        assertEquals("ErrorHandler", navigationItem1.name)
        assertEquals("ErrorHandler", navigationItem1.presentation?.presentableText)
        assertEquals("error.txt", navigationItem1.presentation?.locationString)

        val navigationItem2 = sortedResults[1] as NavigationItem
        assertEquals("RequestHandler", navigationItem2.name)
        assertEquals("RequestHandler", navigationItem2.presentation?.presentableText)
        assertEquals("request.txt", navigationItem2.presentation?.locationString)

        val navigationItem3 = sortedResults[2] as NavigationItem
        assertEquals("ResponseHandler", navigationItem3.name)
        assertEquals("ResponseHandler", navigationItem3.presentation?.presentableText)
        assertEquals("response.txt", navigationItem3.presentation?.locationString)
      }
      finally {
        withContext(Dispatchers.EDT) {
          popup.close(false)
        }
      }
    }

    @Test
    fun `LSP server returns nothing`() = timeoutRunBlocking {
      val virtualFile = codeInsightFixture.configureByText("empty_result.txt", "").virtualFile
      val serverSession = fakeLspIntegration.serverSession(virtualFile)

      serverSession.expectRequest(serverSession.WORKSPACE_SYMBOL, { it.query == "NonExistent" }) {
        Either.forLeft(emptyList())
      }
      // With no results, the popup asks again with the lowercase query
      serverSession.expectRequest(serverSession.WORKSPACE_SYMBOL, { it.query == "nonexistent" }) {
        Either.forLeft(emptyList())
      }

      val model = GotoSymbolModel2(project, codeInsightFixture.testRootDisposable)
      val popup = withContext(Dispatchers.EDT) {
        ChooseByNamePopup.createPopup(project, model, null as PsiElement?, "")
      }

      try {
        val results = withContext(Dispatchers.EDT) {
          popup.calcPopupElements("NonExistent", false)
        }

        serverSession.awaitExpected()
        assertEquals(0, results.size)
      }
      finally {
        withContext(Dispatchers.EDT) {
          popup.close(false)
        }
      }
    }
  }

  @Nested
  inner class PartialResults {
    private val fakeLspIntegration by workspaceSymbolIntegrationFixture()

    @Test
    fun `partial result chunks become the symbols when the final response is empty`() = timeoutRunBlocking {
      val virtualFile = codeInsightFixture.configureByText("stream_trigger.txt", "").virtualFile
      val fileA = codeInsightFixture.addFileToProject("stream_a.txt", "").virtualFile
      val fileB = codeInsightFixture.addFileToProject("stream_b.txt", "").virtualFile
      val serverSession = fakeLspIntegration.serverSession(virtualFile)

      serverSession.expectRequest(serverSession.WORKSPACE_SYMBOL, { it.query == "Stream" }) { params ->
        val token = checkNotNull(params.partialResultToken) { "the client sent no partialResultToken" }
        // One chunk with the SymbolInformation[] payload and one with the WorkspaceSymbol[] payload: the spec allows both
        serverSession.sendNotification(serverSession.PROGRESS) {
          ProgressParams(token, Either.forRight(listOf(symbolInformation("StreamA", serverSession.fileUri(fileA)))))
        }
        serverSession.sendNotification(serverSession.PROGRESS) {
          ProgressParams(token, Either.forRight(listOf(uriOnlyWorkspaceSymbol("StreamB", serverSession.fileUri(fileB)))))
        }
        // A server that streams the results returns an empty final response
        Either.forLeft(emptyList())
      }

      val results = calcGotoSymbolElements("Stream")

      assertEquals(listOf("StreamA", "StreamB"), results.mapNotNull { (it as NavigationItem).name }.sorted())
      serverSession.awaitExpected()
    }

    @Test
    fun `a symbol in a chunk and in the final response becomes one item`() = timeoutRunBlocking {
      val virtualFile = codeInsightFixture.configureByText("dedup_trigger.txt", "").virtualFile
      val fileA = codeInsightFixture.addFileToProject("dedup_a.txt", "").virtualFile
      val fileB = codeInsightFixture.addFileToProject("dedup_b.txt", "").virtualFile
      val serverSession = fakeLspIntegration.serverSession(virtualFile)

      serverSession.expectRequest(serverSession.WORKSPACE_SYMBOL, { it.query == "Dedup" }) { params ->
        val token = checkNotNull(params.partialResultToken) { "the client sent no partialResultToken" }
        serverSession.sendNotification(serverSession.PROGRESS) {
          ProgressParams(token, Either.forRight(listOf(symbolInformation("DedupA", serverSession.fileUri(fileA)))))
        }
        // A misbehaving server repeats the streamed symbol in the final response
        Either.forLeft(listOf(symbolInformation("DedupA", serverSession.fileUri(fileA)),
                              symbolInformation("DedupB", serverSession.fileUri(fileB))))
      }

      val results = calcGotoSymbolElements("Dedup")

      assertEquals(listOf("DedupA", "DedupB"), results.mapNotNull { (it as NavigationItem).name }.sorted())
      serverSession.awaitExpected()
    }

    @Test
    fun `the symbols reach the processor in the chunk order before the final response`() = timeoutRunBlocking {
      val virtualFile = codeInsightFixture.configureByText("order_trigger.txt", "").virtualFile
      val fileA = codeInsightFixture.addFileToProject("order_a.txt", "").virtualFile
      val fileB = codeInsightFixture.addFileToProject("order_b.txt", "").virtualFile
      val fileC = codeInsightFixture.addFileToProject("order_c.txt", "").virtualFile
      val serverSession = fakeLspIntegration.serverSession(virtualFile)

      serverSession.expectRequest(serverSession.WORKSPACE_SYMBOL, { it.query == "Order" }) { params ->
        val token = checkNotNull(params.partialResultToken) { "the client sent no partialResultToken" }
        serverSession.sendNotification(serverSession.PROGRESS) {
          ProgressParams(token, Either.forRight(listOf(symbolInformation("Order1", serverSession.fileUri(fileA)))))
        }
        serverSession.sendNotification(serverSession.PROGRESS) {
          ProgressParams(token, Either.forRight(listOf(symbolInformation("Order2", serverSession.fileUri(fileB)))))
        }
        Either.forLeft(listOf(symbolInformation("Order1", serverSession.fileUri(fileA)),
                              symbolInformation("Order3", serverSession.fileUri(fileC))))
      }

      // The popup sorts its elements, so the feed order needs the contributor itself.
      // This calls the instance that the platform registered, the way the popup's model calls it.
      val contributor = ChooseByNameContributor.SYMBOL_EP_NAME.extensionList
        .filterIsInstance<LspWorkspaceSymbolContributor>().single()
      val feedOrder = mutableListOf<String?>()
      withContext(Dispatchers.Default) {
        contributor.processElementsWithName("Order", { item -> feedOrder.add(item.name); true },
                                            FindSymbolParameters.simple(project, false))
      }

      assertEquals(listOf("Order1", "Order2", "Order3"), feedOrder,
                   "The chunks feed in wire order, and the final response adds only the new symbol")
      serverSession.awaitExpected()
    }

    @Test
    fun `a server error keeps the symbols from the chunks that arrived`() = timeoutRunBlocking {
      val virtualFile = codeInsightFixture.configureByText("err_trigger.txt", "").virtualFile
      val fileA = codeInsightFixture.addFileToProject("err_a.txt", "").virtualFile
      val serverSession = fakeLspIntegration.serverSession(virtualFile)

      serverSession.expectRequest(serverSession.WORKSPACE_SYMBOL, { it.query == "Err" }) { params ->
        val token = checkNotNull(params.partialResultToken) { "the client sent no partialResultToken" }
        serverSession.sendNotification(serverSession.PROGRESS) {
          ProgressParams(token, Either.forRight(listOf(symbolInformation("ErrA", serverSession.fileUri(fileA)))))
        }
        throw ResponseErrorException(ResponseError(ResponseErrorCode.RequestFailed, "the test error", null))
      }

      val results = calcGotoSymbolElements("Err")

      assertEquals(listOf("ErrA"), results.map { (it as NavigationItem).name })
    }

    @Test
    fun `a second lookup with the same query replays the cache`() = timeoutRunBlocking {
      val virtualFile = codeInsightFixture.configureByText("cache_trigger.txt", "").virtualFile
      val fileA = codeInsightFixture.addFileToProject("cache_a.txt", "").virtualFile
      val serverSession = fakeLspIntegration.serverSession(virtualFile)

      serverSession.expectRequest(serverSession.WORKSPACE_SYMBOL, { it.query == "Cache" }) { params ->
        val token = checkNotNull(params.partialResultToken) { "the client sent no partialResultToken" }
        serverSession.sendNotification(serverSession.PROGRESS) {
          ProgressParams(token, Either.forRight(listOf(symbolInformation("CacheA", serverSession.fileUri(fileA)))))
        }
        Either.forLeft(emptyList())
      }

      val first = calcGotoSymbolElements("Cache")
      assertEquals(listOf("CacheA"), first.map { (it as NavigationItem).name })

      val second = calcGotoSymbolElements("Cache")
      assertEquals(listOf("CacheA"), second.map { (it as NavigationItem).name })

      // The fake server fails the test on a message that no expectation matches, so a second workspace/symbol
      // request would fail here. The answered marker proves the server handled everything sent before it.
      serverSession.sendRequest(serverSession.CONFIGURATION) { ConfigurationParams(listOf(ConfigurationItem())) }
      Unit
    }
  }

  private fun symbolInformation(name: String, fileUri: String): SymbolInformation = SymbolInformation().apply {
    this.name = name
    kind = SymbolKind.Class
    location = Location(fileUri, Range(Position(0, 0), Position(0, 1)))
  }

  /** The `WorkspaceSymbol` shape that only a `WorkspaceSymbol[]` chunk can carry: a location without a range. */
  private fun uriOnlyWorkspaceSymbol(name: String, fileUri: String): WorkspaceSymbol = WorkspaceSymbol().apply {
    this.name = name
    kind = SymbolKind.Class
    location = Either.forRight(WorkspaceSymbolLocation(fileUri))
  }

  private suspend fun calcGotoSymbolElements(pattern: String): List<Any> {
    val model = GotoSymbolModel2(project, codeInsightFixture.testRootDisposable)
    val popup = withContext(Dispatchers.EDT) {
      ChooseByNamePopup.createPopup(project, model, null as PsiElement?, "")
    }
    try {
      return withContext(Dispatchers.EDT) {
        popup.calcPopupElements(pattern, false)
      }
    }
    finally {
      withContext(Dispatchers.EDT) {
        popup.close(false)
      }
    }
  }

  @Nested
  inner class GotoClass {
    private val fakeLspIntegration by workspaceSymbolIntegrationFixture()

    @Test
    fun `Go to Class finds inner classes with a dollar separator`() = checkInnerClassQuery()

    @Test
    @RegistryKey(key = "search.everywhere.streamed.contributors", value = "false")
    fun `Go to Class finds inner classes with a dollar separator without streaming`() = checkInnerClassQuery()

    private fun checkInnerClassQuery() = timeoutRunBlocking {
      val virtualFile = codeInsightFixture.configureByText("inner_class.txt", "").virtualFile
      val serverSession = fakeLspIntegration.serverSession(virtualFile)
      val fileUri = serverSession.fileUri(virtualFile)
      val model = GotoClassModel2(project)
      val popup = withContext(Dispatchers.EDT) {
        ChooseByNamePopup.createPopup(project, model, null as PsiElement?, "")
      }

      try {
        for (query in listOf("Foo.Bar", "Foo\$Bar", "sample.Foo\$Bar")) {
          serverSession.expectRequest(serverSession.WORKSPACE_SYMBOL, { it.query == query }) {
            Either.forRight(listOf(
              WorkspaceSymbol().apply {
                name = "Bar"
                kind = SymbolKind.Class
                containerName = "sample.Foo"
                location = Either.forLeft(Location(fileUri, Range(Position(0, 0), Position(0, 3))))
              }
            ))
          }

          val results = withContext(Dispatchers.EDT) {
            popup.calcPopupElements(query, false)
          }
          serverSession.awaitExpected()
          assertEquals(listOf("sample.Foo.Bar"), results.map { model.getFullName(it) }, query)
        }
      }
      finally {
        withContext(Dispatchers.EDT) {
          popup.close(false)
        }
      }
    }

    @Test
    fun `Go to Class accepts all type kinds from SymbolInformation`() = checkSymbolKinds(workspaceSymbols = false)

    @Test
    fun `Go to Class accepts all type kinds from WorkspaceSymbol`() = checkSymbolKinds(workspaceSymbols = true)

    private fun checkSymbolKinds(workspaceSymbols: Boolean) = timeoutRunBlocking {
      val virtualFile = codeInsightFixture.configureByText("symbol_kinds.txt", "").virtualFile
      val serverSession = fakeLspIntegration.serverSession(virtualFile)
      val fileUri = serverSession.fileUri(virtualFile)

      serverSession.expectRequest(serverSession.WORKSPACE_SYMBOL, { it.query == "Test" }) {
        val symbols = SymbolKind.entries.mapIndexed { index, symbolKind ->
          SymbolInformation().apply {
            name = "Test${symbolKind.name}"
            kind = symbolKind
            location = Location(fileUri, Range(Position(index, 0), Position(index, 1)))
          }
        }
        if (workspaceSymbols) {
          Either.forRight(symbols.map { symbol ->
            WorkspaceSymbol().apply {
              name = symbol.name
              kind = symbol.kind
              location = Either.forLeft(symbol.location)
            }
          })
        }
        else {
          Either.forLeft(symbols)
        }
      }

      val model = GotoClassModel2(project)
      val popup = withContext(Dispatchers.EDT) {
        ChooseByNamePopup.createPopup(project, model, null as PsiElement?, "")
      }

      try {
        val results = withContext(Dispatchers.EDT) {
          popup.calcPopupElements("Test", false)
        }

        serverSession.awaitExpected()
        assertEquals(
          listOf("TestClass", "TestEnum", "TestInterface", "TestObject", "TestStruct"),
          results.map { checkNotNull((it as NavigationItem).name) }.sorted(),
        )
      }
      finally {
        withContext(Dispatchers.EDT) {
          popup.close(false)
        }
      }
    }

    @Test
    fun `the model builds the full name from the container name`() = timeoutRunBlocking {
      val virtualFile = codeInsightFixture.configureByText("full_name.txt", "").virtualFile
      val serverSession = fakeLspIntegration.serverSession(virtualFile)
      val fileUri = serverSession.fileUri(virtualFile)

      serverSession.expectRequest(serverSession.WORKSPACE_SYMBOL, { it.query == "Bar" }) {
        Either.forRight(listOf(
          WorkspaceSymbol().apply {
            name = "Bar"
            kind = SymbolKind.Class
            containerName = "com.foo"
            location = Either.forLeft(Location(fileUri, Range(Position(0, 0), Position(0, 3))))
          },
          WorkspaceSymbol().apply {
            name = "Bar"
            kind = SymbolKind.Class
            location = Either.forLeft(Location(fileUri, Range(Position(1, 0), Position(1, 3))))
          }
        ))
      }

      val model = GotoClassModel2(project)
      val popup = withContext(Dispatchers.EDT) {
        ChooseByNamePopup.createPopup(project, model, null as PsiElement?, "")
      }

      try {
        val results = withContext(Dispatchers.EDT) {
          popup.calcPopupElements("Bar", false)
        }

        serverSession.awaitExpected()
        assertEquals(2, results.size)
        assertEquals(listOf("Bar", "com.foo.Bar"), results.mapNotNull { model.getFullName(it) }.sorted())
      }
      finally {
        withContext(Dispatchers.EDT) {
          popup.close(false)
        }
      }
    }

    @Test
    fun `LSP server returns multiple class symbols from different files`() = timeoutRunBlocking {
      val virtualFile = codeInsightFixture.configureByText("trigger.txt", "").virtualFile
      val file1 = codeInsightFixture.addFileToProject("model.txt", "").virtualFile
      val file2 = codeInsightFixture.addFileToProject("controller.txt", "").virtualFile
      val file3 = codeInsightFixture.addFileToProject("service.txt", "").virtualFile
      val serverSession = fakeLspIntegration.serverSession(virtualFile)

      serverSession.expectRequest(serverSession.WORKSPACE_SYMBOL, { it.query == "User" }) {
        Either.forRight(listOf(
          WorkspaceSymbol().apply {
            name = "UserModel"
            kind = SymbolKind.Class
            location = Either.forLeft(
              Location(
                serverSession.fileUri(file1),
                Range(Position(0, 0), Position(0, 9))
              )
            )
          },
          WorkspaceSymbol().apply {
            name = "UserController"
            kind = SymbolKind.Class
            location = Either.forLeft(
              Location(
                serverSession.fileUri(file2),
                Range(Position(5, 0), Position(5, 14))
              )
            )
          },
          WorkspaceSymbol().apply {
            name = "UserService"
            kind = SymbolKind.Interface
            location = Either.forLeft(
              Location(
                serverSession.fileUri(file3),
                Range(Position(10, 0), Position(10, 11))
              )
            )
          },
          WorkspaceSymbol().apply {
            name = "getUser"
            kind = SymbolKind.Function
            location = Either.forLeft(
              Location(
                serverSession.fileUri(file3),
                Range(Position(11, 0), Position(11, 11))
              )
            )
          }
        ))
      }

      val model = GotoClassModel2(project)
      val popup = withContext(Dispatchers.EDT) {
        ChooseByNamePopup.createPopup(project, model, null as PsiElement?, "")
      }

      try {
        val results = withContext(Dispatchers.EDT) {
          popup.calcPopupElements("User", false)
        }

        serverSession.awaitExpected()
        assertEquals(3, results.size)

        val sortedResults = results.sortedBy { (it as NavigationItem).name }

        val navigationItem1 = sortedResults[0] as NavigationItem
        assertEquals("UserController", navigationItem1.name)
        assertEquals("UserController", navigationItem1.presentation?.presentableText)
        assertEquals("controller.txt", navigationItem1.presentation?.locationString)

        val navigationItem2 = sortedResults[1] as NavigationItem
        assertEquals("UserModel", navigationItem2.name)
        assertEquals("UserModel", navigationItem2.presentation?.presentableText)
        assertEquals("model.txt", navigationItem2.presentation?.locationString)

        val navigationItem3 = sortedResults[2] as NavigationItem
        assertEquals("UserService", navigationItem3.name)
        assertEquals("UserService", navigationItem3.presentation?.presentableText)
        assertEquals("service.txt", navigationItem3.presentation?.locationString)
      }
      finally {
        withContext(Dispatchers.EDT) {
          popup.close(false)
        }
      }
    }
  }

  @Nested
  inner class StaticResolveProvider {
    private val fakeLspIntegration by workspaceSymbolIntegrationFixture(supportsResolve = true)

    @Test
    fun `navigation resolves the range of a symbol`() = timeoutRunBlocking {
      val virtualFile = codeInsightFixture.configureByText("resolve.txt", "").virtualFile
      val targetFile = codeInsightFixture.addFileToProject("resolve_target.txt", "first\nsecond").virtualFile
      val serverSession = fakeLspIntegration.serverSession(virtualFile)

      val capabilities = serverSession.receivedRequests(serverSession.INITIALIZE).single().capabilities
      assertEquals(listOf("location.range"), capabilities.workspace.symbol.resolveSupport.properties)

      expectResolveRequest(serverSession, targetFile)
      navigateToSymbolWithoutRange(serverSession, targetFile)
      serverSession.awaitExpected()
      checkNavigation(targetFile, 8)
    }

    @Test
    fun `second navigation to a symbol does not resolve the range again`() = timeoutRunBlocking {
      val virtualFile = codeInsightFixture.configureByText("resolve_once.txt", "").virtualFile
      val targetFile = codeInsightFixture.addFileToProject("resolve_once_target.txt", "first\nsecond").virtualFile
      val serverSession = fakeLspIntegration.serverSession(virtualFile)

      expectResolveRequest(serverSession, targetFile)
      navigateToSymbolWithoutRange(serverSession, targetFile)
      serverSession.awaitExpected()
      checkNavigation(targetFile, 8)

      withContext(Dispatchers.EDT) {
        val editor = checkNotNull(FileEditorManager.getInstance(project).selectedTextEditor)
        editor.caretModel.moveToOffset(0)
      }
      // The client keeps the symbol list of the last query, so the popup sends no second `workspace/symbol` request.
      navigateFromGotoSymbolPopup("LazySymbol")
      checkNavigation(targetFile, 8)
      assertEquals(1, serverSession.receivedRequests(serverSession.WORKSPACE_SYMBOL_RESOLVE).size)
    }

    @Test
    fun `resolve keeps the hash code of the navigation item`() = timeoutRunBlocking {
      val virtualFile = codeInsightFixture.configureByText("resolve_hash.txt", "").virtualFile
      val targetFile = codeInsightFixture.addFileToProject("resolve_hash_target.txt", "first\nsecond").virtualFile
      val serverSession = fakeLspIntegration.serverSession(virtualFile)

      expectResolveRequest(serverSession, targetFile)
      expectSymbolWithoutRange(serverSession, targetFile)
      val navigationItem = findInGotoSymbolPopup("LazySymbol")
      val hashCode = navigationItem.hashCode()
      withContext(Dispatchers.EDT) {
        navigationItem.navigate(true)
      }
      serverSession.awaitExpected()
      checkNavigation(targetFile, 8)

      // Search Everywhere keeps the items of a search as the keys of a hash map.
      assertEquals(hashCode, navigationItem.hashCode())
    }

    @Test
    fun `navigation to a symbol with a range cancels the resolve request`() = timeoutRunBlocking {
      val virtualFile = codeInsightFixture.configureByText("cancel_resolve.txt", "").virtualFile
      val targetFile = codeInsightFixture.addFileToProject("cancel_resolve_target.txt", "first\nsecond").virtualFile
      val rangedTargetFile = codeInsightFixture.addFileToProject("cancel_resolve_ranged_target.txt", "first\nsecond").virtualFile
      val serverSession = fakeLspIntegration.serverSession(virtualFile)

      val pendingResolve = UnansweredRequest()
      val resolveArrived = serverSession.expectRequest(serverSession.WORKSPACE_SYMBOL_RESOLVE) { pendingResolve.hold() }
      navigateToSymbolWithoutRange(serverSession, targetFile)
      resolveArrived.await()

      serverSession.expectRequest(serverSession.WORKSPACE_SYMBOL, { it.query == "RangedSymbol" }) {
        Either.forRight(listOf(
          WorkspaceSymbol().apply {
            name = "RangedSymbol"
            kind = SymbolKind.Function
            location = Either.forLeft(Location(serverSession.fileUri(rangedTargetFile), Range(Position(1, 2), Position(1, 6))))
          }
        ))
      }
      navigateFromGotoSymbolPopup("RangedSymbol")

      checkNavigation(rangedTargetFile, 8)
      waitUntilAssertSucceeds(message = "The newer navigation must cancel the resolve request") {
        assertTrue(pendingResolve.isCancelled)
      }
    }
  }

  @Nested
  inner class NoStaticResolveProvider {
    private val fakeLspIntegration by workspaceSymbolIntegrationFixture()

    @Test
    fun `navigation resolves the range when the dynamic registration has the resolve provider`() = timeoutRunBlocking {
      val virtualFile = codeInsightFixture.configureByText("dynamic_resolve.txt", "").virtualFile
      val targetFile = codeInsightFixture.addFileToProject("dynamic_resolve_target.txt", "first\nsecond").virtualFile
      awaitFileOpenedByLspServer(project, virtualFile)
      val serverSession = fakeLspIntegration.serverSession(virtualFile)
      serverSession.sendRequest(serverSession.REGISTER_CAPABILITY) {
        RegistrationParams(listOf(Registration("workspace-symbol", "workspace/symbol", WorkspaceSymbolRegistrationOptions().apply {
          resolveProvider = true
        })))
      }

      expectResolveRequest(serverSession, targetFile)
      navigateToSymbolWithoutRange(serverSession, targetFile)
      serverSession.awaitExpected()
      checkNavigation(targetFile, 8)
    }

    @Test
    fun `navigation opens the file when the server does not support resolve`() = timeoutRunBlocking {
      val virtualFile = codeInsightFixture.configureByText("no_resolve.txt", "").virtualFile
      val targetFile = codeInsightFixture.addFileToProject("no_resolve_target.txt", "first\nsecond").virtualFile
      val serverSession = fakeLspIntegration.serverSession(virtualFile)

      navigateToSymbolWithoutRange(serverSession, targetFile)
      serverSession.awaitExpected()
      // The client decides about the resolve before it opens the file.
      checkNavigation(targetFile, 0)
      assertTrue(serverSession.receivedRequests(serverSession.WORKSPACE_SYMBOL_RESOLVE).isEmpty(),
                 "Expected no workspaceSymbol/resolve when the server does not support it")
    }
  }
}

/** Gives each name of [qualifiedNames], its qualified name, and one item per name. A name can have `#`. */
private class HashNameSymbolContributor(
  private val qualifiedNames: Map<String, String>,
) : ChooseByNameContributorEx, GotoClassContributor {
  private val items = qualifiedNames.keys.associateWith { FakeSymbolItem(it) }

  override fun getQualifiedName(item: NavigationItem): String? = item.name?.let(qualifiedNames::get)

  override fun getQualifiedNameSeparator(): String = "."

  override fun processNames(processor: Processor<in String>, scope: GlobalSearchScope, filter: IdFilter?) {
    qualifiedNames.keys.all(processor::process)
  }

  override fun processElementsWithName(name: String, processor: Processor<in NavigationItem>, parameters: FindSymbolParameters) {
    items[name]?.let(processor::process)
  }
}

/** A navigation item without PSI, as a contributor of a language without an index gives. */
private class FakeSymbolItem(private val itemName: String) : NavigationItem {
  override fun getName(): String = itemName
  override fun getPresentation(): ItemPresentation = PresentationData(itemName, null, null, null)
  override fun navigate(requestFocus: Boolean) {}
  override fun canNavigate(): Boolean = false
  override fun canNavigateToSource(): Boolean = false
}
