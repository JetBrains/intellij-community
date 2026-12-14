package com.intellij.platform.lsp

import com.intellij.lang.documentation.ide.IdeDocumentationTargetProvider
import com.intellij.model.Pointer
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.backend.documentation.DocumentationData
import com.intellij.platform.backend.documentation.DocumentationTarget
import com.intellij.platform.backend.documentation.impl.InternalLinkResult
import com.intellij.platform.backend.documentation.impl.computeDocumentationAsync
import com.intellij.platform.backend.documentation.impl.handleLink
import com.intellij.platform.backend.documentation.impl.resolveLinkToTarget
import com.intellij.platform.lsp.api.customization.LspCustomization
import com.intellij.platform.lsp.api.customization.LspHoverCustomizer
import com.intellij.platform.lsp.api.customization.LspHoverSupport
import com.intellij.platform.lsp.common.fakeLspIntegrationFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightFixture
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.eclipse.lsp4j.Hover
import org.eclipse.lsp4j.HoverRegistrationOptions
import org.eclipse.lsp4j.Location
import org.eclipse.lsp4j.MarkedString
import org.eclipse.lsp4j.MarkupContent
import org.eclipse.lsp4j.MarkupKind
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.Registration
import org.eclipse.lsp4j.RegistrationParams
import org.eclipse.lsp4j.jsonrpc.messages.Either
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test


private const val TARGET_LINK: String = "test:target"

@TestApplication
internal class LspHoverTest {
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
   * [DynamicRegistration] needs a server without the static hover capability.
   */
  private fun hoverIntegrationFixture(lspCustomization: LspCustomization = LspCustomization()) =
    projectFixture.fakeLspIntegrationFixture(
      lspCustomization = lspCustomization,
      configureServerCapabilities = {
        hoverProvider = Either.forLeft(true)
      },
    )

  @Nested
  inner class BasicHover {
    private val fakeLspIntegration by hoverIntegrationFixture()

    @Test
    fun `hover returns content for symbol`() = timeoutRunBlocking {
      val virtualFile = codeInsightFixture.configureByText("test.txt", "hello world").virtualFile
      val serverSession = fakeLspIntegration.serverSession(virtualFile)
      val fileUri = serverSession.fileUri(virtualFile)

      serverSession.expectRequest(serverSession.HOVER, { it.textDocument.uri == fileUri }) {
        Hover(MarkupContent(MarkupKind.PLAINTEXT, "Hello documentation"), Range(Position(0, 0), Position(0, 5)))
      }

      val offset = withContext(Dispatchers.EDT) { codeInsightFixture.caretOffset }
      val targets = readAction {
        IdeDocumentationTargetProvider.getInstance(project).documentationTargets(codeInsightFixture.editor, codeInsightFixture.file, offset)
      }
      serverSession.awaitExpected()

      assertEquals(1, targets.size)
      val html = readAction { (targets[0].computeDocumentation() as DocumentationData).html }
      assertEquals("<div class='content'>Hello documentation</div>", html)
    }

    @Test
    fun `hover returns null when no information available`() = timeoutRunBlocking {
      val virtualFile = codeInsightFixture.configureByText("test.txt", "hello world").virtualFile
      val serverSession = fakeLspIntegration.serverSession(virtualFile)
      val fileUri = serverSession.fileUri(virtualFile)

      serverSession.expectRequest(serverSession.HOVER, { it.textDocument.uri == fileUri }) {
        Hover()
      }

      val offset = withContext(Dispatchers.EDT) { codeInsightFixture.caretOffset }
      val targets = readAction {
        IdeDocumentationTargetProvider.getInstance(project).documentationTargets(codeInsightFixture.editor, codeInsightFixture.file, offset)
      }
      serverSession.awaitExpected()

      assertTrue(targets.isEmpty(), "Expected no documentation targets for empty hover")
    }
  }

  @Nested
  inner class ContentFormats {
    private val fakeLspIntegration by hoverIntegrationFixture()

    @Test
    fun `hover with plaintext content`() = timeoutRunBlocking {
      val virtualFile = codeInsightFixture.configureByText("test.txt", "hello world").virtualFile
      val serverSession = fakeLspIntegration.serverSession(virtualFile)
      val fileUri = serverSession.fileUri(virtualFile)

      serverSession.expectRequest(serverSession.HOVER, { it.textDocument.uri == fileUri }) {
        Hover(MarkupContent(MarkupKind.PLAINTEXT, "plain text documentation"))
      }

      val offset = withContext(Dispatchers.EDT) { codeInsightFixture.caretOffset }
      val targets = readAction {
        IdeDocumentationTargetProvider.getInstance(project).documentationTargets(codeInsightFixture.editor, codeInsightFixture.file, offset)
      }
      serverSession.awaitExpected()

      assertEquals(1, targets.size)
      val html = readAction { (targets[0].computeDocumentation() as DocumentationData).html }
      assertEquals("<div class='content'>plain text documentation</div>", html)
    }

    @Test
    fun `hover with markdown content`() = timeoutRunBlocking {
      val virtualFile = codeInsightFixture.configureByText("test.txt", "hello world").virtualFile
      val serverSession = fakeLspIntegration.serverSession(virtualFile)
      val fileUri = serverSession.fileUri(virtualFile)

      serverSession.expectRequest(serverSession.HOVER, { it.textDocument.uri == fileUri }) {
        Hover(MarkupContent(MarkupKind.MARKDOWN, "**bold** _italic_ `code`"))
      }

      val offset = withContext(Dispatchers.EDT) { codeInsightFixture.caretOffset }
      val targets = readAction {
        IdeDocumentationTargetProvider.getInstance(project).documentationTargets(codeInsightFixture.editor, codeInsightFixture.file, offset)
      }
      serverSession.awaitExpected()

      assertEquals(1, targets.size)
      val html = readAction { (targets[0].computeDocumentation() as DocumentationData).html }
      assertTrue(html.contains("<b>bold</b>"), "Expected b in: $html")
      assertTrue(html.contains("<i>italic</i>"), "Expected i in: $html")
      assertTrue(html.contains("<code>code</code>"), "Expected code in: $html")
    }

    @Test
    fun `hover with MarkedString content`() = timeoutRunBlocking {
      val virtualFile = codeInsightFixture.configureByText("test.txt", "hello world").virtualFile
      val serverSession = fakeLspIntegration.serverSession(virtualFile)
      val fileUri = serverSession.fileUri(virtualFile)

      @Suppress("DEPRECATION")
      serverSession.expectRequest(serverSession.HOVER, { it.textDocument.uri == fileUri }) {
        Hover(listOf(Either.forRight(MarkedString("text", "foobar"))))
      }

      val offset = withContext(Dispatchers.EDT) { codeInsightFixture.caretOffset }
      val targets = readAction {
        IdeDocumentationTargetProvider.getInstance(project).documentationTargets(codeInsightFixture.editor, codeInsightFixture.file, offset)
      }
      serverSession.awaitExpected()

      assertEquals(1, targets.size)
      val html = readAction { (targets[0].computeDocumentation() as DocumentationData).html }
      assertTrue(html.contains("<div class='definition'>"), "Expected definition section in: $html")
      assertTrue(html.contains("foobar"), "Expected code content in: $html")
    }

    @Test
    fun `hover with multiple MarkedString contents`() = timeoutRunBlocking {
      val virtualFile = codeInsightFixture.configureByText("test.txt", "hello world").virtualFile
      val serverSession = fakeLspIntegration.serverSession(virtualFile)
      val fileUri = serverSession.fileUri(virtualFile)

      @Suppress("DEPRECATION")
      serverSession.expectRequest(serverSession.HOVER, { it.textDocument.uri == fileUri }) {
        Hover(listOf(
          Either.forRight(MarkedString("text", "foobar")),
          Either.forRight(MarkedString("text", "bazqux")),
        ))
      }

      val offset = withContext(Dispatchers.EDT) { codeInsightFixture.caretOffset }
      val targets = readAction {
        IdeDocumentationTargetProvider.getInstance(project).documentationTargets(codeInsightFixture.editor, codeInsightFixture.file, offset)
      }
      serverSession.awaitExpected()

      assertEquals(1, targets.size)
      val html = readAction { (targets[0].computeDocumentation() as DocumentationData).html }
      assertTrue(html.contains("foobar"), "Expected first code block in: $html")
      assertTrue(html.contains("bazqux"), "Expected second code block in: $html")
    }

    @Test
    fun `hover with MarkupContent`() = timeoutRunBlocking {
      val virtualFile = codeInsightFixture.configureByText("test.txt", "hello world").virtualFile
      val serverSession = fakeLspIntegration.serverSession(virtualFile)
      val fileUri = serverSession.fileUri(virtualFile)

      serverSession.expectRequest(serverSession.HOVER, { it.textDocument.uri == fileUri }) {
        Hover(MarkupContent(MarkupKind.MARKDOWN, "# Header\n\nSome documentation"))
      }

      val offset = withContext(Dispatchers.EDT) { codeInsightFixture.caretOffset }
      val targets = readAction {
        IdeDocumentationTargetProvider.getInstance(project).documentationTargets(codeInsightFixture.editor, codeInsightFixture.file, offset)
      }
      serverSession.awaitExpected()

      assertEquals(1, targets.size)
      val html = readAction { (targets[0].computeDocumentation() as DocumentationData).html }
      assertTrue(html.contains("Header"), "Expected heading in: $html")
      assertTrue(html.contains("Some documentation"), "Expected paragraph in: $html")
    }
  }

  @Nested
  inner class ShouldAskServerForHoverFalse {
    private val fakeLspIntegration by hoverIntegrationFixture(object : LspCustomization() {
      override val hoverCustomizer: LspHoverCustomizer = object : LspHoverSupport() {
        override fun shouldAskServerForHover(file: VirtualFile): Boolean = false
      }
    })

    @Suppress("AssertBetweenInconvertibleTypes") // Qodana bug
    @Test
    fun `hover is not requested when the customizer declines the file`() = timeoutRunBlocking {
      val virtualFile = codeInsightFixture.configureByText("test.txt", "hello world").virtualFile
      val serverSession = fakeLspIntegration.serverSession(virtualFile)

      val offset = withContext(Dispatchers.EDT) { codeInsightFixture.caretOffset }
      val targets = readAction {
        IdeDocumentationTargetProvider.getInstance(project).documentationTargets(codeInsightFixture.editor, codeInsightFixture.file, offset)
      }

      assertEquals(emptyList<Any>(), serverSession.receivedRequests(serverSession.HOVER),
                   "Expected no textDocument/hover for a file that the customizer declines")
      assertTrue(targets.isEmpty(), "Expected no documentation targets for a file that the customizer declines")
    }
  }

  @Nested
  inner class HoverLinks {
    private val targetLocation = Location("file:///library/Target.java", Range(Position(3, 4), Position(3, 4)))

    private val fakeLspIntegration by hoverIntegrationFixture(object : LspCustomization() {
      override val hoverCustomizer: LspHoverCustomizer = object : LspHoverSupport() {
        override fun resolveLinkLocation(url: String): Location? = if (url == TARGET_LINK) targetLocation else null
      }
    })

    private suspend fun hoverTarget(): Pointer<out DocumentationTarget> {
      val virtualFile = codeInsightFixture.configureByText("links.txt", "hello world").virtualFile
      val serverSession = fakeLspIntegration.serverSession(virtualFile)
      val fileUri = serverSession.fileUri(virtualFile)
      serverSession.expectRequest(serverSession.HOVER, { it.textDocument.uri == fileUri }) {
        Hover(MarkupContent(MarkupKind.MARKDOWN, "See [Target]($TARGET_LINK)"))
      }
      val offset = withContext(Dispatchers.EDT) { codeInsightFixture.caretOffset }
      val targets = readAction {
        IdeDocumentationTargetProvider.getInstance(project).documentationTargets(codeInsightFixture.editor, codeInsightFixture.file, offset)
      }
      serverSession.awaitExpected()
      return targets.single().createPointer()
    }

    @Test
    fun `a resolved link shows the hover at its location`() = timeoutRunBlocking {
      val hoverTarget = hoverTarget()
      val linkTarget = checkNotNull(resolveLinkToTarget(hoverTarget, TARGET_LINK)) { "Expected the customizer to resolve the link" }

      val serverSession = fakeLspIntegration.serverSession()
      serverSession.expectRequest(serverSession.HOVER, { it.textDocument.uri == targetLocation.uri && it.position == Position(3, 4) }) {
        Hover(MarkupContent(MarkupKind.PLAINTEXT, "Target documentation"))
      }
      val html = coroutineScope { computeDocumentationAsync(linkTarget).await() }?.html
      serverSession.awaitExpected()

      assertEquals("<div class='content'>Target documentation</div>", html)
      readAction {
        val target = linkTarget.dereference()!!
        assertEquals("Target.java", target.computePresentation().presentableText)
        assertNotNull(target.navigatable, "Expected navigation to the link location")
      }
    }

    @Test
    fun `an unresolved link of another scheme does not go to the browser`() = timeoutRunBlocking {
      val result = handleLink(hoverTarget(), "command:vscode.open?%5B%5D")

      assertTrue(result is InternalLinkResult.Updater, "Expected an update that keeps the page, got $result")
    }

    @Test
    fun `a web link goes to the browser`() = timeoutRunBlocking {
      val result = handleLink(hoverTarget(), "https://example.com")

      assertEquals(InternalLinkResult.CannotResolve, result, "Expected the platform to open the link in the browser")
    }
  }

  @Nested
  inner class DynamicRegistration {
    private val fakeLspIntegration by projectFixture.fakeLspIntegrationFixture()

    @Test
    fun `hover works with a dynamic registration only`() = timeoutRunBlocking {
      val virtualFile = codeInsightFixture.configureByText("test.txt", "hello world").virtualFile
      val serverSession = fakeLspIntegration.serverSession(virtualFile)
      val fileUri = serverSession.fileUri(virtualFile)
      serverSession.sendRequest(serverSession.REGISTER_CAPABILITY) {
        RegistrationParams(listOf(Registration("hover", "textDocument/hover", HoverRegistrationOptions())))
      }

      serverSession.expectRequest(serverSession.HOVER, { it.textDocument.uri == fileUri }) {
        Hover(MarkupContent(MarkupKind.PLAINTEXT, "Hello documentation"))
      }

      val offset = withContext(Dispatchers.EDT) { codeInsightFixture.caretOffset }
      val targets = readAction {
        IdeDocumentationTargetProvider.getInstance(project).documentationTargets(codeInsightFixture.editor, codeInsightFixture.file, offset)
      }
      serverSession.awaitExpected()

      assertEquals(1, targets.size)
    }

    @Suppress("AssertBetweenInconvertibleTypes") // Qodana bug
    @Test
    fun `hover is not requested without a dynamic registration`() = timeoutRunBlocking {
      val virtualFile = codeInsightFixture.configureByText("test.txt", "hello world").virtualFile
      val serverSession = fakeLspIntegration.serverSession(virtualFile)

      // The documentation target provider waits for the hover response synchronously.
      val offset = withContext(Dispatchers.EDT) { codeInsightFixture.caretOffset }
      val targets = readAction {
        IdeDocumentationTargetProvider.getInstance(project).documentationTargets(codeInsightFixture.editor, codeInsightFixture.file, offset)
      }

      assertEquals(emptyList<Any>(), serverSession.receivedRequests(serverSession.HOVER),
                   "Expected no textDocument/hover without a registration")
      assertTrue(targets.isEmpty(), "Expected no documentation targets without a registration")
    }
  }
}
