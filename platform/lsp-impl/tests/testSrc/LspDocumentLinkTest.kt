// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.lsp

import com.intellij.codeInsight.daemon.impl.HighlightInfo
import com.intellij.codeInsight.navigation.getCtrlMouseData
import com.intellij.ide.IdeBundle
import com.intellij.model.Symbol
import com.intellij.model.psi.impl.targetSymbols
import com.intellij.navigation.NavigatableSymbol
import com.intellij.openapi.actionSystem.IdeActions.ACTION_GOTO_DECLARATION
import com.intellij.openapi.application.readAction
import com.intellij.openapi.editor.colors.CodeInsightColors
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.backend.documentation.DocumentationTarget
import com.intellij.platform.backend.navigation.NavigationRequest
import com.intellij.platform.backend.navigation.impl.DirectoryNavigationRequest
import com.intellij.platform.backend.navigation.impl.RawNavigationRequest
import com.intellij.platform.backend.navigation.impl.SourceNavigationRequest
import com.intellij.platform.backend.presentation.TargetPresentation
import com.intellij.platform.lsp.api.customization.LspCustomization
import com.intellij.platform.lsp.api.customization.LspDocumentLinkCustomizer
import com.intellij.platform.lsp.api.customization.LspDocumentLinkSupport
import com.intellij.platform.lsp.common.FakeLspServerSession
import com.intellij.platform.lsp.common.fakeLspIntegrationFixture
import com.intellij.platform.lsp.impl.features.highlighting.LspHighlightingApplier
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightFixture
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.common.waitUntilAssertSucceeds
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import org.eclipse.lsp4j.DocumentLink
import org.eclipse.lsp4j.DocumentLinkOptions
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.ProgressParams
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.jsonrpc.messages.Either
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test

/**
 * [textDocument/documentLink](https://microsoft.github.io/language-server-protocol/specification/#textDocument_documentLink)
 * and its rendering, resolution, navigation and labels.
 *
 * Links reach the editor through [LspHighlightingApplier], so the tests await the highlighting rather than call a provider directly.
 */
@TestApplication
internal class LspDocumentLinkTest {
  companion object {
    private val tempDirFixture = tempPathFixture()
    private val projectFixture = projectFixture(tempDirFixture, openAfterCreation = true)
    private val project by projectFixture

    @Suppress("unused")
    private val moduleFixture = projectFixture.moduleFixture(tempDirFixture, addPathToSourceRoot = true)

    /**
     * `LINK` at offsets 4..8 is the link. Nothing in the text looks like a path or a URL,
     * so no native reference competes with the LSP one.
     */
    private const val TEXT: String = "see LINK for details"
    private val LINK_RANGE: Range = Range(Position(0, 4), Position(0, 8))
    private val LINK_TEXT_RANGE: TextRange = TextRange(4, 8)
    private const val OFFSET_IN_LINK: Int = 6
    private const val URL: String = "https://example.com/page"
    private const val TARGET_FILE_NAME: String = "target.txt"
    private const val DECLINED_FILE_NAME: String = "documentLinksDeclined.txt"
  }

  private val codeInsightFixture by codeInsightFixture(projectFixture, tempDirFixture)

  private val fakeLspIntegration by projectFixture.fakeLspIntegrationFixture(
    lspCustomization = object : LspCustomization() {
      override val documentLinkCustomizer: LspDocumentLinkCustomizer = object : LspDocumentLinkSupport() {
        override fun shouldAskServerForDocumentLinks(file: VirtualFile): Boolean = file.name != DECLINED_FILE_NAME
      }
    },
    configureServerCapabilities = {
      documentLinkProvider = DocumentLinkOptions(true)
    },
  )

  /**
   * Creates the test file, expects the `textDocument/documentLink` request that the client sends right after didOpen, then opens the file.
   * The handler answers with [link], so [link] can use the URIs of the session and gets the test file.
   */
  private suspend fun openFileWithLink(link: FakeLspServerSession.(VirtualFile) -> DocumentLink): Pair<VirtualFile, FakeLspServerSession> {
    val serverSession = fakeLspIntegration.unstartedServerSession()
    val virtualFile = codeInsightFixture.addFileToProject("test.txt", TEXT).virtualFile
    serverSession.expectRequest(serverSession.DOCUMENT_LINK, { it.textDocument.uri == serverSession.fileUri(virtualFile) }) {
      listOf(serverSession.link(virtualFile))
    }
    codeInsightFixture.configureFromExistingVirtualFile(virtualFile)
    return virtualFile to serverSession
  }

  private fun documentLink(target: String? = null, tooltip: String? = null): DocumentLink =
    DocumentLink(LINK_RANGE, target, null, tooltip)

  /** Collects what the applier renders, retrying until the response to `textDocument/documentLink` has arrived. */
  private suspend fun awaitLinkHighlighting(): List<HighlightInfo> {
    var highlights: List<HighlightInfo> = emptyList()
    waitUntilAssertSucceeds("Expected the document link to be highlighted") {
      highlights = readAction {
        LspHighlightingApplier.getInstance(project).collectHighlightInfos(
          codeInsightFixture.file, codeInsightFixture.file.virtualFile, codeInsightFixture.editor.document)
      }
      assertTrue(highlights.isNotEmpty(), "No highlighting collected yet")
    }
    return highlights
  }

  private suspend fun awaitLinkLabel(): String? = awaitLinkHighlighting().single().description

  /**
   * Resolves the link, which is what sends `documentLink/resolve`.
   * The request is synchronous, so this must not run on the EDT.
   */
  private suspend fun resolveLinkSymbols(): Collection<Symbol> = readAction {
    targetSymbols(codeInsightFixture.file, OFFSET_IN_LINK)
  }

  private suspend fun resolveLinkSymbol(): Symbol {
    val symbols = resolveLinkSymbols()
    assertEquals(1, symbols.size, "Expected the document link to resolve to a single symbol: $symbols")
    return symbols.single()
  }

  private suspend fun navigationRequest(symbol: Symbol): NavigationRequest? = readAction {
    val targets = (symbol as NavigatableSymbol).getNavigationTargets(project)
    assertEquals(1, targets.size, "Expected a single navigation target: $targets")
    targets.single().navigationRequest()
  }

  private suspend fun presentation(symbol: Symbol): TargetPresentation = readAction {
    (symbol as DocumentationTarget).computePresentation()
  }

  private fun addTargetFile(): VirtualFile =
    codeInsightFixture.addFileToProject(TARGET_FILE_NAME, "target file contents").virtualFile

  @Nested
  inner class Rendering {
    @Test
    fun `given a link when the file is highlighted then its range is rendered as a link`() = timeoutRunBlocking {
      val (_, serverSession) = openFileWithLink { documentLink(target = URL) }

      val highlighting = awaitLinkHighlighting().single()

      serverSession.awaitExpected()
      assertEquals(LINK_TEXT_RANGE, TextRange(highlighting.startOffset, highlighting.endOffset))
      assertEquals(CodeInsightColors.INACTIVE_HYPERLINK_ATTRIBUTES, highlighting.forcedTextAttributesKey)
    }

    @Test
    fun `given a tooltip from the server when the file is highlighted then it wins over the defaults`() = timeoutRunBlocking {
      val (_, serverSession) = openFileWithLink { documentLink(target = URL, tooltip = "Open the manual") }

      val label = awaitLinkLabel()

      serverSession.awaitExpected()
      assertTrue(label!!.startsWith("Open the manual"), "Expected the server tooltip in: $label")
    }

    @Test
    fun `given no tooltip and a URL target when the file is highlighted then the label offers to open a browser`() = timeoutRunBlocking {
      val (_, serverSession) = openFileWithLink { documentLink(target = URL) }

      val label = awaitLinkLabel()

      serverSession.awaitExpected()
      assertTrue(label!!.startsWith(IdeBundle.message("open.url.in.browser.tooltip")), "Unexpected label: $label")
    }

    @Test
    fun `given no tooltip and a file target when the file is highlighted then it carries no label`() = timeoutRunBlocking {
      val targetFile = addTargetFile()
      val (_, serverSession) = openFileWithLink { documentLink(target = fileUri(targetFile)) }

      val label = awaitLinkLabel()

      serverSession.awaitExpected()
      assertNull(label, "Expected the underline to speak for itself")
    }

    @Test
    fun `given an unresolved link when the file is highlighted then it carries no label`() = timeoutRunBlocking {
      val (_, serverSession) = openFileWithLink { documentLink() }

      val label = awaitLinkLabel()

      serverSession.awaitExpected()
      // The applier labels the link before `documentLink/resolve` runs, so a link that resolves to a URL isn't labelled either.
      assertNull(label, "Expected no label before the target is known")
    }
  }

  @Nested
  inner class ShouldAskServerForDocumentLinksFalse {
    @Suppress("AssertBetweenInconvertibleTypes") // Qodana bug
    @Test
    fun `given a file that the customizer declines when it is highlighted then the server is not asked for links`() = timeoutRunBlocking {
      val virtualFile = codeInsightFixture.configureByText(DECLINED_FILE_NAME, TEXT).virtualFile
      val serverSession = fakeLspIntegration.serverSession(virtualFile)

      val highlights = readAction {
        LspHighlightingApplier.getInstance(project).collectHighlightInfos(codeInsightFixture.file, virtualFile, codeInsightFixture.editor.document)
      }

      assertEquals(emptyList<Any>(), highlights)
      assertEquals(emptyList<Any>(), serverSession.receivedRequests(serverSession.DOCUMENT_LINK))
    }
  }

  @Nested
  inner class Resolution {
    @Test
    fun `given a link without a target when the reference resolves then the resolved target is used`() = timeoutRunBlocking {
      val targetFile = addTargetFile()
      val (_, serverSession) = openFileWithLink { documentLink() }
      serverSession.expectRequest(serverSession.DOCUMENT_LINK_RESOLVE, { it.range == LINK_RANGE }) {
        documentLink(target = serverSession.fileUri(targetFile))
      }

      awaitLinkHighlighting()
      val request = navigationRequest(resolveLinkSymbol())

      serverSession.awaitExpected()
      assertEquals(targetFile, assertInstanceOf(SourceNavigationRequest::class.java, request).file)
    }

    @Test
    fun `given a file target when the reference resolves then navigation opens the file at its start`() = timeoutRunBlocking {
      val targetFile = addTargetFile()
      val (_, serverSession) = openFileWithLink { documentLink(target = fileUri(targetFile)) }

      awaitLinkHighlighting()
      val request = navigationRequest(resolveLinkSymbol())

      serverSession.awaitExpected()
      val sourceRequest = assertInstanceOf(SourceNavigationRequest::class.java, request)
      assertEquals(targetFile, sourceRequest.file)
      assertEquals(0, sourceRequest.offsetMarker?.startOffset)
    }

    @Test
    fun `given a directory target when the reference resolves then navigation goes to the directory`() = timeoutRunBlocking {
      val (virtualFile, serverSession) = openFileWithLink { file -> documentLink(target = fileUri(file.parent)) }
      val directory = virtualFile.parent

      awaitLinkHighlighting()
      val request = navigationRequest(resolveLinkSymbol())

      serverSession.awaitExpected()
      assertEquals(directory, assertInstanceOf(DirectoryNavigationRequest::class.java, request).directory.virtualFile)
    }

    @Test
    fun `given a URL target when the reference resolves then navigation leaves the IDE`() = timeoutRunBlocking {
      val (_, serverSession) = openFileWithLink { documentLink(target = URL) }

      awaitLinkHighlighting()
      val symbol = resolveLinkSymbol()
      val request = navigationRequest(symbol)

      serverSession.awaitExpected()
      assertEquals(URL, presentation(symbol).presentableText)
      assertNotNull(assertInstanceOf(RawNavigationRequest::class.java, request), "Expected the browser to be asked to open the URL")
    }

    @Test
    fun `given a target with no file when the reference resolves then there is no symbol`() = timeoutRunBlocking {
      val (_, serverSession) = openFileWithLink { file -> documentLink(target = fileUri(file) + ".missing") }

      awaitLinkHighlighting()
      val symbols = resolveLinkSymbols()

      serverSession.awaitExpected()
      assertTrue(symbols.isEmpty(), "Expected no symbol for a target that resolves to no file: $symbols")
    }
  }

  @Nested
  inner class PartialResults {
    /** `details` at offsets 13..20 of [TEXT]: a second range that no other test uses. */
    private val secondLinkRange = Range(Position(0, 13), Position(0, 20))
    private val secondLinkTextRange = TextRange(13, 20)

    private suspend fun awaitLinkRanges(): List<TextRange> =
      awaitLinkHighlighting().map { TextRange(it.startOffset, it.endOffset) }.sortedBy { it.startOffset }

    @Test
    fun `partial result chunks become the document links when the final response is empty`() = timeoutRunBlocking {
      val serverSession = fakeLspIntegration.unstartedServerSession()
      val virtualFile = codeInsightFixture.addFileToProject("partialChunks.txt", TEXT).virtualFile
      serverSession.expectRequest(serverSession.DOCUMENT_LINK, { it.textDocument.uri == serverSession.fileUri(virtualFile) }) { params ->
        val token = checkNotNull(params.partialResultToken) { "the client sent no partialResultToken" }
        serverSession.sendNotification(serverSession.PROGRESS) {
          ProgressParams(token, Either.forRight(listOf(documentLink(target = URL))))
        }
        serverSession.sendNotification(serverSession.PROGRESS) {
          ProgressParams(token, Either.forRight(listOf(DocumentLink(secondLinkRange, URL, null, null))))
        }
        // A server that streams the links returns an empty final response
        emptyList()
      }
      codeInsightFixture.configureFromExistingVirtualFile(virtualFile)

      val ranges = awaitLinkRanges()

      serverSession.awaitExpected()
      assertEquals(listOf(LINK_TEXT_RANGE, secondLinkTextRange), ranges)
    }

    @Test
    fun `a link in a chunk and in the final response becomes one link`() = timeoutRunBlocking {
      val serverSession = fakeLspIntegration.unstartedServerSession()
      val virtualFile = codeInsightFixture.addFileToProject("partialDedupe.txt", TEXT).virtualFile
      serverSession.expectRequest(serverSession.DOCUMENT_LINK, { it.textDocument.uri == serverSession.fileUri(virtualFile) }) { params ->
        val token = checkNotNull(params.partialResultToken) { "the client sent no partialResultToken" }
        serverSession.sendNotification(serverSession.PROGRESS) {
          ProgressParams(token, Either.forRight(listOf(documentLink(target = URL))))
        }
        // A misbehaving server repeats the streamed link in the final response
        listOf(documentLink(target = URL), DocumentLink(secondLinkRange, URL, null, null))
      }
      codeInsightFixture.configureFromExistingVirtualFile(virtualFile)

      val ranges = awaitLinkRanges()

      serverSession.awaitExpected()
      assertEquals(listOf(LINK_TEXT_RANGE, secondLinkTextRange), ranges)
    }
  }

  @Nested
  inner class Labels {
    private suspend fun ctrlHoverHint(): String? = readAction {
      getCtrlMouseData(ACTION_GOTO_DECLARATION, codeInsightFixture.editor, codeInsightFixture.file, OFFSET_IN_LINK)?.hintText
    }

    @Test
    fun `given a file target when hovering over the link then there is no hint`() = timeoutRunBlocking {
      val targetFile = addTargetFile()
      val (_, serverSession) = openFileWithLink { documentLink(target = fileUri(targetFile)) }

      awaitLinkHighlighting()
      val hint = ctrlHoverHint()

      serverSession.awaitExpected()
      assertNull(hint, "Expected no hint until the server's hover content can be shown")
    }

    @Test
    fun `given a URL target when hovering over the link then the hint says what the editor says`() = timeoutRunBlocking {
      val (_, serverSession) = openFileWithLink { documentLink(target = URL) }

      val editorLabel = awaitLinkLabel()
      val hint = ctrlHoverHint()

      serverSession.awaitExpected()
      assertEquals(IdeBundle.message("open.url.in.browser.tooltip"), hint)
      // the editor adds the Go To Declaration shortcuts, and nothing else may differ
      assertTrue(editorLabel!!.startsWith(hint!!), "Expected '$editorLabel' to start with the Ctrl+hover hint '$hint'")
    }

    @Test
    fun `given a file target when the link resolves then it is located by its path within the server roots`() = timeoutRunBlocking {
      val targetFile = addTargetFile()
      val (_, serverSession) = openFileWithLink { documentLink(target = fileUri(targetFile)) }

      awaitLinkHighlighting()
      val presentation = presentation(resolveLinkSymbol())

      serverSession.awaitExpected()
      assertEquals(targetFile.name, presentation.presentableText)
      assertEquals(TARGET_FILE_NAME, presentation.locationText, "Expected the path relative to the server root")
    }

    @Test
    fun `given a target outside the server roots when the link resolves then it is located by its full path`() = timeoutRunBlocking {
      val (virtualFile, serverSession) = openFileWithLink { file -> documentLink(target = fileUri(file.parent.parent)) }
      val outsideRoots = virtualFile.parent.parent

      awaitLinkHighlighting()
      val presentation = presentation(resolveLinkSymbol())

      serverSession.awaitExpected()
      assertEquals(outsideRoots.presentableUrl, presentation.locationText)
    }

    @Test
    fun `given no link under the pointer then there is no hint`() = timeoutRunBlocking {
      val (_, serverSession) = openFileWithLink { documentLink(target = URL) }

      awaitLinkHighlighting()
      val hint = readAction {
        getCtrlMouseData(ACTION_GOTO_DECLARATION, codeInsightFixture.editor, codeInsightFixture.file, 0)?.hintText
      }

      serverSession.awaitExpected()
      assertNull(hint, "Expected no hint outside the link range")
    }
  }
}
