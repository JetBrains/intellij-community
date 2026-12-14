// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.tests.reworked.hyperlinks

import com.intellij.execution.filters.FileHyperlinkInfo
import com.intellij.execution.filters.HyperlinkInfo
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.project.Project
import com.intellij.terminal.frontend.view.hyperlinks.TerminalFileHyperlinkClickHandler
import com.intellij.testFramework.ExtensionTestUtil
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.updateAndGet
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.plugins.terminal.hyperlinks.TerminalHyperlinkId
import org.jetbrains.plugins.terminal.hyperlinks.session.TerminalHyperlinksSessionId
import org.junit.jupiter.api.Test

/** A click on a file hyperlink asks the registered [TerminalFileHyperlinkClickHandler] before the backend. */
internal class TerminalFileHyperlinkClickHandlerTest : TerminalHyperlinksProcessingTestBase() {
  /** The handler opens the first click, so the backend follows only the second one. */
  @Test
  fun `a handler opens a file hyperlink in place of the terminal`(): Unit = withFixture {
    val handler = registerHandler(opens = 1)
    filter.hyperlinkInfoFactory = { hyperlinkInfo -> FileHyperlink(hyperlinkInfo) }
    updateModel(0L, """
      0: line0 link0
      1: line1 link1
    """.trimIndent())
    awaitEventProcessing()

    dispatchClick(at(0, "link0"))
    handler.asked.first { it == 1 }
    click(at(1, "link1"))

    assertClickedLinks("link1")
    assertThat(handler.asked.value).isEqualTo(2)
  }

  @Test
  fun `a hyperlink that names no file is not offered to a handler`(): Unit = withFixture {
    val handler = registerHandler(opens = 1)
    updateModel(0L, "0: line0 link0")

    assertClicks(at(0, "link0"))

    assertThat(handler.asked.value).isEqualTo(0)
  }

  private fun registerHandler(opens: Int): CountingHandler {
    val handler = CountingHandler(opens)
    ExtensionTestUtil.maskExtensions(TerminalFileHyperlinkClickHandler.EP_NAME, listOf(handler), testRootDisposable)
    return handler
  }
}

/** Opens the first [opens] hyperlinks it is asked for, and declines the later ones. [asked] counts the requests. */
private class CountingHandler(private val opens: Int) : TerminalFileHyperlinkClickHandler {
  val asked: MutableStateFlow<Int> = MutableStateFlow(0)

  override suspend fun openFileHyperlink(editor: Editor, sessionId: TerminalHyperlinksSessionId, hyperlinkId: TerminalHyperlinkId): Boolean {
    return asked.updateAndGet { it + 1 } <= opens
  }
}

/** Makes the hyperlink of the test filter a file hyperlink. The backend follows it as [delegate]. */
private class FileHyperlink(private val delegate: HyperlinkInfo) : FileHyperlinkInfo {
  override fun getDescriptor(): OpenFileDescriptor? = null

  override fun navigate(project: Project) {
    delegate.navigate(project)
  }
}
