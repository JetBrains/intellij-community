// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.tests.reworked

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.util.Disposer
import com.intellij.platform.util.coroutines.childScope
import com.intellij.terminal.frontend.view.impl.TerminalBlocksDecorator
import com.intellij.terminal.frontend.view.impl.TerminalEditorFactory
import com.intellij.terminal.frontend.view.impl.TerminalOutputScrollingModelImpl
import com.intellij.terminal.tests.reworked.util.TerminalTestUtil.update
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.util.asDisposable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.plugins.terminal.JBTerminalSystemSettingsProvider
import org.jetbrains.plugins.terminal.block.BlockTerminalOptions
import org.jetbrains.plugins.terminal.block.reworked.TerminalSessionModelImpl
import org.jetbrains.plugins.terminal.block.ui.TerminalBlockLeftErrorRenderer
import org.jetbrains.plugins.terminal.view.TerminalOffset
import org.jetbrains.plugins.terminal.view.impl.MutableTerminalOutputModelImpl
import org.jetbrains.plugins.terminal.view.shellIntegration.impl.TerminalBlocksModelImpl
import org.junit.jupiter.api.Test

@TestApplication
internal class TerminalBlocksDecoratorTest {
  private val project get() = projectFixture.get()

  @TestDisposable
  private lateinit var testRootDisposable: Disposable

  @Test
  fun `decorations are created for initial blocks after decorator init (separators enabled)`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    doWithChildScopeAndCancel {
      setSeparatorsStateForTest(true)
      val fixture = createDecoratorWithInitialState(scope = this)
      // Decoration is created for a single initial block
      assertThat(fixture.decorator.decorations).hasSize(1)
    }
  }

  @Test
  fun `decorations are not created for initial blocks after decorator init (separators disabled)`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    doWithChildScopeAndCancel {
      setSeparatorsStateForTest(false)
      val fixture = createDecoratorWithInitialState(scope = this)
      // No decorations are created
      assertThat(fixture.decorator.decorations).isEmpty()
    }
  }

  @Test
  fun `finished block decoration ends on the last line of the block`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    doWithChildScopeAndCancel {
      setSeparatorsStateForTest(true)
      val fixture = createDecoratorWithInitialState(scope = this)
      fixture.outputModel.update(0, "junk\n$ jjj\nerror\n\n\n")

      // The next prompt starts at the start of the line after the command output.
      fixture.runFailedCommandBlock(startOffset = 5, nextPromptOffset = 17)

      // Offset 16 is the line break after "error".
      fixture.assertFinishedBlockDecorationEndsAt(16)
    }
  }

  @Test
  fun `finished block decoration ends on the last line of the block if the next prompt starts in the middle of the line`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    doWithChildScopeAndCancel {
      setSeparatorsStateForTest(true)
      val fixture = createDecoratorWithInitialState(scope = this)
      fixture.outputModel.update(0, "junk\n$ jjj\nerror\n(.venv) \n\n")

      // The shell printed the "(.venv) " prefix before it reported the prompt start,
      // so the next prompt starts in the middle of the line.
      fixture.runFailedCommandBlock(startOffset = 5, nextPromptOffset = 25)

      // Offset 16 is the line break after "error".
      fixture.assertFinishedBlockDecorationEndsAt(16)
    }
  }

  @Test
  fun `finished block decoration collapses to its start if the next prompt starts on the same line`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    doWithChildScopeAndCancel {
      setSeparatorsStateForTest(true)
      val fixture = createDecoratorWithInitialState(scope = this)
      fixture.outputModel.update(0, "junk\n$ > \n\n")

      // The block holds the single line "$ ", and the next prompt starts on that line, after "$ ".
      fixture.blocksModel.startNewBlock(TerminalOffset.of(5))
      fixture.blocksModel.updateActiveCommandBlock { block -> block.copy(exitCode = 1) }
      val finishedBlock = fixture.blocksModel.activeBlock
      fixture.blocksModel.startNewBlock(TerminalOffset.of(7))

      // There is no line break between the two blocks, so the decoration cannot end before the prompt line.
      // It collapses to the block start on that line instead of becoming an inverted range.
      val decoration = fixture.decorator.decorations.getValue(finishedBlock.id)
      assertThat(decoration.cornersHighlighter.startOffset).isEqualTo(5)
      assertThat(decoration.cornersHighlighter.endOffset).isEqualTo(5)
      assertThat(decoration.backgroundHighlighter.endOffset).isEqualTo(5)
      assertThat(decoration.bottomInlay!!.offset).isEqualTo(5)
    }
  }

  /**
   * Starts a block at [startOffset], marks its command as failed,
   * and starts the next block at [nextPromptOffset], so the first block becomes finished.
   */
  private fun DecoratorFixture.runFailedCommandBlock(startOffset: Long, nextPromptOffset: Long) {
    blocksModel.startNewBlock(TerminalOffset.of(startOffset))
    blocksModel.updateActiveCommandBlock { block ->
      block.copy(
        commandStartOffset = TerminalOffset.of(startOffset + 2),
        outputStartOffset = TerminalOffset.of(startOffset + 6),
        executedCommand = "jjj",
        exitCode = 1,
      )
    }
    blocksModel.startNewBlock(TerminalOffset.of(nextPromptOffset))
  }

  private fun DecoratorFixture.assertFinishedBlockDecorationEndsAt(expectedOffset: Int) {
    assertThat(blocksModel.blocks).hasSize(3)
    val finishedBlock = blocksModel.blocks[1]
    val decoration = decorator.decorations.getValue(finishedBlock.id)

    assertThat(decoration.cornersHighlighter.lineMarkerRenderer).isInstanceOf(TerminalBlockLeftErrorRenderer::class.java)
    assertThat(decoration.cornersHighlighter.endOffset).isEqualTo(expectedOffset)
    assertThat(decoration.backgroundHighlighter.endOffset).isEqualTo(expectedOffset)
    assertThat(decoration.bottomInlay!!.offset).isEqualTo(expectedOffset)
  }

  private fun createDecoratorWithInitialState(scope: CoroutineScope): DecoratorFixture {
    val editor = TerminalEditorFactory.createOutputEditor(project, JBTerminalSystemSettingsProvider(), scope)
    val outputModel = MutableTerminalOutputModelImpl(editor.document, maxOutputLength = 0)
    val sessionModel = TerminalSessionModelImpl()
    val blocksModel = TerminalBlocksModelImpl(outputModel, sessionModel, scope.asDisposable())
    val scrollingModel = TerminalOutputScrollingModelImpl(editor, outputModel, sessionModel, scope)
    val decorator = TerminalBlocksDecorator(editor, outputModel, blocksModel, scrollingModel, scope)
    return DecoratorFixture(editor, outputModel, blocksModel, decorator)
  }

  private suspend fun CoroutineScope.doWithChildScopeAndCancel(action: suspend CoroutineScope.() -> Unit) {
    val childScope = childScope("test")
    try {
      childScope.action()
    }
    finally {
      childScope.cancel()
    }
  }

  private fun setSeparatorsStateForTest(enabled: Boolean) {
    val options = BlockTerminalOptions.getInstance()
    val prevValue = options.showSeparatorsBetweenBlocks
    options.showSeparatorsBetweenBlocks = enabled
    Disposer.register(testRootDisposable) {
      options.showSeparatorsBetweenBlocks = prevValue
    }
  }

  private class DecoratorFixture(
    val editor: EditorEx,
    val outputModel: MutableTerminalOutputModelImpl,
    val blocksModel: TerminalBlocksModelImpl,
    val decorator: TerminalBlocksDecorator,
  )

  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }
}
