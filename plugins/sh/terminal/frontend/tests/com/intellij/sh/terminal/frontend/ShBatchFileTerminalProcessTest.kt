// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.sh.terminal.frontend

// @spec plugins/sh/spec/windows-batch-file-run-configuration.spec.md

import com.intellij.sh.run.CMD_OPTIONS
import com.intellij.sh.run.batchProcessCommand
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import kotlinx.coroutines.delay
import org.jetbrains.plugins.terminal.TerminalEelProcessConnector
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledOnOs
import org.junit.jupiter.api.condition.OS
import java.nio.file.Files
import java.nio.file.Path
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * Starts batch files with cmd as the terminal starts the process of a tab without a shell, and reads what the script receives.
 * See [startProbeProcess]. The tests do not open the Terminal tool window.
 *
 * The tests named `known issue` record what cmd does with input that the IDE passes without a quote or a check.
 * They are not requirements. They make a change of this behavior visible.
 */
@TestApplication
@EnabledOnOs(OS.WINDOWS)
internal class ShBatchFileTerminalProcessTest {
  private val project by projectFixture()
  private val tempDir by tempPathFixture()

  /** The Bazel test environment has no `ComSpec`, so the tests use the absolute path of cmd. */
  private val cmd = Path.of(System.getenv("SystemRoot") ?: "C:\\Windows", "System32", "cmd.exe").toString()

  /** The process start quotes a path with a space or a parenthesis, so cmd gets each of these paths whole. */
  @Test
  fun `a batch file in a directory with a space or a parenthesis runs in its working directory`(): Unit = timeoutRunBlocking(3.minutes) {
    val names = listOf("plain", "sp ace", "paren (x86)", "uni проект ü 日本", "pct 100%", "dollar \$x", "tick `x`", "at @x", "apos 'x'")
    for (name in names) {
      for (fileName in listOf("probe.bat", "probe.cmd")) {
        val directory = tempDir.resolve(name)
        val script = writeProbe(directory, fileName)

        val run = runProbe(project, command(script, "first"), directory, directory.resolve("$fileName.txt"))

        assertEquals(7, run.exitCode, "$name\\$fileName: $run")
        assertEquals(script.toString(), run.variables?.get("PROBE_SELF"), "$name\\$fileName")
        assertEquals(directory.toString(), run.variables?.get("PROBE_CD"), "$name\\$fileName")
        assertEquals(listOf("first", null, null, null, null), run.arguments(), "$name\\$fileName")
      }
    }
  }

  @Test
  fun `script options reach the script one by one`(): Unit = timeoutRunBlocking(1.minutes) {
    assertArguments("first \"a b\" \"\" (paren) 'single'", "5", "first", "a b", null, "(paren)", "'single'")
    assertArguments("#hash \$dollar `tick` @at *.bat", "5", "#hash", "\$dollar", "`tick`", "@at", "*.bat")
    assertArguments("\"x&y z\" 50%", "2", "x&y z", "50%", null, null, null)
  }

  /** The script reads `CMDCMDLINE` itself, so the test sees the command line that cmd gets: `call`, the script path, and the options. */
  @Test
  fun `cmd gets the interpreter options, call, the script path, and the script options`(): Unit = timeoutRunBlocking(1.minutes) {
    val directory = tempDir.resolve("line dir")
    val script = writeProbe(directory, content = LINE_PROBE_SCRIPT)

    val run = runProbe(project, command(script, "first \"a b\""), directory, directory.resolve("out.txt"))

    assertEquals(7, run.exitCode, run.toString())
    val line = run.variables?.get("PROBE_LINE").orEmpty()
    assertTrue(line.endsWith(" /c call \"$script\" first \"a b\""), line)
  }

  /** The terminal has no step that expands a `${NAME}` macro of the IDE, so cmd gets its text. */
  @Test
  fun `a macro of the IDE in a script option and in the script path stays text`(): Unit = timeoutRunBlocking(1.minutes) {
    val directory = tempDir.resolve("macro \${SystemRoot}")
    val script = writeProbe(directory)

    val run = runProbe(project, command(script, "\${SystemRoot} pre\${PATH}post \"a \${SystemRoot} b\""), directory, directory.resolve("out.txt"))

    assertEquals(7, run.exitCode, run.toString())
    assertEquals(script.toString(), run.variables?.get("PROBE_SELF"))
    assertEquals(listOf("\${SystemRoot}", "pre\${PATH}post", "a \${SystemRoot} b", null, null), run.arguments())
  }

  @Test
  fun `a batch file runs with v on or v off, and keeps its own delayed expansion`(): Unit = timeoutRunBlocking(1.minutes) {
    val content = "@echo off\r\nsetlocal EnableDelayedExpansion\r\nset \"X=inner\"\r\nif \"!X!\"==\"inner\" exit /b 7\r\nexit /b 1\r\n"
    for ((index, interpreterOptions) in listOf("/v:on /c", "/v:off /c", "/c").withIndex()) {
      val directory = tempDir.resolve("own delayed $index")
      val script = writeProbe(directory, content = content)

      val run = runProbe(project, batchProcessCommand(cmd, interpreterOptions, script.toString(), "x"), directory, directory.resolve("out.txt"))

      assertEquals(7, run.exitCode, "$interpreterOptions: $run")
    }
  }

  @Test
  fun `the bare name of cmd runs the batch file`(): Unit = timeoutRunBlocking(1.minutes) {
    for (interpreter in listOf("cmd.exe", "cmd", "CMD.EXE")) {
      val directory = tempDir.resolve("bare $interpreter")
      val script = writeProbe(directory)

      val run = runProbe(project, batchProcessCommand(interpreter, CMD_OPTIONS, script.toString(), "x \"a b\""), directory,
                         directory.resolve("out.txt"))

      assertEquals(7, run.exitCode, "$interpreter: $run")
      assertEquals(listOf("x", "a b", null, null, null), run.arguments(), interpreter)
    }
  }

  @Test
  fun `several interpreter options run the batch file when c is the last one`(): Unit = timeoutRunBlocking(2.minutes) {
    val options = listOf("/d /c", "/q /c", "/C", "/D /S /C", "/D /Q /S /E:ON /F:OFF /V:OFF /T:0A /A /C", "/x /f:on /c")
    for ((index, interpreterOptions) in options.withIndex()) {
      val directory = tempDir.resolve("options $index")
      val script = writeProbe(directory)

      val run = runProbe(project, batchProcessCommand(cmd, interpreterOptions, script.toString(), "x"), directory, directory.resolve("out.txt"))

      assertEquals(7, run.exitCode, "$interpreterOptions: $run")
      assertEquals(listOf("x", null, null, null, null), run.arguments(), interpreterOptions)
    }
  }

  /** cmd reads `&` in a script option without a space as a command separator, and it runs the rest as another command. */
  @Test
  fun `known issue - cmd runs the text after an ampersand in a script option as another command`(): Unit = timeoutRunBlocking(30.seconds) {
    val directory = tempDir.resolve("injection")
    val script = writeProbe(directory)

    val run = runProbe(project, command(script, "x&cd.>injected.txt"), directory, directory.resolve("out.txt"))

    assertEquals(listOf("x", null, null, null, null), run.arguments(), run.toString())
    assertTrue(Files.exists(directory.resolve("injected.txt")), run.toString())
  }

  /** In the script path, `&` without a space ends the path, so cmd runs the rest as another command, here `dir`. */
  @Test
  fun `known issue - an ampersand in the script path runs another command and not the script`(): Unit = timeoutRunBlocking(30.seconds) {
    val directory = tempDir.resolve("amp&dir")
    val script = writeProbe(directory)

    val run = runProbe(project, command(script, "first"), directory, directory.resolve("out.txt"))

    assertNull(run.variables, run.toString())
    assertTrue(run.output.contains("Directory of"), run.toString())
  }

  /** cmd splits the script path at `;`, `,`, `=`, and at a Unicode space such as U+00A0, so the script does not run. */
  @Test
  fun `known issue - a delimiter of cmd in the script path stops the run of the script`(): Unit = timeoutRunBlocking(1.minutes) {
    for (name in listOf("semi;x", "comma,x", "eq=x", "nbsp\u00A0x")) {
      val directory = tempDir.resolve(name)
      val script = writeProbe(directory)

      val run = runProbe(project, command(script, "first"), directory, directory.resolve("out.txt"))

      assertNull(run.variables, "$name: $run")
      assertNotEquals(7, run.exitCode, "$name: $run")
    }
  }

  /** cmd reads a caret outside quotes as an escape, so the script path with a caret names another directory. */
  @Test
  fun `known issue - a caret in the script path stops the run of the script`(): Unit = timeoutRunBlocking(30.seconds) {
    val directory = tempDir.resolve("a^b")
    val script = writeProbe(directory)

    val run = runProbe(project, command(script, "first"), directory, directory.resolve("out.txt"))

    assertNull(run.variables, run.toString())
    assertNotEquals(7, run.exitCode, run.toString())
  }

  /**
   * cmd changes these script options: it removes a caret, splits at `;` and at U+00A0, and expands `%NAME%`.
   * The process start doubles a trailing backslash before its closing quote, and cmd keeps both backslashes.
   */
  @Test
  fun `known issue - cmd changes script options with a caret, a delimiter, a variable, or a trailing backslash`(): Unit =
    timeoutRunBlocking(2.minutes) {
      assertArguments("a^b ^z", "2", "ab", "z", null, null, null)
      assertArguments("a;b c,d", "4", "a", "b", "c", "d", null)
      assertArguments("a\u00A0b", "2", "a", "b", null, null, null)
      assertArguments("%PROBE_SECRET% 50%", "2", "EXPANDED", "50%", null, null, null)
      assertArguments("C:\\dir\\ plain", "2", "C:\\dir\\\\", "plain", null, null, null)
    }

  /** With delayed expansion, cmd expands `!NAME!` and removes a single `!`. Without it, the text stays. */
  @Test
  fun `known issue - with delayed expansion, cmd changes an exclamation mark in a script option`(): Unit = timeoutRunBlocking(1.minutes) {
    for ((options, expected) in listOf("/v:on /c" to listOf("EXPANDED", "ab"), "/v:off /c" to listOf("!PROBE_SECRET!", "a!b"))) {
      val directory = tempDir.resolve("delayed $options".replace('/', '_').replace(':', '_'))
      val script = writeProbe(directory)

      val run = runProbe(project, batchProcessCommand(cmd, options, script.toString(), "!PROBE_SECRET! a!b"), directory,
                         directory.resolve("out.txt"), mapOf("PROBE_SECRET" to "EXPANDED"))

      assertEquals(7, run.exitCode, "$options: $run")
      assertEquals(expected + listOf(null, null, null), run.arguments(), options)
    }
  }

  /** The interpreter options reach cmd as they are, so a command in them runs before the script. */
  @Test
  fun `known issue - a command in the interpreter options runs`(): Unit = timeoutRunBlocking(30.seconds) {
    val directory = tempDir.resolve("options command")
    val script = writeProbe(directory)

    val run = runProbe(project, batchProcessCommand(cmd, "/c echo JOINED-OPTION &", script.toString(), "first"), directory,
                       directory.resolve("out.txt"))

    assertTrue(run.output.contains("JOINED-OPTION"), run.toString())
  }

  @Test
  fun `with the k option, cmd runs the batch file and then stays until the process ends`(): Unit = timeoutRunBlocking(30.seconds) {
    val directory = tempDir.resolve("keep")
    val script = writeProbe(directory)

    val run = runProbe(project, batchProcessCommand(cmd, "/k", script.toString(), "x"), directory, directory.resolve("out.txt"),
                       timeout = 5.seconds)

    assertNull(run.exitCode, "cmd stays after the script: $run")
    assertEquals(listOf("x", null, null, null, null), run.arguments())
  }

  @Test
  fun `an empty interpreter runs the batch file with cmd and does not start another command`(): Unit = timeoutRunBlocking(30.seconds) {
    val directory = tempDir.resolve("empty interpreter")
    val script = writeProbe(directory)

    val run = runProbe(project, batchProcessCommand("", "", script.toString(), "x \"a b\""), directory, directory.resolve("out.txt"))

    assertEquals(7, run.exitCode, run.toString())
    assertEquals(listOf("x", "a b", null, null, null), run.arguments())
    assertFalse(run.output.contains("Directory of"), run.output)
  }

  @Test
  fun `a custom interpreter gets its options, the script path, and the script options`(): Unit = timeoutRunBlocking(30.seconds) {
    val directory = tempDir.resolve("custom")
    val script = writeProbe(directory)
    val interpreter = Files.copy(Path.of(cmd), Files.createDirectories(tempDir.resolve("tools")).resolve("custom-cmd.exe"))

    val command = batchProcessCommand(interpreter.toString(), CMD_OPTIONS, script.toString(), "x")
    val run = runProbe(project, command, directory, directory.resolve("out.txt"))

    assertEquals(listOf(interpreter.toString(), CMD_OPTIONS, script.toString(), "x"), command)
    assertEquals(7, run.exitCode, run.toString())
    assertEquals(listOf("x", null, null, null, null), run.arguments())
  }

  @Test
  fun `a missing interpreter fails to start the process`(): Unit = timeoutRunBlocking(30.seconds) {
    val directory = tempDir.resolve("missing interpreter")
    val script = writeProbe(directory)

    val error = assertThrows(Exception::class.java) {
      startProbeProcess(project, batchProcessCommand("C:\\no\\such\\cmd.exe", CMD_OPTIONS, script.toString(), ""), directory, emptyMap())
    }
    assertTrue(error.message.orEmpty().contains("Failed to start"), error.toString())
  }

  @Test
  fun `a missing working directory gives the existing parent directory`(): Unit = timeoutRunBlocking(30.seconds) {
    val directory = tempDir.resolve("scripts")
    val script = writeProbe(directory)

    val run = runProbe(project, command(script, ""), directory.resolve("missing"), directory.resolve("out.txt"))

    assertEquals(7, run.exitCode, run.toString())
    assertEquals(directory.toString(), run.variables?.get("PROBE_CD"))
  }

  @Test
  fun `the script gets the configured variables and the parent environment`(): Unit = timeoutRunBlocking(30.seconds) {
    val directory = tempDir.resolve("environment")
    val script = writeProbe(directory)
    val special = "a&b|c<d>e^f%PROBE_SECRET%!g\"h 'i' `j` \$k"
    val environment = mapOf("PROBE_SPECIAL" to special, "PROBE_UNICODE" to "проект 日本", "OS" to "probe-os")

    val run = runProbe(project, command(script, ""), directory, directory.resolve("out.txt"), environment)

    assertEquals(7, run.exitCode, run.toString())
    val variables = run.variables.orEmpty()
    assertEquals(special, variables["PROBE_SPECIAL"])
    assertEquals("проект 日本", variables["PROBE_UNICODE"])
    assertEquals("probe-os", variables["OS"])
    assertEquals(System.getenv("SystemRoot"), variables["SYSTEMROOT"])
  }

  @Test
  fun `two runs of the same batch file start two processes`(): Unit = timeoutRunBlocking(1.minutes) {
    val directory = tempDir.resolve("twice")
    val script = writeProbe(directory)

    val first = runProbe(project, command(script, "x"), directory, directory.resolve("first.txt"))
    val second = runProbe(project, command(script, "x"), directory, directory.resolve("second.txt"))

    assertEquals(listOf(7, 7), listOf(first.exitCode, second.exitCode))
    assertNotEquals(first.processId, second.processId)
    assertEquals(first.arguments(), second.arguments())
  }

  @Test
  fun `a second run starts while the first process runs, and the end of one process keeps the other`(): Unit = timeoutRunBlocking(2.minutes) {
    val directory = tempDir.resolve("long")
    val script = writeProbe(directory, "long.bat", "@echo off\r\ntype nul > \"%~dp0started-%1\"\r\n:wait\r\nping -n 2 127.0.0.1 > nul\r\ngoto wait\r\n")
    val first = startProbeProcess(project, command(script, "1"), directory, emptyMap())
    val second = try {
      startProbeProcess(project, command(script, "2"), directory, emptyMap())
    }
    catch (e: Throwable) {
      closeTree(first)
      throw e
    }
    try {
      assertTrue(awaitFile(directory.resolve("started-1")) && awaitFile(directory.resolve("started-2")))
      assertNotEquals(first.processInfo.processId, second.processInfo.processId)

      assertTrue(closeTree(first), "The first process ends")
      delay(500.milliseconds)

      assertTrue(ProcessHandle.of(second.processInfo.processId).map { it.isAlive }.orElse(false), "The second process runs")
    }
    finally {
      closeTree(first)
      closeTree(second)
    }
  }

  private fun command(script: Path, scriptOptions: String): List<String> =
    batchProcessCommand(cmd, CMD_OPTIONS, script.toString(), scriptOptions)

  private suspend fun assertArguments(scriptOptions: String, count: String, vararg expected: String?) {
    val directory = Files.createTempDirectory(tempDir, "arguments")
    val script = writeProbe(directory)

    val run = runProbe(project, command(script, scriptOptions), directory, directory.resolve("out.txt"), mapOf("PROBE_SECRET" to "EXPANDED"))

    assertEquals(7, run.exitCode, "$scriptOptions: $run")
    assertEquals(count, run.variables?.get("PROBE_N"), scriptOptions)
    assertEquals(expected.toList(), run.arguments(), scriptOptions)
  }

  private fun injectedFiles(directory: Path): List<String> =
    Files.list(directory).use { files -> files.map { it.fileName.toString() }.filter { it.startsWith("injected") }.toList() }

  /** Ends the process of [connector] and its child processes, because the end of cmd does not end them. */
  private suspend fun closeTree(connector: TerminalEelProcessConnector): Boolean {
    val children = ProcessHandle.of(connector.processInfo.processId).map { it.descendants().toList() }.orElse(emptyList())
    val closed = closeAndAwait(connector)
    children.forEach { it.destroyForcibly() }
    return closed
  }
}

/** [PROBE_SCRIPT] that also writes the command line of cmd into `PROBE_LINE`. The delayed expansion keeps the quotes of the line as text. */
private val LINE_PROBE_SCRIPT: String =
  PROBE_SCRIPT.replace("set > ", "setlocal EnableDelayedExpansion\r\nset \"PROBE_LINE=!CMDCMDLINE!\"\r\nset > ")
