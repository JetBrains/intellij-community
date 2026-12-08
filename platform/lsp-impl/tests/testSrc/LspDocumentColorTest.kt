package com.intellij.platform.lsp

import com.intellij.codeInsight.hints.InlayDumpUtil
import com.intellij.codeInsight.hints.presentation.PresentationRenderer
import com.intellij.openapi.application.EDT
import com.intellij.openapi.command.writeCommandAction
import com.intellij.openapi.editor.Inlay
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.lsp.api.customization.LspCustomization
import com.intellij.platform.lsp.api.customization.LspDocumentColorCustomizer
import com.intellij.platform.lsp.api.customization.LspDocumentColorSupport
import com.intellij.platform.lsp.common.FakeLspServerSession
import com.intellij.platform.lsp.common.fakeLspIntegrationFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightFixture
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.common.waitUntilAssertSucceeds
import com.intellij.testFramework.fixtures.impl.CodeInsightTestFixtureImpl
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.eclipse.lsp4j.Color
import org.eclipse.lsp4j.ColorInformation
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.jsonrpc.messages.Either
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test


@TestApplication
internal class LspDocumentColorTest {
  companion object {
    private val tempDirFixture = tempPathFixture()
    private val projectFixture = projectFixture(tempDirFixture, openAfterCreation = true)
    private val project by projectFixture

    @Suppress("unused")
    private val moduleFixture = projectFixture.moduleFixture(tempDirFixture, addPathToSourceRoot = true)

    private const val DECLINED_FILE_NAME: String = "documentColorsDeclined.txt"
  }

  private val codeInsightFixture by codeInsightFixture(projectFixture, tempDirFixture)

  private val fakeLspIntegration by projectFixture.fakeLspIntegrationFixture(
    lspCustomization = object : LspCustomization() {
      override val documentColorCustomizer: LspDocumentColorCustomizer = object : LspDocumentColorSupport() {
        override fun shouldAskServerForDocumentColors(file: VirtualFile): Boolean = file.name != DECLINED_FILE_NAME
      }
    },
    configureServerCapabilities = {
      colorProvider = Either.forLeft(true)
    },
  )

  @Nested
  inner class BasicDocumentColors {
    @Test
    fun `colors detected in document`(): Unit = timeoutRunBlocking {
      (codeInsightFixture as CodeInsightTestFixtureImpl).canChangeDocumentDuringHighlighting(true)

      val sourceText = "color: red"
      val (_, serverSession) = openFileWithColors(sourceText) {
        listOf(ColorInformation(Range(Position(0, 7), Position(0, 10)), Color(1.0, 0.0, 0.0, 1.0)))
      }

      launch(start = CoroutineStart.UNDISPATCHED) {
        checkInlaysRetrying(sourceText, "color: /*<# <image> #>*/red")
      }

      codeInsightFixture.doHighlighting()
      serverSession.awaitExpected()
    }

    @Test
    fun `multiple colors detected in document`(): Unit = timeoutRunBlocking {
      (codeInsightFixture as CodeInsightTestFixtureImpl).canChangeDocumentDuringHighlighting(true)

      val sourceText = "background: red; color: blue"
      val (_, serverSession) = openFileWithColors(sourceText) {
        listOf(
          ColorInformation(Range(Position(0, 12), Position(0, 15)), Color(1.0, 0.0, 0.0, 1.0)),
          ColorInformation(Range(Position(0, 24), Position(0, 28)), Color(0.0, 0.0, 1.0, 1.0)),
        )
      }

      launch(start = CoroutineStart.UNDISPATCHED) {
        checkInlaysRetrying(sourceText, "background: /*<# <image> #>*/red; color: /*<# <image> #>*/blue")
      }

      codeInsightFixture.doHighlighting()
      serverSession.awaitExpected()
    }

    @Test
    fun `colors show without a highlighting pass when the file opens before the server runs`(): Unit = timeoutRunBlocking {
      val sourceText = "color: red"
      val (_, serverSession) = openFileWithColors(sourceText) {
        listOf(ColorInformation(Range(Position(0, 7), Position(0, 10)), Color(1.0, 0.0, 0.0, 1.0)))
      }

      waitUntilAssertSucceeds(message = "Inlays don't match expected") {
        withContext(Dispatchers.EDT) {
          assertEquals("color: /*<# <image> #>*/red", dumpInlays(sourceText).trim())
        }
      }
      serverSession.awaitExpected()
    }
  }

  @Nested
  inner class ShouldAskServerForDocumentColorsFalse {
    @Suppress("AssertBetweenInconvertibleTypes") // Qodana bug
    @Test
    fun `no color inlays in a file that the customizer declines`(): Unit = timeoutRunBlocking {
      (codeInsightFixture as CodeInsightTestFixtureImpl).canChangeDocumentDuringHighlighting(true)

      val sourceText = "color: red"
      val virtualFile = codeInsightFixture.configureByText(DECLINED_FILE_NAME, sourceText).virtualFile
      val serverSession = fakeLspIntegration.serverSession(virtualFile)

      codeInsightFixture.doHighlighting()

      assertEquals(sourceText, withContext(Dispatchers.EDT) { dumpInlays(sourceText) }.trim())
      assertEquals(emptyList<Any>(), serverSession.receivedRequests(serverSession.DOCUMENT_COLOR))
    }
  }

  /**
   * Creates the test file, expects the first `textDocument/documentColor` request for it, then opens it.
   * The client may request the colors of the open files as soon as it starts, so the expectation is set up before the file opens.
   * The handler answers with [colors]. Returns once the server got `didOpen` for the file.
   */
  private suspend fun openFileWithColors(sourceText: String, colors: () -> List<ColorInformation>): Pair<VirtualFile, FakeLspServerSession> {
    val serverSession = fakeLspIntegration.unstartedServerSession()
    val virtualFile = codeInsightFixture.addFileToProject("test.txt", sourceText).virtualFile
    serverSession.expectRequest(serverSession.DOCUMENT_COLOR, { it.textDocument.uri == serverSession.fileUri(virtualFile) }) {
      colors()
    }
    codeInsightFixture.configureFromExistingVirtualFile(virtualFile)
    fakeLspIntegration.serverSession(virtualFile)
    return virtualFile to serverSession
  }

  private suspend fun checkInlaysRetrying(sourceText: String, expected: String) {
    waitUntilAssertSucceeds(message = "Inlays don't match expected") {
      codeInsightFixture.doHighlighting()
      assertEquals(expected.trim(), dumpInlays(sourceText).trim())
    }
  }

  @Test
  fun `unchanged color swatch reused across refresh, changed swatch recreated`(): Unit = timeoutRunBlocking {
    (codeInsightFixture as CodeInsightTestFixtureImpl).canChangeDocumentDuringHighlighting(true)

    val sourceText = "red blue"
    val (virtualFile, serverSession) = openFileWithColors(sourceText) {
      listOf(
        ColorInformation(Range(Position(0, 0), Position(0, 3)), Color(1.0, 0.0, 0.0, 1.0)),
        ColorInformation(Range(Position(0, 4), Position(0, 8)), Color(0.0, 0.0, 1.0, 1.0)),
      )
    }
    val fileUri = serverSession.fileUri(virtualFile)
    checkInlaysRetrying(sourceText, "/*<# <image> #>*/red /*<# <image> #>*/blue")

    val redSwatchBefore = colorSwatchAt(0)
    val blueSwatchBefore = colorSwatchAt(4)

    // Second response: the red swatch is identical, the blue swatch changes to green.
    serverSession.expectRequest(serverSession.DOCUMENT_COLOR, { it.textDocument.uri == fileUri }) {
      listOf(
        ColorInformation(Range(Position(0, 0), Position(0, 3)), Color(1.0, 0.0, 0.0, 1.0)),
        ColorInformation(Range(Position(0, 4), Position(0, 8)), Color(0.0, 1.0, 0.0, 1.0)),
      )
    }
    // Append at the end (does not shift the swatch offsets before it) to invalidate the cache so the pass re-requests.
    writeCommandAction(project, "") {
      codeInsightFixture.editor.document.insertString(sourceText.length, " x")
    }
    waitUntilAssertSucceeds(message = "Changed color swatch was not recreated") {
      codeInsightFixture.doHighlighting()
      assertNotSame(blueSwatchBefore, colorSwatchAt(4))
    }

    assertSame(redSwatchBefore, colorSwatchAt(0), "Unchanged color swatch must be reused, not recreated")

    serverSession.awaitExpected()
  }

  private fun dumpInlays(sourceText: String): String {
    return InlayDumpUtil.dumpInlays(
      sourceText,
      codeInsightFixture.editor,
      filter = null,
      renderer = { renderer: com.intellij.openapi.editor.EditorCustomElementRenderer, _: Inlay<*> -> renderer.toString() }
    )
  }

  private fun colorSwatchAt(offset: Int): Inlay<*> =
    codeInsightFixture.editor.inlayModel
      .getInlineElementsInRange(offset, offset, PresentationRenderer::class.java)
      .single()
}
