// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.lsp

import com.intellij.ide.util.gotoByName.ChooseByNamePopup
import com.intellij.ide.util.gotoByName.GotoClassModel2
import com.intellij.ide.util.gotoByName.GotoSymbolModel2
import com.intellij.navigation.NavigationItem
import com.intellij.openapi.application.EDT
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.lsp.common.FakeLspServerSession
import com.intellij.platform.lsp.common.UnansweredRequest
import com.intellij.platform.lsp.common.fakeLspIntegrationFixture
import com.intellij.platform.lsp.testFramework.awaitFileOpenedByLspServer
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightFixture
import com.intellij.psi.PsiElement
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.common.waitUntilAssertSucceeds
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.eclipse.lsp4j.Location
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.Registration
import org.eclipse.lsp4j.RegistrationParams
import org.eclipse.lsp4j.SymbolInformation
import org.eclipse.lsp4j.SymbolKind
import org.eclipse.lsp4j.WorkspaceSymbol
import org.eclipse.lsp4j.WorkspaceSymbolLocation
import org.eclipse.lsp4j.WorkspaceSymbolOptions
import org.eclipse.lsp4j.WorkspaceSymbolRegistrationOptions
import org.eclipse.lsp4j.jsonrpc.messages.Either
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
  inner class GotoClass {
    private val fakeLspIntegration by workspaceSymbolIntegrationFixture()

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
