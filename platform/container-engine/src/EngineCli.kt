// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine

import com.intellij.openapi.util.NlsSafe
import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.EelProcess
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.NonNls
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

// We chose 20 seconds at random. No benchmark backs this value, so you can change it freely.
// The limit must be much longer than a `docker ps`, `context ls` or `inspect` call on a slow machine, also through SSH or a Podman machine.
// It must be shorter than the TCP connect timeout of the OS, which is more than a minute, so a dead remote host gives a reason first.
@ApiStatus.Internal
val DEFAULT_ENGINE_CLI_TIMEOUT: Duration = 20.seconds

/**
 * The output of a tool process that ended.
 *
 * @property stderr the end of the error output. The launcher limits its size.
 * @property commandLine the command line of the process, see [engineCommandLine]. A failure result shows it in its details.
 */
@ApiStatus.Internal
class EngineCliOutput(val exitCode: Int, val stdout: ByteArray, val stderr: @NonNls String, val commandLine: @NlsSafe String = "")

/**
 * Starts the command line tool of an engine in an access environment.
 *
 * A CLI connector builds the arguments and parses the output. It runs each process through this interface,
 * so a test can replace the launcher with recorded output.
 */
@ApiStatus.Internal
interface EngineCliLauncher {
  /**
   * Runs [executable] with [arguments] to its end and collects the output, with the time limit [DEFAULT_ENGINE_CLI_TIMEOUT].
   *
   * The result is [EngineResult.MissingPrerequisite] when [accessEnvironment] has no such executable.
   * It is also [EngineResult.MissingPrerequisite] when the process does not end in the time limit. The launcher then kills the process.
   * A non-zero exit code is a [EngineResult.Success]. The connector decides what it means.
   * Cancellation of the caller kills the process and propagates.
   *
   * An implementation must not call the overload with a time limit from this function,
   * because the default of that overload calls this function.
   */
  suspend fun run(accessEnvironment: EelDescriptor, executable: String, arguments: List<String>): EngineResult<EngineCliOutput>

  /**
   * Runs [executable] like the other [run] overload, with the time limit [timeout].
   *
   * The default implementation cancels the other [run] overload at the end of [timeout]. That cancellation kills the process.
   * The end of [timeout] is not a cancellation of the caller: the result is [EngineResult.MissingPrerequisite] with a localized reason.
   */
  suspend fun run(
    accessEnvironment: EelDescriptor,
    executable: String,
    arguments: List<String>,
    timeout: Duration,
  ): EngineResult<EngineCliOutput> =
    withTimeoutOrNull(timeout) { run(accessEnvironment, executable, arguments) }
    ?: timeoutResult(accessEnvironment, executable, arguments, timeout)

  /**
   * Starts [executable] with [arguments] and returns the process with its binary streams.
   *
   * The caller owns the process and must end it. The caller also keeps [accessEnvironment] available while the process runs.
   * This function has no time limit, because the process lives for a long time by design, for example a shell in a container.
   */
  suspend fun start(accessEnvironment: EelDescriptor, executable: String, arguments: List<String>): EngineResult<EelProcess>
}

/** The result of a process that did not end in [timeout]. */
internal fun timeoutResult(
  accessEnvironment: EelDescriptor,
  executable: String,
  arguments: List<String>,
  timeout: Duration,
): EngineResult.MissingPrerequisite =
  EngineResult.MissingPrerequisite(
    ContainerEngineBundle.message("engine.cli.timeout", executable, accessEnvironment.name, timeout.inWholeSeconds.coerceAtLeast(1)),
    summary = ContainerEngineBundle.message("engine.summary.no.answer"),
    call = EngineCliCall(engineCommandLine(executable, arguments), exitCode = null, output = "", EngineCliCall.NoExitCode.TIMED_OUT),
  )

/**
 * Returns [executable] and [arguments] as one display string. An argument with a space or a quote gets double quotes.
 * The value of an environment variable of `-e NAME=VALUE` shows as `NAME=***`, because it can be a secret.
 */
@ApiStatus.Internal
fun engineCommandLine(executable: String, arguments: List<String>): @NlsSafe String {
  val shown = arguments.mapIndexed { index, argument ->
    if (index > 0 && arguments[index - 1] == "-e" && '=' in argument) argument.substringBefore('=') + "=***" else argument
  }
  return (listOf(executable) + shown).joinToString(" ") { part ->
    if (part.isEmpty() || part.any { it.isWhitespace() || it == '"' || it == '\'' }) "\"" + part.replace("\"", "\\\"") + "\"" else part
  }
}

/**
 * The time limit that [runAndParse] gives to the CLI process in place of [DEFAULT_ENGINE_CLI_TIMEOUT].
 *
 * A caller puts it in the coroutine context, so the launcher ends the process and reports the timeout with its call.
 * The caller keeps its own limit longer than [limit] as a backstop.
 * Each CLI call in the block gets the full [limit], so a block with this element makes one CLI call.
 */
@ApiStatus.Internal
class EngineCliTimeout(val limit: Duration) : AbstractCoroutineContextElement(Key) {
  companion object Key : CoroutineContext.Key<EngineCliTimeout>
}
