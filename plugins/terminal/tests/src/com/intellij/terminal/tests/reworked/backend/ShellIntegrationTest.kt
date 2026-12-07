// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.tests.reworked.backend

import com.google.common.base.Ascii
import com.intellij.openapi.Disposable
import com.intellij.openapi.project.Project
import com.intellij.platform.util.coroutines.childScope
import com.intellij.terminal.tests.reworked.util.TerminalSessionTestUtil
import com.intellij.terminal.tests.reworked.util.TerminalSessionTestUtil.ENTER_BYTES
import com.intellij.terminal.tests.reworked.util.TerminalSessionTestUtil.awaitOutputEvent
import com.intellij.terminal.tests.reworked.util.TerminalTestUtil
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.jediterm.core.util.TermSize
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.plugins.terminal.LocalTerminalCustomizer
import org.jetbrains.plugins.terminal.ShellStartupOptions
import org.jetbrains.plugins.terminal.session.ShellName
import org.jetbrains.plugins.terminal.session.impl.TerminalAliasesReceivedEvent
import org.jetbrains.plugins.terminal.session.impl.TerminalCommandFinishedEvent
import org.jetbrains.plugins.terminal.session.impl.TerminalCommandHistoryPathReceivedEvent
import org.jetbrains.plugins.terminal.session.impl.TerminalCommandStartedEvent
import org.jetbrains.plugins.terminal.session.impl.TerminalContentUpdatedEvent
import org.jetbrains.plugins.terminal.session.impl.TerminalInitialStateEvent
import org.jetbrains.plugins.terminal.session.impl.TerminalInputEvent
import org.jetbrains.plugins.terminal.session.impl.TerminalOutputEvent
import org.jetbrains.plugins.terminal.session.impl.TerminalPromptFinishedEvent
import org.jetbrains.plugins.terminal.session.impl.TerminalPromptStartedEvent
import org.jetbrains.plugins.terminal.session.impl.TerminalShellIntegrationEvent
import org.jetbrains.plugins.terminal.session.impl.TerminalWriteBytesEvent
import org.jetbrains.plugins.terminal.session.impl.dto.toState
import org.jetbrains.plugins.terminal.session.impl.dto.toStyleRange
import org.jetbrains.plugins.terminal.startup.MutableShellExecOptions
import org.jetbrains.plugins.terminal.startup.ShellExecOptionsCustomizer
import org.junit.jupiter.api.Assumptions
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedClass
import org.junit.jupiter.params.provider.MethodSource
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.name
import kotlin.io.path.nameWithoutExtension
import kotlin.io.path.writeText
import kotlin.reflect.KClass
import kotlin.time.Duration.Companion.seconds

@TestApplication
@ParameterizedClass(name = "{0}")
@MethodSource("shells")
internal class ShellIntegrationTest(private val shellPath: Path) {
  @TestDisposable
  private lateinit var testDisposable: Disposable

  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)

    @JvmStatic
    fun shells(): List<Path> {
      return TerminalSessionTestUtil.getShellPaths()
    }
  }

  @Test
  fun `shell integration send correct events on command invocation`(): Unit = timeoutRunBlocking(30.seconds) {
    val cwd = System.getProperty("user.home")
    val options = ShellStartupOptions.Builder().workingDirectory(cwd).build()
    val events = startSessionAndCollectOutputEvents(options, isLowLevelSession = true) { input ->
      input.send(TerminalWriteBytesEvent("pwd".toByteArray() + ENTER_BYTES))
    }

    val shellIntegrationEvents = events.filter { it is TerminalShellIntegrationEvent }
    val expectedEvents = listOf(
      TerminalCommandHistoryPathReceivedEvent::class,
      TerminalAliasesReceivedEvent::class,
      TerminalPromptStartedEvent::class,
      TerminalPromptFinishedEvent::class,
      TerminalCommandStartedEvent::class,
      TerminalCommandFinishedEvent::class,
      TerminalPromptStartedEvent::class,
      TerminalPromptFinishedEvent::class,
    )

    assertSameEvents(shellIntegrationEvents, expectedEvents, events)
  }

  @Test
  fun `shell integration should not send command finished event without command started event on Ctrl+C`(): Unit = timeoutRunBlocking(30.seconds) {
    val events = startSessionAndCollectOutputEvents(isLowLevelSession = true) { input ->
      input.send(TerminalWriteBytesEvent("abcdef".toByteArray()))
      delay(1000)
      input.send(TerminalWriteBytesEvent(CTRL_C_BYTES))
    }

    val shellIntegrationEvents = events.filter { it is TerminalShellIntegrationEvent }
    val expectedEvents = listOf(
      TerminalCommandHistoryPathReceivedEvent::class,
      TerminalAliasesReceivedEvent::class,
      TerminalPromptStartedEvent::class,
      TerminalPromptFinishedEvent::class,
      TerminalPromptStartedEvent::class,
      TerminalPromptFinishedEvent::class
    )

    assertSameEvents(shellIntegrationEvents, expectedEvents, events)
  }

  /**
   * This case is specific only for Zsh.
   * By default, in Zsh prompt is not redrawn after showing the completion results.
   * But it is redrawn if completion results occupy the whole screen.
   * It is the exact case we are testing there.
   */
  @Test
  fun `prompt events received after prompt is redrawn because of long completion output`(): Unit = timeoutRunBlocking(30.seconds) {
    Assumptions.assumeTrue(shellPath.toString().contains("zsh"))

    val options = ShellStartupOptions.Builder().initialTermSize(TermSize(80, 4)).build()
    val events = startSessionAndCollectOutputEvents(options, isLowLevelSession = true) { input ->
      input.send(TerminalWriteBytesEvent("g".toByteArray() + TAB_BYTES))
      // Shell can ask "do you wish to see all N possibilities? (y/n)"
      // Wait for this question and ask `y`
      delay(1000)
      input.send(TerminalWriteBytesEvent("y".toByteArray()))
    }

    val shellIntegrationEvents = events.filter { it is TerminalShellIntegrationEvent }
    val expectedEvents = listOf(
      TerminalCommandHistoryPathReceivedEvent::class,
      TerminalAliasesReceivedEvent::class,
      TerminalPromptStartedEvent::class,
      TerminalPromptFinishedEvent::class,
      TerminalPromptStartedEvent::class,
      TerminalPromptFinishedEvent::class
    )

    assertSameEvents(shellIntegrationEvents, expectedEvents, events)
  }

  /**
   * This case is specific only for Bash.
   * Be default, in Bash prompt is redrawn after showing of completion items.
   * So, we are testing this case here.
   */
  @Test
  fun `prompt events received after prompt is redrawn because of showing completion items`(): Unit = timeoutRunBlocking(30.seconds) {
    Assumptions.assumeTrue(shellPath.toString().contains("bash"))

    val bindCommand = "bind 'set show-all-if-ambiguous on'"
    val cwd = System.getProperty("user.home")

    val options = ShellStartupOptions.Builder()
      .initialTermSize(TermSize(80, 100))
      .workingDirectory(cwd)
      .build()
    val events = startSessionAndCollectOutputEvents(options, isLowLevelSession = true) { input ->
      // Configure the shell to show completion items on the first Tab key press.
      input.send(TerminalWriteBytesEvent(bindCommand.toByteArray() + ENTER_BYTES))
      delay(1000)
      input.send(TerminalWriteBytesEvent("gi".toByteArray() + TAB_BYTES))
    }

    val shellIntegrationEvents = events.filter { it is TerminalShellIntegrationEvent }
    val expectedEvents = listOf(
      TerminalCommandHistoryPathReceivedEvent::class,
      TerminalAliasesReceivedEvent::class,
      // Initialization
      TerminalPromptStartedEvent::class,
      TerminalPromptFinishedEvent::class,
      // Bind command execution
      TerminalCommandStartedEvent::class,
      TerminalCommandFinishedEvent::class,
      TerminalPromptStartedEvent::class,
      TerminalPromptFinishedEvent::class,
      // Prompt redraw after completion
      TerminalPromptStartedEvent::class,
      TerminalPromptFinishedEvent::class
    )

    assertSameEvents(shellIntegrationEvents, expectedEvents, events)
  }

  @Test
  fun `prompt events received after prompt is redrawn because of Ctrl+L`(): Unit = timeoutRunBlocking(30.seconds) {
    val events = startSessionAndCollectOutputEvents(isLowLevelSession = true) { input ->
      input.send(TerminalWriteBytesEvent("abcdef".toByteArray()))
      input.send(TerminalWriteBytesEvent(CTRL_L_BYTES))
    }

    val shellIntegrationEvents = events.filter { it is TerminalShellIntegrationEvent }
    val expectedEvents = listOf(
      TerminalCommandHistoryPathReceivedEvent::class,
      TerminalAliasesReceivedEvent::class,
      TerminalPromptStartedEvent::class,
      TerminalPromptFinishedEvent::class,
      TerminalPromptStartedEvent::class,
      TerminalPromptFinishedEvent::class
    )

    assertSameEvents(shellIntegrationEvents, expectedEvents, events)
  }

  @Test
  fun `non-zero exit code is received if command has failed`(): Unit = timeoutRunBlocking(30.seconds) {
    val events = startSessionAndCollectOutputEvents { input ->
      input.send(TerminalWriteBytesEvent("abracadabra".toByteArray() + ENTER_BYTES))
      delay(2000)
    }

    val commandFinishedEvent = events.find { it is TerminalCommandFinishedEvent }
    assertThat(commandFinishedEvent)
      .overridingErrorMessage { "Failed to find command finished event.\n${dumpTerminalState(events)}" }
      .isNotNull
    assertThat((commandFinishedEvent as TerminalCommandFinishedEvent).exitCode)
      .overridingErrorMessage { "Expected exit code to be non-zero.\n${dumpTerminalState(events)}" }
      .isNotEqualTo(0)
    Unit
  }

  @Test
  fun `zsh integration can change PS1`(): Unit = timeoutRunBlocking(30.seconds) {
    Assumptions.assumeTrue(shellPath.name == "zsh")

    val enforcedPS1 = "my-enforced-PS1>"
    val zdotdir = Files.createTempDirectory("zsh-custom-zdotdir")
    zdotdir.resolve(".zshrc").writeText("""
      # Overwrite PS1, like PowerLevel10k does
      PS1="$enforcedPS1"
      builtin autoload -Uz add-zsh-hook

      function enforcePS1() {
        PS1="$enforcedPS1"
        # re-add `enforcePS1` to ensure it runs last
        add-zsh-hook -d precmd enforcePS1
        add-zsh-hook precmd enforcePS1
      }

      add-zsh-hook precmd enforcePS1
    """.trimIndent())

    val envs = mapOf("ZDOTDIR" to zdotdir.toString())
    val options = ShellStartupOptions.Builder().envVariables(envs).build()

    val events = startSessionAndCollectOutputEvents(options) {}
    val promptFinishedEvent = events.find { it is TerminalPromptFinishedEvent }
    assertThat(promptFinishedEvent)
      .overridingErrorMessage { "Failed to find TerminalPromptFinishedEvent. All events:\n${events.map { it::class.java.simpleName }}" }
      .isNotNull
    Unit
  }

  @Test
  fun `zsh integration should be executed in the global scope`(): Unit = timeoutRunBlocking(30.seconds) {
    Assumptions.assumeTrue(shellPath.name == "zsh")
    val dir = Files.createTempDirectory("zsh-custom-zdotdir")
    Files.writeString(dir.resolve(".zshrc"), """
      export -T MY_PATH my_path
      MY_PATH='path1:path2:path1:path3:path2'
      typeset -U my_path MY_PATH
      echo "MY_PATH=${'$'}MY_PATH"
    """.trimIndent())

    val envs = mapOf("ZDOTDIR" to dir.toString())
    val options = ShellStartupOptions.Builder().envVariables(envs).build()
    val events = startSessionAndCollectOutputEvents(options) {}

    val textToFind = "MY_PATH=path1:path2:path3"
    val output = calculateResultingOutput(events)
    assertThat(output)
      .overridingErrorMessage { "Expected output to contain '$textToFind'.\n${dumpTerminalState(events)}" }
      .contains(textToFind)
    Unit
  }

  /**
   * $# variable value is the number of the parameters passed to the enclosing function.
   * User's shell scripts should be sourced in the global scope instead of the function.
   * So, this variable should be zero during user scripts sourcing.
   */
  @Test
  fun `zsh $# variable is zero during user scripts sourcing`(): Unit = timeoutRunBlocking(30.seconds) {
    Assumptions.assumeTrue(shellPath.name == "zsh")

    val warningText = "variable is not zero"
    val dir = Files.createTempDirectory("zsh-custom-zdotdir")
    Files.writeString(dir.resolve(".zshrc"), """
      if [[ $# -gt 0 ]]; then
        echo "$warningText"
      fi
    """.trimIndent())

    val envs = mapOf("ZDOTDIR" to dir.toString())
    val options = ShellStartupOptions.Builder().envVariables(envs).build()
    val events = startSessionAndCollectOutputEvents(options) {}

    val output = calculateResultingOutput(events)
    assertThat(output)
      .overridingErrorMessage { "Expected output to not contain '$warningText'.\n${dumpTerminalState(events)}" }
      .doesNotContain(warningText)
    Unit
  }

  @Test
  fun `ZDOTDIR can be changed in zshenv`(): Unit = timeoutRunBlocking(30.seconds) {
    Assumptions.assumeTrue(shellPath.name == "zsh")
    val msg = "Loading .zshrc in the updated ZDOTDIR"
    val zshrcDir = Files.createTempDirectory(".zshrc-dir").also {
      it.resolve(".zshrc").writeText("echo '$msg'")
    }
    val zshenvDir = Files.createTempDirectory(".zshenv-dir").also {
      it.resolve(".zshenv").writeText("ZDOTDIR='$zshrcDir'")
    }

    val envs = mapOf("ZDOTDIR" to zshenvDir.toString())
    val options = ShellStartupOptions.Builder().envVariables(envs).build()
    val events = startSessionAndCollectOutputEvents(options) {}

    val output = calculateResultingOutput(events)
    assertThat(output)
      .overridingErrorMessage { "Expected output to contain '$msg'.\n${dumpTerminalState(events)}" }
      .contains(msg)
    Unit
  }

  @Test
  fun `JEDITERM_SOURCE should be loaded after all startup files`(): Unit = timeoutRunBlocking(30.seconds) {
    Assumptions.assumeTrue(shellPath.name == "zsh")
    val customVariableName = "MY_CUSTOM_VARIABLE_NAME"
    val customVariableValue = "MY_CUSTOM_VARIABLE_VALUE"
    val zdotdir = Files.createTempDirectory("zsh-custom-zdotdir")
    // Use .zlogin, because it's loaded last in the Zsh startup files.
    zdotdir.resolve(".zlogin").writeText("$customVariableName='$customVariableValue'")
    zdotdir.resolve(".zshrc").writeText("""
      # Emulate Powerlevel10k precmd hook
      function my_hook() {
        $customVariableName='overwritten_value'
      }
      builtin typeset -ga precmd_functions
      precmd_functions+=(my_hook)
    """.trimIndent())

    val customizer = object : LocalTerminalCustomizer() {
      override fun customizeCommandAndEnvironment(project: Project,
                                                  workingDirectory: String?,
                                                  command: Array<out String>?,
                                                  envs: MutableMap<String?, String?>): Array<out String?>? {
        val file = Files.createTempFile("my-jediterm-source", ".zsh")
        file.writeText("echo $$customVariableName")
        envs["JEDITERM_SOURCE"] = file.toString()
        return command
      }
    }

    ExtensionTestUtil.maskExtensions(
      LocalTerminalCustomizer.EP_NAME,
      listOf(customizer),
      testDisposable
    )

    val envs = mapOf("ZDOTDIR" to zdotdir.toString())
    val options = ShellStartupOptions.Builder().shellCommand(listOf(shellPath.toString(), "--login")).envVariables(envs).build()
    val events = startSessionAndCollectOutputEvents(options) {}

    val output = calculateResultingOutput(events)
    assertThat(output)
      .overridingErrorMessage { "Expected output to contain '$customVariableValue'.\n${dumpTerminalState(events)}" }
      .contains(customVariableValue)
    Unit
  }

  /**
   * This test may fail locally if you have some custom prompt configured in your Bash configs.
   * Some prompts may be rendered differently in the posix mode.
   */
  @Test
  fun `Output is not affected by enabling posix option in bash`(): Unit = timeoutRunBlocking(30.seconds) {
    Assumptions.assumeTrue(shellPath.name == "bash")

    val terminalInputActions: suspend (SendChannel<TerminalInputEvent>) -> Unit = {
      it.send(TerminalWriteBytesEvent("echo 'abracadabra'".toByteArray()))
      it.send(TerminalWriteBytesEvent(ENTER_BYTES))
    }

    val regularSessionEvents = async {
      startSessionAndCollectOutputEvents(block = terminalInputActions)
    }
    val posixSessionEvents = async {
      val rcFile = Files.createTempFile("terminal", ".rcfile")
      rcFile.writeText("set -o posix")

      val initialCommand = TerminalSessionTestUtil.createShellCommand(shellPath.toString())
      val fullCommand = initialCommand + listOf("--rcfile", rcFile.toString())
      val options = ShellStartupOptions.Builder().shellCommand(fullCommand).build()
      startSessionAndCollectOutputEvents(options, block = terminalInputActions)
    }

    val regularSessionOutput = calculateResultingOutput(regularSessionEvents.await()).trim()
    val posixSessionOutput = calculateResultingOutput(posixSessionEvents.await()).trim()

    // Check that the output of posix and regular sessions is the same
    assertThat(posixSessionOutput).isEqualTo(regularSessionOutput)
    Unit
  }

  /** The line breaks inside the substitutions are shell syntax, like in the bash theme of devcontainers. */
  @Test
  fun `bash prompt with a multi-line command substitution`(): Unit = timeoutRunBlocking(30.seconds) {
    Assumptions.assumeTrue(shellPath.name == "bash")

    val rcFile = Files.createTempFile("terminal", ".rcfile")
    rcFile.writeText("""
      PS1='`\
        if true; then echo -n "(bt) "; fi`$(if true; then
        echo -n "(ds) "; fi)\$ '
    """.trimIndent())
    val initialCommand = TerminalSessionTestUtil.createShellCommand(shellPath.toString())
    val options = ShellStartupOptions.Builder().shellCommand(initialCommand + listOf("--rcfile", rcFile.toString())).build()
    val events = startSessionAndCollectOutputEvents(options) {}

    assertThat(calculateResultingOutput(events))
      .overridingErrorMessage { "Expected the prompt '(bt) (ds) $'.\n${dumpTerminalState(events)}" }
      .contains("(bt) (ds) $")
    Unit
  }

  /**
   * A prompt function can write a part of the prompt directly to the console, as `Activate.ps1` of the Python venv module does.
   * That text must follow the prompt started event. Otherwise, it becomes a part of the output of the previous command.
   */
  @Test
  fun `PowerShell prompt text written with Write-Host follows the prompt started event`(@TempDir tempDir: Path): Unit = timeoutRunBlocking(30.seconds) {
    Assumptions.assumeTrue(ShellName.isPowerShell(shellPath.toShellName()))

    val prefix = "(my-venv)"
    val promptScript = tempDir.resolve("my-prompt.ps1")
    promptScript.writeText("function global:prompt { Write-Host -NoNewline '$prefix '; 'PS> ' }")
    // The integration runs the script before it wraps the prompt function. The IDE activates a venv in the same way.
    val customizer = object : ShellExecOptionsCustomizer {
      override fun customizeExecOptions(project: Project, shellExecOptions: MutableShellExecOptions) {
        shellExecOptions.shellIntegrationConfigurer!!.sourceShellScriptAtShellStartup(promptScript, emptyList())
      }
    }
    ExtensionTestUtil.maskExtensions(ShellExecOptionsCustomizer.EP_NAME, listOf(customizer), testDisposable)

    val events = startSessionAndCollectOutputEvents(isLowLevelSession = true) { input ->
      input.send(TerminalWriteBytesEvent("echo foo".toByteArray() + ENTER_BYTES))
    }

    /** Gives the text that the terminal shows when each event of [eventClass] arrives. */
    fun outputsAt(eventClass: Class<out TerminalOutputEvent>): List<String> {
      return events.indices.filter { eventClass.isInstance(events[it]) }.map { index ->
        calculateResultingOutput(events.take(index))
      }
    }

    fun prefixCount(output: String): Int = Regex.fromLiteral(prefix).findAll(output).count()

    val prefixCountsBeforePrompts = outputsAt(TerminalPromptStartedEvent::class.java).map { prefixCount(it) }
    assertThat(prefixCountsBeforePrompts)
      .overridingErrorMessage {
        "Expected no prefix before the first prompt and one prefix before the second prompt, but was $prefixCountsBeforePrompts.\n" +
        dumpTerminalState(events)
      }
      .isEqualTo(listOf(0, 1))
    assertThat(prefixCount(calculateResultingOutput(events)))
      .overridingErrorMessage { "Expected the prefix in both prompts.\n${dumpTerminalState(events)}" }
      .isEqualTo(2)

    // The prefix must be on the prompt line, not on a line above it. The prompt line is the last line with text.
    val promptLines = outputsAt(TerminalPromptFinishedEvent::class.java).map { output ->
      output.lines().last { it.isNotBlank() }.trimEnd()
    }
    assertThat(promptLines)
      .overridingErrorMessage { "Expected the prefix and the prompt on one line in both prompts, but was $promptLines.\n${dumpTerminalState(events)}" }
      .isEqualTo(listOf("$prefix PS>", "$prefix PS>"))
  }

  private suspend fun startSessionAndCollectOutputEvents(
    options: ShellStartupOptions = ShellStartupOptions.Builder().build(),
    isLowLevelSession: Boolean = false,
    block: suspend (SendChannel<TerminalInputEvent>) -> Unit,
  ): List<TerminalOutputEvent> {
    return coroutineScope {
      val allOptions = options.builder().modify { builder ->
        if (options.shellCommand == null) {
          builder.shellCommand(TerminalSessionTestUtil.createShellCommand(shellPath.toString()))
        }
        if (options.workingDirectory == null) {
          builder.workingDirectory(System.getProperty("user.home"))
        }
      }.build()

      TerminalSessionTestUtil.assumeCommandBlockShellIntegration(allOptions.shellCommand!!)

      val sessionScope = childScope("TerminalSession")
      val session = TerminalSessionTestUtil.startTestTerminalSession(
        projectFixture.get(),
        allOptions,
        isLowLevelSession,
        sessionScope,
      ).session
      val inputChannel = session.getInputChannel()

      val outputEvents = mutableListOf<TerminalOutputEvent>()
      val eventsCollectionJob = launch {
        val outputFlow = session.getOutputFlow()
        outputFlow.collect { events ->
          outputEvents.addAll(events)
        }
      }

      // Wait for prompt initialization before going further
      session.awaitOutputEvent(TerminalPromptFinishedEvent)

      block(inputChannel)

      delay(1000) // Wait for the shell to handle input sent in `block`

      // The coroutine scope completes after the end of the process.
      sessionScope.cancel()
      eventsCollectionJob.cancel()

      outputEvents
    }
  }

  /** Gives the same name as [org.jetbrains.plugins.terminal.session.guessShellName]: the file name without the extension. */
  private fun Path.toShellName(): ShellName = ShellName.of(nameWithoutExtension)

  private fun calculateResultingOutput(events: List<TerminalOutputEvent>): String {
    val outputModel = TerminalTestUtil.createOutputModel(maxLength = Int.MAX_VALUE)

    val initialState = events.find { it is TerminalInitialStateEvent }
    if (initialState is TerminalInitialStateEvent) {
      outputModel.restoreFromState(initialState.outputModelState.toState())
    }

    events
      .filterIsInstance<TerminalContentUpdatedEvent>()
      .map { event ->
        val styles = event.styles.map { it.toStyleRange() }
        outputModel.updateContent(event.startLineLogicalIndex, event.text, styles)
      }

    return outputModel.document.text
  }

  private fun dumpTerminalState(events: List<TerminalOutputEvent>): String {
    return """
      |Output:
      |${calculateResultingOutput(events)}
      |-------------------------------------------------------------
      |All events:
      |${events.joinToString("\n")}
      """.trimMargin()
  }

  private fun assertSameEvents(
    actual: List<TerminalOutputEvent>,
    expected: List<KClass<out TerminalShellIntegrationEvent>>,
    eventsToLog: List<TerminalOutputEvent>,
  ) {
    fun List<TerminalOutputEvent>.asString(): String {
      return joinToString("\n")
    }

    val errorMessage = {
      """
        |Expected:
        |${expected}
        |-------------------------------------------------------------
        |But was:
        |${actual.map { it::class }}
        |-------------------------------------------------------------
        |${dumpTerminalState(eventsToLog)}
      """.trimMargin()
    }

    assertThat(actual.map { it::class })
      .overridingErrorMessage(errorMessage)
      .isEqualTo(expected)
  }

  private val CTRL_C_BYTES: ByteArray = byteArrayOf(Ascii.ETX)
  private val CTRL_L_BYTES: ByteArray = byteArrayOf(Ascii.FF)
  private val TAB_BYTES: ByteArray = byteArrayOf(Ascii.HT)
}