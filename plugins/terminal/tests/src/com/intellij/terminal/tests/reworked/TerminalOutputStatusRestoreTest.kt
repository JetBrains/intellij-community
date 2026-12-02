package com.intellij.terminal.tests.reworked

import com.intellij.openapi.Disposable
import com.intellij.platform.eel.provider.LocalEelDescriptor
import com.intellij.terminal.tests.reworked.util.TerminalTestUtil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.util.cancelOnDispose
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.job
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.plugins.terminal.block.reworked.TerminalSessionModelImpl
import org.jetbrains.plugins.terminal.session.ShellName
import org.jetbrains.plugins.terminal.session.impl.TerminalBlocksModelState
import org.jetbrains.plugins.terminal.view.TerminalOffset
import org.jetbrains.plugins.terminal.view.shellIntegration.TerminalBlockIdImpl
import org.jetbrains.plugins.terminal.view.shellIntegration.TerminalCommandBlock
import org.jetbrains.plugins.terminal.view.shellIntegration.TerminalOutputStatus
import org.jetbrains.plugins.terminal.view.shellIntegration.impl.TerminalCommandBlockImpl
import org.jetbrains.plugins.terminal.view.shellIntegration.impl.TerminalShellIntegrationImpl
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@TestApplication
internal class TerminalOutputStatusRestoreTest {
  @TestDisposable
  private lateinit var testDisposable: Disposable

  private lateinit var coroutineScope: CoroutineScope

  @BeforeEach
  fun setUp() {
    coroutineScope = CoroutineScope(SupervisorJob()).apply {
      coroutineContext.job.cancelOnDispose(testDisposable)
    }
  }

  @Test
  fun `check WaitingForPrompt status is restored for block without command start offset`() {
    val block = TerminalCommandBlockImpl(
      id = TerminalBlockIdImpl(0),
      startOffset = TerminalOffset.ZERO,
      endOffset = TerminalOffset.ZERO,
      commandStartOffset = null,
      outputStartOffset = null,
      workingDirectory = null,
      executedCommand = null,
      exitCode = null
    )
    doTest(block, expectedStatus = TerminalOutputStatus.WaitingForPrompt)
  }

  @Test
  fun `check TypingCommand status is restored for block with command start offset, but no output start offset`() {
    val block = TerminalCommandBlockImpl(
      id = TerminalBlockIdImpl(0),
      startOffset = TerminalOffset.ZERO,
      endOffset = TerminalOffset.ZERO,
      commandStartOffset = TerminalOffset.ZERO,
      outputStartOffset = null,
      workingDirectory = null,
      executedCommand = null,
      exitCode = null
    )
    doTest(block, expectedStatus = TerminalOutputStatus.TypingCommand)
  }

  @Test
  fun `check ExecutingCommand status is restored for block with output start offset`() {
    val block = TerminalCommandBlockImpl(
      id = TerminalBlockIdImpl(0),
      startOffset = TerminalOffset.ZERO,
      endOffset = TerminalOffset.ZERO,
      commandStartOffset = TerminalOffset.ZERO,
      outputStartOffset = TerminalOffset.ZERO,
      workingDirectory = null,
      executedCommand = "foo",
      exitCode = null
    )
    doTest(block, expectedStatus = TerminalOutputStatus.ExecutingCommand)
  }

  @Test
  fun `check WaitingForPrompt status is restored in strange case of block with output start offset only`() {
    val block = TerminalCommandBlockImpl(
      id = TerminalBlockIdImpl(0),
      startOffset = TerminalOffset.ZERO,
      endOffset = TerminalOffset.ZERO,
      commandStartOffset = null,
      outputStartOffset = TerminalOffset.ZERO,
      workingDirectory = null,
      executedCommand = "foo",
      exitCode = null
    )
    doTest(block, expectedStatus = TerminalOutputStatus.WaitingForPrompt)
  }

  private fun doTest(block: TerminalCommandBlock, expectedStatus: TerminalOutputStatus) {
    val state = TerminalBlocksModelState(listOf(block), 1)
    val shellIntegration = createShellIntegration()
    shellIntegration.restoreFromState(state)

    assertThat(shellIntegration.outputStatus.value).isEqualTo(expectedStatus)
  }

  private fun createShellIntegration(): TerminalShellIntegrationImpl {
    val outputModel = TerminalTestUtil.createOutputModel()
    val sessionModel = TerminalSessionModelImpl()
    return TerminalShellIntegrationImpl(outputModel, sessionModel, coroutineScope, LocalEelDescriptor, ShellName.of("unknown"))
  }
}