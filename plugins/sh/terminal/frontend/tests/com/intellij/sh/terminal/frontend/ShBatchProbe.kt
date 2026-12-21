// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.sh.terminal.frontend

import com.intellij.openapi.project.Project
import com.intellij.terminal.frontend.session.startTerminalProcess
import com.jediterm.core.util.TermSize
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.future.await
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.plugins.terminal.ShellStartupOptions
import org.jetbrains.plugins.terminal.TerminalEelProcessConnector
import org.jetbrains.plugins.terminal.TerminalProcessOutput
import org.jetbrains.plugins.terminal.startup.TerminalProcessType
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.readLines
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * A batch file that writes what it receives into the file of its `PROBE_OUT` variable, and exits with the code 7.
 *
 * The file holds the output of `set`: each variable as `NAME=VALUE`, so no value goes through `echo`.
 * `PROBE_A1` to `PROBE_A5` hold `%~1` to `%~5`, `PROBE_N` holds the count of the arguments,
 * `PROBE_CD` holds the working directory, and `PROBE_SELF` holds `%~f0`.
 * A variable of an empty value does not exist, because `set "X="` removes it.
 */
internal const val PROBE_SCRIPT: String =
  "@echo off\r\n" +
  "chcp 65001 >nul\r\n" +
  "set \"PROBE_CD=%CD%\"\r\n" +
  "set \"PROBE_SELF=%~f0\"\r\n" +
  "set \"PROBE_A1=%~1\"\r\n" +
  "set \"PROBE_A2=%~2\"\r\n" +
  "set \"PROBE_A3=%~3\"\r\n" +
  "set \"PROBE_A4=%~4\"\r\n" +
  "set \"PROBE_A5=%~5\"\r\n" +
  "set PROBE_N=0\r\n" +
  ":count\r\n" +
  "if [%1]==[] goto counted\r\n" +
  "set /a PROBE_N+=1\r\n" +
  "shift\r\n" +
  "goto count\r\n" +
  ":counted\r\n" +
  "set > \"%PROBE_OUT%\"\r\n" +
  "exit /b 7\r\n"

/** Writes [PROBE_SCRIPT] as [fileName] into [directory], and creates the directory. */
internal fun writeProbe(directory: Path, fileName: String = "probe.bat", content: String = PROBE_SCRIPT): Path {
  Files.createDirectories(directory)
  return Files.writeString(directory.resolve(fileName), content)
}

/** The result of a process that the terminal started. */
internal class ProbeRun(
  val processId: Long,
  /** `null` when the process did not end in time. Then the run closed the connector. */
  val exitCode: Int?,
  val output: String,
  /** The variables that the probe wrote, or `null` when the probe wrote no file. */
  val variables: Map<String, String>?,
) {
  fun arguments(): List<String?> = (1..5).map { variables?.get("PROBE_A$it") }

  override fun toString(): String =
    "exit=$exitCode, count=${variables?.get("PROBE_N")}, cd=${variables?.get("PROBE_CD")}, args=${arguments()}, output=${output.trim()}"
}

/**
 * Starts [command] as the terminal starts the process of a tab of the type [TerminalProcessType.NON_SHELL].
 * See `ShFrontendTerminalRunner.createProcessTab`.
 */
internal fun startProbeProcess(
  project: Project,
  command: List<String>,
  workingDirectory: Path?,
  environment: Map<String, String>,
): TerminalEelProcessConnector {
  val options = ShellStartupOptions.Builder()
    .shellCommand(command)
    .workingDirectory(workingDirectory?.toString())
    .envVariables(environment)
    .processType(TerminalProcessType.NON_SHELL)
    .initialTermSize(TermSize(120, 30))
    .build()
  return startTerminalProcess(project, options).first
}

/**
 * Runs [command] in the terminal and waits for its end, at most [timeout].
 * The probe writes its variables into [outputFile]. The run always closes the connector, so no process stays alive.
 */
internal suspend fun runProbe(
  project: Project,
  command: List<String>,
  workingDirectory: Path?,
  outputFile: Path,
  environment: Map<String, String> = emptyMap(),
  timeout: Duration = 30.seconds,
): ProbeRun {
  val connector = startProbeProcess(project, command, workingDirectory, environment + ("PROBE_OUT" to outputFile.toString()))
  val output = StringBuilder()
  try {
    val exitCode = awaitExit(connector, output, timeout)
    return ProbeRun(connector.processInfo.processId, exitCode, output.toString(), readProbe(outputFile))
  }
  finally {
    closeAndAwait(connector)
  }
}

/** Reads the output of [connector] into [output] until the process ends. Returns `null` when the process does not end in [timeout]. */
internal suspend fun awaitExit(connector: TerminalEelProcessConnector, output: StringBuilder, timeout: Duration): Int? {
  val scope = CoroutineScope(Dispatchers.IO)
  // ConPTY blocks the process when nobody reads its output.
  val reader = scope.launch {
    connector.output.collect { chunk ->
      if (chunk is TerminalProcessOutput.Text) synchronized(output) { output.append(chunk.text) }
    }
  }
  try {
    // `TerminalEelProcessConnector.awaitExit` blocks and ignores a cancellation, so the timeout waits on the process handle.
    val process = ProcessHandle.of(connector.processInfo.processId).orElse(null) ?: return connector.awaitExit()
    withTimeoutOrNull(timeout) { process.onExit().await() } ?: return null
    return connector.awaitExit()
  }
  finally {
    reader.cancel()
  }
}

/** Ends the process of [connector] and waits for its end, at most 10 seconds. */
internal suspend fun closeAndAwait(connector: TerminalEelProcessConnector): Boolean {
  val process = ProcessHandle.of(connector.processInfo.processId).orElse(null)
  connector.close()
  if (process == null) return true
  return withTimeoutOrNull(10.seconds) { process.onExit().await() } != null
}

/** Waits until [file] exists, at most [timeout]. */
internal suspend fun awaitFile(file: Path, timeout: Duration = 30.seconds): Boolean =
  withTimeoutOrNull(timeout) {
    while (!file.exists()) delay(20.milliseconds)
    true
  } ?: false

internal fun readProbe(outputFile: Path): Map<String, String>? {
  if (!outputFile.exists()) return null
  return outputFile.readLines(Charsets.UTF_8)
    .filter { line -> !line.startsWith("=") && line.contains('=') }
    .associate { line -> line.substringBefore('=').uppercase() to line.substringAfter('=') }
}
