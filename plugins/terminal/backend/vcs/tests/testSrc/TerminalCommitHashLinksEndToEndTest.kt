// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.backend.vcs

import com.intellij.openapi.application.EDT
import com.intellij.openapi.editor.markup.HighlighterLayer
import com.intellij.openapi.editor.markup.RangeHighlighter
import com.intellij.openapi.util.SystemInfo
import com.intellij.openapi.wm.RegisterToolWindowTask
import com.intellij.openapi.wm.ToolWindowId
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.terminal.tests.reworked.util.TerminalViewFixture
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.vcs.log.impl.HashImpl
import com.intellij.vcs.log.impl.VcsProjectLog
import com.intellij.vcs.log.ui.VcsLogUiEx
import com.intellij.vcs.log.impl.awaitContainsCommit
import git4idea.test.GitSingleRepoContext
import git4idea.test.git
import git4idea.test.gitSingleRepoContextFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.plugins.terminal.TerminalEmulatorType
import org.junit.jupiter.api.Test
import java.awt.event.InputEvent
import java.awt.event.MouseEvent
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * End-to-end coverage of the commit hash links: a real terminal view shows the output, the project is a Git
 * repository, and the VCS Log of the project is loaded. A hovered hash becomes a link, and a click on the link
 * selects the commit in the VCS Log.
 */
@TestApplication
internal class TerminalCommitHashLinksEndToEndTest {
  private val contextFixture = gitSingleRepoContextFixture()
  private val context: GitSingleRepoContext get() = contextFixture.get()

  @Test
  fun `a hovered full hash of the log is a link`() = doTest { fixture, fullHash ->
    fixture.connector.feed("commit $fullHash (HEAD -> master)")

    fixture.hover(fullHash)

    assertThat(fixture.awaitLinkTexts()).containsExactly(fullHash)
  }

  @Test
  fun `a hovered full hash that the log does not hold is not a link`() = doTest { fixture, fullHash ->
    val unknownHash = "ab12".repeat(10)
    val shortHash = fullHash.take(7)
    fixture.connector.feed("$unknownHash $shortHash")

    fixture.hover(shortHash)

    // The filter reads the whole line at once, so a link on the short hash shows that the unknown hash was checked.
    assertThat(fixture.awaitLinkTexts()).containsExactly(shortHash)
  }

  @Test
  fun `a hovered 64-digit word is not a link in a SHA-1 repository`() = doTest { fixture, fullHash ->
    val checksum = "ab12".repeat(16)
    val shortHash = fullHash.take(7)
    fixture.connector.feed("$checksum $shortHash")

    fixture.hover(shortHash)

    assertThat(fixture.awaitLinkTexts()).containsExactly(shortHash)
  }

  @Test
  fun `a click on a short hash selects the commit in the VCS Log`() = doTest { fixture, fullHash ->
    val shortHash = fullHash.take(7)
    fixture.connector.feed("$shortHash subject of the commit")
    fixture.hover(shortHash)
    assertThat(fixture.awaitLinkTexts()).containsExactly(shortHash)

    fixture.ctrlClick(shortHash)

    awaitSelectedCommitInLog(fullHash)
  }

  /**
   * Runs [test] in a Git repository with a loaded VCS Log and a registered VCS tool window, in a real terminal view of
   * 120 by 24 cells.
   */
  private fun doTest(test: suspend (fixture: TerminalViewFixture, fullHash: String) -> Unit) {
    timeoutRunBlocking(60.seconds, context = Dispatchers.EDT) {
      val fullHash = context.git("rev-parse HEAD").trim()
      val logManager = checkNotNull(VcsProjectLog.awaitLogIsReady(context.project)) { "The VCS Log is not available" }
      check(logManager.awaitContainsCommit(HashImpl.build(fullHash), context.repo.root)) { "The VCS Log does not hold $fullHash" }
      ToolWindowManager.getInstance(context.project).registerToolWindow(RegisterToolWindowTask(id = ToolWindowId.VCS))

      TerminalViewFixture(context.project, TerminalEmulatorType.JediTerm).use { fixture ->
        // Give the output editor a real pixel size, so the mouse events below hit the text.
        fixture.resize(columns = 120, rows = 24)
        test(fixture, fullHash)
      }
    }
  }

  private suspend fun awaitSelectedCommitInLog(fullHash: String) {
    while (true) {
      val logUis = VcsProjectLog.getInstance(context.project).logManager?.getLogUis().orEmpty().filterIsInstance<VcsLogUiEx>()
      val selected = logUis.flatMap { it.table.selection.commits }
      if (selected.any { it.hash.asString() == fullHash }) return
      delay(50.milliseconds)
    }
  }
}

/** Moves the mouse pointer over the middle of the first occurrence of [text] in the active editor. */
private suspend fun TerminalViewFixture.hover(text: String) {
  val offset = awaitOffsetOf(text) + text.length / 2
  dispatchMouseEvent(MouseEvent.MOUSE_MOVED, offset, modifiers = 0, clickCount = 0)
}

/** Clicks the first occurrence of [text] with the modifier that follows an invisible link at once. */
private suspend fun TerminalViewFixture.ctrlClick(text: String) {
  val offset = awaitOffsetOf(text) + text.length / 2
  val modifiers = if (SystemInfo.isMac) InputEvent.META_DOWN_MASK else InputEvent.CTRL_DOWN_MASK
  dispatchMouseEvent(MouseEvent.MOUSE_PRESSED, offset, modifiers, clickCount = 1)
  dispatchMouseEvent(MouseEvent.MOUSE_RELEASED, offset, modifiers, clickCount = 1)
}

private fun TerminalViewFixture.dispatchMouseEvent(id: Int, offset: Int, modifiers: Int, clickCount: Int) {
  val editor = activeEditor
  val point = editor.offsetToXY(offset)
  val component = editor.contentComponent
  val button = if (id == MouseEvent.MOUSE_MOVED) MouseEvent.NOBUTTON else MouseEvent.BUTTON1
  component.dispatchEvent(MouseEvent(component, id, System.currentTimeMillis(), modifiers, point.x, point.y, clickCount, false, button))
}

/** Waits until the active editor shows [text], and returns its offset. */
private suspend fun TerminalViewFixture.awaitOffsetOf(text: String): Int {
  while (true) {
    val offset = activeEditor.document.text.indexOf(text)
    if (offset >= 0) return offset
    delay(50.milliseconds)
  }
}

/** Waits until the active editor has at least one hyperlink, and returns the texts of all its hyperlinks in order. */
private suspend fun TerminalViewFixture.awaitLinkTexts(): List<String> {
  while (true) {
    val links = activeEditor.markupModel.allHighlighters
      .filter { it.isValid && it.layer == HighlighterLayer.HYPERLINK }
      .sortedBy(RangeHighlighter::getStartOffset)
    if (links.isNotEmpty()) return links.map { activeEditor.document.getText(it.textRange) }
    delay(50.milliseconds)
  }
}
