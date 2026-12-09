// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.tests.block

import com.intellij.execution.filters.ConsoleFilterProvider
import com.intellij.execution.filters.Filter
import com.intellij.execution.filters.Filter.ResultItem
import com.intellij.execution.filters.HyperlinkInfo
import com.intellij.execution.impl.EditorHyperlinkSupport
import com.intellij.idea.TestFor
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.editor.Document
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.TextRange
import com.intellij.platform.eel.EelPlatform
import com.intellij.platform.eel.path.EelPath
import com.intellij.platform.eel.provider.getEelDescriptor
import com.intellij.platform.testFramework.junit5.eel.params.api.EelHolder
import com.intellij.terminal.TerminalTitle
import com.intellij.terminal.tests.block.testApps.SimpleTextRepeater
import com.intellij.terminal.tests.block.util.TerminalSessionTestUtil
import com.intellij.terminal.tests.block.util.TerminalSessionTestUtil.toCommandLine
import com.intellij.terminal.tests.eel.TerminalTestApplicationWithEel
import com.intellij.terminal.tests.eel.util.withShellPath
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.jediterm.core.util.TermSize
import com.jediterm.terminal.TerminalCustomCommandListener
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.plugins.terminal.JBTerminalSystemSettingsProvider
import org.jetbrains.plugins.terminal.block.BlockTerminalView
import org.jetbrains.plugins.terminal.block.output.CommandBlock
import org.jetbrains.plugins.terminal.block.output.TerminalOutputModel
import org.jetbrains.plugins.terminal.block.output.TerminalOutputModelListener
import org.jetbrains.plugins.terminal.block.output.withCommand
import org.jetbrains.plugins.terminal.block.output.withOutput
import org.jetbrains.plugins.terminal.block.prompt.ShellEditorBufferReportShellCommandListener
import org.jetbrains.plugins.terminal.block.session.BlockTerminalSession
import org.jetbrains.plugins.terminal.block.session.KeyBinding
import org.jetbrains.plugins.terminal.util.ShellType
import org.junit.jupiter.api.Assumptions
import org.junit.jupiter.api.TestFactory
import org.junit.jupiter.api.fail
import org.junit.jupiter.params.ParameterizedClass
import org.opentest4j.AssertionFailedError
import java.util.Objects
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit.MILLISECONDS
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger
import java.util.function.BiPredicate
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

@TerminalTestApplicationWithEel
@ParameterizedClass
internal class BlockTerminalCommandExecutionTest(private val eelHolder: EelHolder) {
  private val project: Project by projectFixture()

  @TestFactory
  fun `commands are executed in order`() = withPosixBlockShell { shellPath, disposable ->
    assertThat(project.getEelDescriptor()).isEqualTo(eelHolder.eel.descriptor)
    withSessionAndView(shellPath, disposable) { session, view ->
      val count = 50
      val expected = (1..count).map {
        val message = "Hello, World $it"
        CommandResult(listOf("echo", message).toCommandLine(session), message)
      }
      expected.forEach {
        session.commandExecutionManager.sendCommandToExecute(it.command)
      }
      awaitBlocksFinalized(view.outputView.controller.outputModel, count, 60.seconds)
      val actual = withContext(Dispatchers.EDT) {
        view.outputView.controller.outputModel.collectCommandResults()
      }
      assertThat(actual).isEqualTo(expected)
    }
  }

  @TestFor(issues = ["IJPL-156363"])
  @TestFactory
  fun `multiline commands with bracketed mode`() = withPosixBlockShell { shellPath, disposable ->
    val shellEvents = CopyOnWriteArrayList<String?>()
    withSessionAndView(
      shellPath,
      disposable,
      terminalCustomCommandListener = { shellEvents.add(it.getOrNull(0)) },
    ) { session, view ->
      awaitLineEditorReadsInput(session, shellEvents)
      Assumptions.assumeTrue(session.model.isBracketedPasteMode)
      val expected = listOf(
        CommandResult("echo 1\necho 2", "1\n2"),
      )
      expected.forEach {
        session.commandExecutionManager.sendCommandToExecute(it.command)
      }
      awaitBlocksFinalized(view.outputView.controller.outputModel, expected.size)
      val actual = withContext(Dispatchers.EDT) {
        view.outputView.controller.outputModel.collectCommandResults()
      }
      assertThat(actual).isEqualTo(expected)
    }
  }

  @TestFor(issues = ["IJPL-156274"])
  @TestFactory
  fun `multiline commands without bracketed mode`() = withPosixBlockShell { shellPath, disposable ->
    val shellEvents = CopyOnWriteArrayList<String?>()
    withSessionAndView(
      shellPath,
      disposable,
      terminalCustomCommandListener = { shellEvents.add(it.getOrNull(0)) },
    ) { session, view ->
      awaitLineEditorReadsInput(session, shellEvents)
      Assumptions.assumeFalse(session.model.isBracketedPasteMode)
      session.commandExecutionManager.sendCommandToExecute("echo 1\necho 2")
      val expected = listOf(
        // The first block is created when the command is sent to execute.
        CommandResult("echo 1\necho 2", "1"),
        // The second block is created by command_started event.
        CommandResult("echo 2", "2"),
      )
      awaitBlocksFinalized(view.outputView.controller.outputModel, expected.size)
      val actual = withContext(Dispatchers.EDT) {
        view.outputView.controller.outputModel.collectCommandResults()
      }
      assertListEquals(expected, actual) { a, b ->
        Objects.equals(a.command, b.command) && Objects.equals(a.output.trim(), b.output.trim())
      }
    }
  }

  @TestFactory
  fun `shell integration sends correct events`() = withPosixBlockShell { shellPath, disposable ->
    val actual = CopyOnWriteArrayList<String?>()
    val session = startBlockTerminalSession(shellPath, disposable, disableSavingHistory = false) {
      val eventName = it.getOrNull(0)
      actual.add(eventName)
    }

    session.commandExecutionManager.sendCommandToExecute("echo 1")
    session.commandExecutionManager.sendCommandToExecute("echo 2")
    session.commandExecutionManager.sendCommandToExecute("exit")

    session.terminalStarterFuture.get()!!.ttyConnector.waitFor()
    // The emulator thread can still read the last events after the shell exits.
    val deadline = System.nanoTime() + 10.seconds.inWholeNanoseconds
    while (actual.count { it == "command_started" } < 3 && System.nanoTime() < deadline) {
      Thread.sleep(10)
    }

    val expected = listOf(
      "command_history",
      "initialized",
      "prompt_state_updated",
      "command_started",
      "command_finished",
      "prompt_state_updated",
      "command_started",
      "command_finished",
      "prompt_state_updated",
      "command_started",
    )
    assertListEquals(expected, actual.toList(), ignoreUnexpectedEntriesOf = listOf("prompt_shown"))
  }

  @TestFor(issues = ["IJPL-101408", "IJPL-165429"], classes = [ShellEditorBufferReportShellCommandListener::class])
  @TestFactory
  fun `shell shell editor buffer reporting`() = withPosixBlockShell { shellPath, disposable ->
    val session = startBlockTerminalSession(shellPath, disposable, disableSavingHistory = false)
    Assumptions.assumeTrue(session.shellIntegration.shellType in listOf(ShellType.ZSH, ShellType.BASH))

    // Disable kernel ICANON VKILL (^U) so Ctrl+U queued after Esc+o does not erase unread input before Readline starts.
    val setupFinished = TerminalSessionTestUtil.getCommandResultFuture(session)
    session.commandExecutionManager.sendCommandToExecute("stty kill undef")
    assertThat(setupFinished.get(10_000, MILLISECONDS).exitCode).isZero()

    val completableFuture = CompletableFuture<String>()
    ShellEditorBufferReportShellCommandListener(session) { buffer ->
      completableFuture.complete(buffer)
    }.also { session.commandManager.addListener(it, session) }

    session.terminalOutputStream.sendString("echo 1\nfoo", true)
    try {
      val buffer = completableFuture.get(10000, MILLISECONDS)
      assertThat(buffer).isNotNull()
    }
    catch (e: Exception) {
      fail("Buffer was not reported", e)
    }
  }

  /**
   * Bash runs `precmd` with the tty in canonical mode, and readline starts after it.
   * A report request in that time gets lost: the request ends with the tty kill character, which erases the request.
   * The added `precmd` function sleeps after the `prompt_state_updated` event, so the case does not depend on timing.
   */
  @TestFor(issues = ["IJPL-263920"], classes = [ShellEditorBufferReportShellCommandListener::class])
  @TestFactory
  fun `bash reports the shell editor buffer after a slow precmd`() = withPosixBlockShell { shellPath, disposable ->
    val session = startBlockTerminalSession(shellPath, disposable)
    Assumptions.assumeTrue(session.shellIntegration.shellType == ShellType.BASH)
    val setUpResult = TerminalSessionTestUtil.getCommandResultFuture(session)
    session.commandExecutionManager.sendCommandToExecute("__slow_precmd() { sleep 1; }; precmd_functions+=(__slow_precmd)")
    TerminalSessionTestUtil.assertCommandResult(0, "", setUpResult)

    val reported = CompletableFuture<String>()
    session.commandManager.addListener(ShellEditorBufferReportShellCommandListener(session) { reported.complete(it) }, disposable)
    session.terminalOutputStream.sendString("echo 1\nfoo", true)

    try {
      reported.get(10_000, MILLISECONDS)
    }
    catch (e: TimeoutException) {
      fail("Buffer was not reported", e)
    }
  }

  @TestFactory
  fun `basic hyperlinks are found`() = withPosixBlockShell { shellPath, disposable ->
    ExtensionTestUtil.maskExtensions<ConsoleFilterProvider>(
      ConsoleFilterProvider.FILTER_PROVIDERS,
      listOf(ConsoleFilterProvider { arrayOf(MyHyperlinkFilter("foo")) }),
      disposable,
    )

    withSessionAndView(shellPath, disposable) { session, view ->
      val fooItem = SimpleTextRepeater.Item("foo", true, true, 5)
      val commandLine = SimpleTextRepeater.Helper.generateCommand(listOf(fooItem), eelHolder.eel.descriptor).toCommandLine(session)

      withContext(Dispatchers.EDT) {
        view.sendCommandToExecute(commandLine)
      }
      val outputModel = view.outputView.controller.outputModel
      awaitBlocksFinalized(outputModel, 1)
      val expected = listOf(CommandResult(commandLine, SimpleTextRepeater.Helper.getExpectedOutput(listOf(fooItem)).trimEnd()))
      val (actual, linksCount) = withContext(Dispatchers.EDT) {
        val results = outputModel.collectCommandResults()
        val hyperlinkSupport = EditorHyperlinkSupport.get(outputModel.editor)
        hyperlinkSupport.waitForPendingFilters(10_000)
        val links = hyperlinkSupport.getAllHyperlinks(0, outputModel.editor.document.textLength)
        results to links.size
      }
      assertThat(actual).isEqualTo(expected)
      assertThat(linksCount).isEqualTo(fooItem.count)
    }
  }

  @TestFactory
  fun `command with empty output`() = withPosixBlockShell { shellPath, disposable ->
    withSessionAndView(shellPath, disposable) { session, view ->
      val commandLine = listOf("cd", ".").toCommandLine(session)

      withContext(Dispatchers.EDT) {
        view.sendCommandToExecute(commandLine)
      }
      val outputModel = view.outputView.controller.outputModel
      awaitBlocksFinalized(outputModel, 1)
      val expected = listOf(CommandResult(commandLine, ""))
      val actual = withContext(Dispatchers.EDT) {
        outputModel.collectCommandResults()
      }
      assertThat(actual).isEqualTo(expected)
    }
  }

  private fun withPosixBlockShell(action: suspend (EelPath, Disposable) -> Unit) =
    withShellPath(eelHolder.eel, includeFish = false, timeout = 90.seconds) { shellPath, disposable ->
      when (eelHolder.eel.platform) {
        is EelPlatform.Posix -> Unit
        is EelPlatform.Windows -> Assumptions.abort("Block terminal command execution tests require a POSIX target environment")
      }
      action(shellPath, disposable)
    }

  private suspend fun withSessionAndView(
    shellPath: EelPath,
    sessionDisposable: Disposable,
    terminalCustomCommandListener: TerminalCustomCommandListener = TerminalCustomCommandListener { },
    block: suspend (BlockTerminalSession, BlockTerminalView) -> Unit,
  ) {
    val session = startBlockTerminalSession(shellPath, sessionDisposable, terminalCustomCommandListener = terminalCustomCommandListener)
    val viewDisposable = Disposer.newDisposable()
    try {
      val (view, firstBlockDeferred) = withContext(Dispatchers.EDT) {
        val createdView = BlockTerminalView(project, session, JBTerminalSystemSettingsProvider(), TerminalTitle())
        Disposer.register(viewDisposable, createdView)
        val deferred = CompletableDeferred<Unit>()
        createdView.outputView.controller.outputModel.addListener(object : TerminalOutputModelListener {
          override fun blockFinalized(block: CommandBlock) {
            deferred.complete(Unit)
          }

          override fun blockRemoved(block: CommandBlock) {
            deferred.complete(Unit)
          }
        })
        createdView.outputView.controller.finishCommandBlock(0) // emulate `initialized` event consumed in `startBlockTerminalSession()`
        createdView to deferred
      }
      withTimeout(5.seconds) {
        firstBlockDeferred.await()
      }
      block(session, view)
    }
    finally {
      withContext(Dispatchers.EDT) {
        Disposer.dispose(viewDisposable)
      }
    }
  }

  /**
   * Waits until the line editor of the shell reads input. [shellEvents] holds the names of the shell events since the session start.
   * The line editor turns the bracketed paste mode on before it reads input.
   * So after this wait, [org.jetbrains.plugins.terminal.block.session.TerminalModel.isBracketedPasteMode] holds the mode of the prompt.
   *
   * Readline prints the prompt after it starts, and the Bash prompt holds the `prompt_shown` event.
   * Zsh has no such event, so the test asks the Zsh line editor for its buffer.
   * The Bash buffer report cannot replace `prompt_shown`: the tty discards the request if it comes before readline starts.
   * Other shells do not wait.
   */
  private suspend fun awaitLineEditorReadsInput(
    session: BlockTerminalSession,
    shellEvents: List<String?>,
    duration: Duration = 10.seconds,
  ) {
    val expectedEvent = when (session.shellIntegration.shellType) {
      ShellType.BASH -> "prompt_shown"
      ShellType.ZSH -> {
        // The key binding of the shell integration, see ShellEditorBufferReportShellCommandListener.
        session.commandExecutionManager.sendKeyBinding(KeyBinding("\u001bo".toByteArray(Charsets.UTF_8)))
        "shell_editor_buffer_reported"
      }
      else -> return
    }
    try {
      withTimeout(duration) {
        while (expectedEvent !in shellEvents) {
          delay(10)
        }
      }
    }
    catch (e: TimeoutCancellationException) {
      fail("Timed out waiting for the `$expectedEvent` event; the shell sent: $shellEvents", e)
    }
  }

  private suspend fun awaitBlocksFinalized(outputModel: TerminalOutputModel, commandBlocks: Int, duration: Duration = 20.seconds) {
    val finishedCount = AtomicInteger(0)
    val done = CompletableDeferred<Unit>()
    withContext(Dispatchers.EDT) {
      val alreadyFinalized = outputModel.blocks.count { it.isFinalized && it.withCommand }
      finishedCount.set(alreadyFinalized)
      if (alreadyFinalized >= commandBlocks) {
        done.complete(Unit)
      }
      else {
        outputModel.addListener(object : TerminalOutputModelListener {
          override fun blockFinalized(block: CommandBlock) {
            if (block.withCommand && finishedCount.incrementAndGet() >= commandBlocks) {
              done.complete(Unit)
            }
          }
        })
      }
    }
    try {
      withTimeout(duration) {
        done.await()
      }
    }
    catch (e: Exception) {
      fail("Timed out waiting for command blocks: finished: ${finishedCount.get()}, expected: $commandBlocks", e)
    }
  }

  private fun startBlockTerminalSession(
    shellPath: EelPath,
    parentDisposable: Disposable,
    termSize: TermSize = TermSize(80, 24),
    disableSavingHistory: Boolean = true,
    terminalCustomCommandListener: TerminalCustomCommandListener = TerminalCustomCommandListener { },
  ): BlockTerminalSession = TerminalSessionTestUtil.startBlockTerminalSession(
    project,
    shellPath.toString(),
    parentDisposable,
    termSize,
    disableSavingHistory,
    terminalCustomCommandListener = terminalCustomCommandListener,
  )

  companion object {
    fun <T> assertListEquals(
      expected: List<T>,
      actual: List<T>,
      equals: BiPredicate<T, T> = BiPredicate { a, b -> Objects.equals(a, b) },
    ) {
      if (expected.size != actual.size) failNotEquals(expected, actual)
      if (expected.zip(actual).any { !equals.test(it.first, it.second) }) failNotEquals(expected, actual)
    }
  }
}

private data class CommandResult(val command: String, val output: String)

private fun TerminalOutputModel.collectCommandResults(): List<CommandResult> {
  return blocks.withIndex().mapNotNull { (ind, block) ->
    check(block.isFinalized)
    val command = block.command
    if (ind == 0 && command == null) {
      null // skip the initial block
    }
    else {
      CommandResult(command!!, editor.document.getCommandBlockOutput(block))
    }
  }
}

internal fun Document.getCommandBlockOutput(block: CommandBlock): String {
  return if (block.withOutput) getText(TextRange(block.outputStartOffset, block.endOffset)) else ""
}

private open class MyHyperlinkFilter(val linkText: String) : Filter, DumbAware {

  override fun applyFilter(line: String, entireLength: Int): Filter.Result? {
    val startInd = line.indexOf(linkText)
    if (startInd == -1) return null
    Thread.sleep(5) // emulate time-consuming hyperlink filter
    val startOffset = entireLength - line.length + startInd
    val endOffset = startOffset + linkText.length
    return Filter.Result(listOf(ResultItem(startOffset, endOffset, NopHyperlinkInfo)))
  }

  private object NopHyperlinkInfo : HyperlinkInfo {
    override fun navigate(project: Project) {}
  }
}

/**
 * Compares [expected] and [actual] while ignoring optional occurrences of [ignoreUnexpectedEntriesOf].
 */
private fun assertListEquals(expected: List<String?>, actual: List<String?>, ignoreUnexpectedEntriesOf: Collection<String>) {
  var actualIndex = 0
  var expectedIndex = 0
  while (actualIndex < actual.size && expectedIndex < expected.size) {
    if (expected[expectedIndex] == actual[actualIndex]) {
      expectedIndex++
      actualIndex++
    }
    else if (actual[actualIndex] in ignoreUnexpectedEntriesOf) {
      actualIndex++
    }
    else {
      failNotEquals(expected, actual)
    }
  }
  while (actualIndex < actual.size && actual[actualIndex] in ignoreUnexpectedEntriesOf) {
    actualIndex++
  }
  if (actualIndex < actual.size || expectedIndex < expected.size) {
    failNotEquals(expected, actual)
  }
}

/** Fails with the message of the JUnit 3 `TestCase.failNotEquals`. */
private fun failNotEquals(expected: Any?, actual: Any?): Nothing {
  throw AssertionFailedError("expected:<$expected> but was:<$actual>", expected, actual)
}
