// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.tests.block

import com.intellij.openapi.Disposable
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.options.advanced.AdvancedSettings
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.platform.eel.path.EelPath
import com.intellij.platform.testFramework.junit5.eel.params.api.EelHolder
import com.intellij.terminal.completion.spec.ShellCommandExecutor
import com.intellij.terminal.completion.spec.ShellCommandResult
import com.intellij.terminal.completion.spec.ShellCommandSpec
import com.intellij.terminal.tests.block.testApps.MoveCursorToLineEndAndPrint
import com.intellij.terminal.tests.block.testApps.SimpleTextRepeater
import com.intellij.terminal.tests.block.util.CommandResult
import com.intellij.terminal.tests.block.util.TerminalSessionTestUtil
import com.intellij.terminal.tests.block.util.TerminalSessionTestUtil.assertCommandResult
import com.intellij.terminal.tests.block.util.TerminalSessionTestUtil.getCommandResultFuture
import com.intellij.terminal.tests.block.util.TerminalSessionTestUtil.sendCommandToExecuteWithoutAddingToHistory
import com.intellij.terminal.tests.block.util.TerminalSessionTestUtil.sendCommandlineToExecuteWithoutAddingToHistory
import com.intellij.terminal.tests.eel.TerminalTestApplicationWithEel
import com.intellij.terminal.tests.eel.util.envVariablesWithoutMountedWindowsPath
import com.intellij.terminal.tests.eel.util.withShellPath
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.jediterm.core.util.TermSize
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.plugins.terminal.block.completion.TerminalCompletionUtil.toShellName
import org.jetbrains.plugins.terminal.block.completion.spec.EEL_DESCRIPTOR_KEY
import org.jetbrains.plugins.terminal.block.completion.spec.PROJECT_KEY
import org.jetbrains.plugins.terminal.block.completion.spec.ShellCommandSpecsProvider
import org.jetbrains.plugins.terminal.block.completion.spec.ShellDataGenerators.availableCommandsGenerator
import org.jetbrains.plugins.terminal.block.completion.spec.impl.ShellCachingGeneratorCommandsRunner
import org.jetbrains.plugins.terminal.block.completion.spec.impl.ShellDataGeneratorsExecutorImpl
import org.jetbrains.plugins.terminal.block.completion.spec.impl.ShellRuntimeContextImpl
import org.jetbrains.plugins.terminal.block.session.BlockTerminalSession
import org.jetbrains.plugins.terminal.block.session.ShellCommandSentListener
import org.jetbrains.plugins.terminal.util.ShellType
import org.junit.jupiter.api.Assumptions
import org.junit.jupiter.api.TestFactory
import org.junit.jupiter.params.ParameterizedClass
import java.util.UUID
import java.util.concurrent.CompletableFuture
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

@TerminalTestApplicationWithEel
@ParameterizedClass
internal class BlockTerminalTest(private val eelHolder: EelHolder) {
  private val project: Project by projectFixture()

  @TestFactory
  fun `test echo output is read`() = withBlockShell { shellPath, disposable ->
    val session = startBlockTerminalSession(shellPath, disposable, TermSize(20, 10))
    val outputFuture: CompletableFuture<CommandResult> = getCommandResultFuture(session)
    session.sendCommandlineToExecuteWithoutAddingToHistory("echo qqq")
    assertCommandResult(0, "qqq\n", outputFuture)
  }

  @TestFactory
  fun `test read from history and screen buffers`() = withBlockShell { shellPath, disposable ->
    val termSize = TermSize(20, 10)
    val session = startBlockTerminalSession(shellPath, disposable, termSize)
    val outputFuture: CompletableFuture<CommandResult> = getCommandResultFuture(session)
    val items = listOf(SimpleTextRepeater.Item("Hello, World", false, true, termSize.rows * 3),
                       SimpleTextRepeater.Item("Done", false, true, 1))
    session.sendCommandToExecuteWithoutAddingToHistory(SimpleTextRepeater.Helper.generateCommand(items, eelHolder.eel.descriptor))
    assertCommandResult(0, SimpleTextRepeater.Helper.getExpectedOutput(items), outputFuture)
  }

  @TestFactory
  fun `test large output`() = withBlockShell { shellPath, disposable ->
    val items = listOf(SimpleTextRepeater.Item(UUID.randomUUID().toString(), false, true, 10_000),
                       SimpleTextRepeater.Item("Done", false, true, 1))
    setTerminalBufferMaxLines(items.sumOf { it.count }, disposable)
    val session = startBlockTerminalSession(shellPath, disposable, TermSize(200, 100))
    val outputFuture: CompletableFuture<CommandResult> = getCommandResultFuture(session)
    session.sendCommandToExecuteWithoutAddingToHistory(SimpleTextRepeater.Helper.generateCommand(items, eelHolder.eel.descriptor))
    assertCommandResult(0, SimpleTextRepeater.Helper.getExpectedOutput(items), outputFuture)
  }

  private val LOG = Logger.getInstance(BlockTerminalTest::class.java)

  @TestFactory
  fun `concurrent command and generator execution`() = withBlockShell { shellPath, disposable ->
    val session = startBlockTerminalSession(shellPath, disposable)
    // ShellType.FISH doesn't support generators yet
    Assumptions.assumeTrue(setOf(ShellType.ZSH, ShellType.BASH, ShellType.POWERSHELL).contains(session.shellIntegration.shellType))
    coroutineScope {
      for (stepId in 1..100) {
        val startTime = TimeSource.Monotonic.markNow()

        // At first, schedule the generator
        val generatorCommandSent = createCommandSentDeferred(session)
        // Create generator and context each time, because default implementations are caching
        val generatorsExecutor = ShellDataGeneratorsExecutorImpl(session)
        val commandExecutor = object : ShellCommandExecutor {
          override suspend fun runShellCommand(directory: String, command: String): ShellCommandResult {
            return session.commandExecutionManager.runGeneratorAsync(command).await()
          }
        }
        val context = ShellRuntimeContextImpl(
          currentDirectory = "",
          envVariables = emptyMap(),
          commandTokens = listOf(""),
          definedShellName = session.shellIntegration.shellType.toShellName(),
          generatorCommandsRunner = ShellCachingGeneratorCommandsRunner(commandExecutor),
        ).also {
          it.putUserData(PROJECT_KEY, project)
          it.putUserData(EEL_DESCRIPTOR_KEY, eelHolder.eel.descriptor)
        }
        val commandsListDeferred: Deferred<List<ShellCommandSpec>> = async(Dispatchers.Default) {
          generatorsExecutor.execute(context, availableCommandsGenerator()) ?: emptyList()
        }
        withTimeout(20.seconds) { generatorCommandSent.await() }
        delay((1..50).random().milliseconds) // wait a little to start the generator

        // Then schedule the user command
        val outputFuture: CompletableFuture<CommandResult> = getCommandResultFuture(session)
        session.sendCommandlineToExecuteWithoutAddingToHistory("echo foo")

        // Wait until the generator is finished
        val commands: List<ShellCommandSpec> = withTimeout(20.seconds) { commandsListDeferred.await() }
        assertThat(commands).isNotEmpty()

        // Wait until the user command is finished
        assertCommandResult(0, "foo\n", outputFuture)
        LOG.debug("#$stepId Done in ${startTime.elapsedNow().inWholeMilliseconds}ms")
      }
    }
  }

  @TestFactory
  fun `long output lines without line breaks`() = withBlockShell { shellPath, disposable ->
    val termSize = TermSize(20, 10)
    val session = startBlockTerminalSession(shellPath, disposable, termSize)
    val outputFuture: CompletableFuture<CommandResult> = getCommandResultFuture(session)
    val items = listOf(SimpleTextRepeater.Item("_", true, false, termSize.columns),
                       /* finish with a new line to get rid of trailing '%' in zsh */
                       SimpleTextRepeater.Helper.newLine(session.shellIntegration))
    session.sendCommandToExecuteWithoutAddingToHistory(SimpleTextRepeater.Helper.generateCommand(items, eelHolder.eel.descriptor))
    assertCommandResult(0, SimpleTextRepeater.Helper.getExpectedOutput(items), outputFuture)
  }

  @TestFactory
  fun `mix of empty area and text #1`() = withBlockShell { shellPath, disposable ->
    val termSize = TermSize(10, 10)
    val session = startBlockTerminalSession(shellPath, disposable, termSize)
    val outputFuture: CompletableFuture<CommandResult> = getCommandResultFuture(session)
    val textsToPrint = listOf("foo")
    session.sendCommandToExecuteWithoutAddingToHistory(MoveCursorToLineEndAndPrint.Helper.generateCommand(textsToPrint, eelHolder.eel.descriptor))
    assertCommandResult(0, MoveCursorToLineEndAndPrint.Helper.getExpectedOutput(termSize, textsToPrint), outputFuture)
  }

  @TestFactory
  fun `mix of empty area and text #2`() = withBlockShell { shellPath, disposable ->
    val termSize = TermSize(10, 10)
    val session = startBlockTerminalSession(shellPath, disposable, termSize)
    val outputFuture: CompletableFuture<CommandResult> = getCommandResultFuture(session)
    val textsToPrint = listOf("foo", "a".repeat(termSize.columns + 1), "b")
    session.sendCommandToExecuteWithoutAddingToHistory(MoveCursorToLineEndAndPrint.Helper.generateCommand(textsToPrint, eelHolder.eel.descriptor))
    assertCommandResult(0, MoveCursorToLineEndAndPrint.Helper.getExpectedOutput(termSize, textsToPrint), outputFuture)
  }

  @TestFactory
  fun `mix of empty area and text #3`() = withBlockShell { shellPath, disposable ->
    val termSize = TermSize(15, 15)
    val session = startBlockTerminalSession(shellPath, disposable, termSize)
    val outputFuture: CompletableFuture<CommandResult> = getCommandResultFuture(session)
    val textsToPrint = (1..<termSize.columns).map {
      'a'.toString().repeat(it) + it.toString()
    }
    session.sendCommandToExecuteWithoutAddingToHistory(MoveCursorToLineEndAndPrint.Helper.generateCommand(textsToPrint, eelHolder.eel.descriptor))
    assertCommandResult(0, MoveCursorToLineEndAndPrint.Helper.getExpectedOutput(termSize, textsToPrint), outputFuture)
  }

  /**
   * Masks command spec providers so [availableCommandsGenerator] does not load unused command specs in these tests.
   */
  private fun withBlockShell(action: suspend (EelPath, Disposable) -> Unit) =
    withShellPath(eelHolder.eel, includeFish = false, timeout = 90.seconds) { shellPath, disposable ->
      ExtensionTestUtil.maskExtensions(ShellCommandSpecsProvider.EP_NAME, emptyList(), disposable)
      action(shellPath, disposable)
    }

  private fun createCommandSentDeferred(session: BlockTerminalSession): CompletableDeferred<Unit> {
    val generatorCommandSent = CompletableDeferred<Unit>()
    val generatorCommandSentDisposable = Disposer.newDisposable(session)
    session.commandExecutionManager.addListener(object : ShellCommandSentListener {
      override fun generatorCommandSent(generatorCommand: String) {
        generatorCommandSent.complete(Unit)
        Disposer.dispose(generatorCommandSentDisposable)
      }
    }, generatorCommandSentDisposable)
    return generatorCommandSent
  }

  private fun setTerminalBufferMaxLines(maxBufferLines: Int, parentDisposable: Disposable) {
    val terminalBufferMaxLinesCount = "terminal.buffer.max.lines.count"
    val prevValue = AdvancedSettings.getInt(terminalBufferMaxLinesCount)
    AdvancedSettings.setInt(terminalBufferMaxLinesCount, maxBufferLines)
    Disposer.register(parentDisposable) {
      AdvancedSettings.setInt(terminalBufferMaxLinesCount, prevValue)
    }
  }

  private suspend fun startBlockTerminalSession(
    shellPath: EelPath,
    parentDisposable: Disposable,
    termSize: TermSize = TermSize(80, 24),
  ): BlockTerminalSession =
    TerminalSessionTestUtil.startBlockTerminalSession(
      project,
      shellPath.toString(),
      parentDisposable,
      termSize,
      envVariables = eelHolder.envVariablesWithoutMountedWindowsPath(),
    )
}
