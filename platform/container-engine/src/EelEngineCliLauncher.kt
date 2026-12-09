// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine

import com.intellij.platform.eel.EelApi
import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.EelProcess
import com.intellij.platform.eel.EelUnavailableException
import com.intellij.platform.eel.ExecuteProcessException
import com.intellij.platform.eel.ReadResult
import com.intellij.platform.eel.SafeDeferred
import com.intellij.platform.eel.channels.EelReceiveChannel
import com.intellij.platform.eel.channels.EelReceiveChannelException
import com.intellij.platform.eel.fs.stat
import com.intellij.platform.eel.getOrNull
import com.intellij.platform.eel.path.EelPath
import com.intellij.platform.eel.provider.toEelApi
import com.intellij.platform.eel.provider.withEelApi
import com.intellij.platform.eel.spawnProcess
import com.intellij.platform.eel.where
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.annotations.ApiStatus
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import kotlin.time.Duration

// We chose 16 MiB at random. It is far above the JSON output of a list or an inspect operation,
// and it stops a broken tool before it fills the heap. You can change this value freely.
internal const val STDOUT_LIMIT: Int = 16 * 1024 * 1024

// We chose 16 KiB at random. It holds the error message of a tool, which is at the end of the error output.
// You can change this value freely.
internal const val STDERR_TAIL_LIMIT: Int = 16 * 1024

/**
 * Runs the command line tool of an engine with [EelApi.exec].
 *
 * The executable is a bare name, which the launcher finds in the `PATH` of the access environment, or an absolute path there.
 */
@ApiStatus.Internal
object EelEngineCliLauncher : EngineCliLauncher {
  /** Runs [executable] with the time limit [DEFAULT_ENGINE_CLI_TIMEOUT]. */
  override suspend fun run(accessEnvironment: EelDescriptor, executable: String, arguments: List<String>): EngineResult<EngineCliOutput> =
    run(accessEnvironment, executable, arguments, DEFAULT_ENGINE_CLI_TIMEOUT)

  /**
   * Holds a lease on [accessEnvironment] with [withEelApi] until the process ends. The process ends before the call returns.
   *
   * The launcher closes the standard input and reads both output streams at the same time.
   * [timeout] starts when the launcher has the API of [accessEnvironment], so the start of the environment does not count.
   * For example, the boot of a WSL distribution does not count.
   * At the end of [timeout], and on cancellation of the call, the launcher kills the process.
   */
  override suspend fun run(
    accessEnvironment: EelDescriptor,
    executable: String,
    arguments: List<String>,
    timeout: Duration,
  ): EngineResult<EngineCliOutput> {
    var isStarted = false
    return unavailableAsFailure(engineCommandLine(executable, arguments), { isStarted }) {
      accessEnvironment.withEelApi { api ->
        withTimeoutOrNull(timeout) {
          when (val outcome = spawn(api, executable, arguments)) {
            is SpawnOutcome.Started -> {
              isStarted = true
              collect(outcome.process, engineCommandLine(executable, arguments))
            }
            is SpawnOutcome.Refused -> outcome.result
          }
        } ?: timeoutResult(accessEnvironment, executable, arguments, timeout)
      }
    }
  }

  /**
   * Gets the API of [accessEnvironment] with [toEelApi] and holds no lease, because the process lives after the call returns.
   * The lease of [withEelApi] ends with its block and can close the session under the running process.
   * The owner of the access environment keeps it available, for example an open project.
   */
  override suspend fun start(accessEnvironment: EelDescriptor, executable: String, arguments: List<String>): EngineResult<EelProcess> =
    unavailableAsFailure(engineCommandLine(executable, arguments)) {
      when (val outcome = spawn(accessEnvironment.toEelApi(), executable, arguments)) {
        is SpawnOutcome.Started -> EngineResult.Success(outcome.process)
        is SpawnOutcome.Refused -> outcome.result
      }
    }
}

private sealed interface SpawnOutcome {
  class Started(val process: EelProcess) : SpawnOutcome
  class Refused(val result: EngineResult<Nothing>) : SpawnOutcome
}

/** Turns an [EelUnavailableException] into a failure of the kind LOST when [isStarted] says that the process started, else NOT_STARTED. */
private suspend fun <T> unavailableAsFailure(
  commandLine: String,
  isStarted: () -> Boolean = { false },
  block: suspend () -> EngineResult<T>,
): EngineResult<T> =
  try {
    block()
  }
  catch (e: EelUnavailableException) {
    failure(commandLine, e.message, if (isStarted()) EngineResult.Failure.Kind.LOST else EngineResult.Failure.Kind.NOT_STARTED)
  }

/** Returns a failure of a process that gave no exit code. [message] is the only output. */
private fun failure(
  commandLine: String,
  message: String,
  kind: EngineResult.Failure.Kind,
): EngineResult.Failure {
  val noExitCode = when (kind) {
    EngineResult.Failure.Kind.NOT_STARTED -> EngineCliCall.NoExitCode.NOT_STARTED
    EngineResult.Failure.Kind.LOST, EngineResult.Failure.Kind.EXIT_CODE, EngineResult.Failure.Kind.UNREADABLE_OUTPUT ->
      EngineCliCall.NoExitCode.UNKNOWN
  }
  return EngineResult.Failure(null, message, EngineCliCall(commandLine, exitCode = null, output = message, noExitCode), kind)
}

private suspend fun spawn(api: EelApi, executable: String, arguments: List<String>): SpawnOutcome {
  val path = findStartable(api, executable) ?: return SpawnOutcome.Refused(missingExecutable(api, executable, arguments))
  return try {
    SpawnOutcome.Started(api.exec.spawnProcess(path).args(arguments).eelIt())
  }
  catch (e: ExecuteProcessException) {
    when (findStartable(api, executable)) {
      null -> SpawnOutcome.Refused(missingExecutable(api, executable, arguments))
      else -> SpawnOutcome.Refused(failure(engineCommandLine(executable, arguments), e.message, EngineResult.Failure.Kind.NOT_STARTED))
    }
  }
}

/**
 * Returns the path to start, or null when the executable is absent.
 *
 * `where` skips a file that the OS cannot start, for example a file with no execute permission on POSIX.
 * An absolute path to an existing file counts as found. The spawn then reports why the OS cannot start it.
 */
private suspend fun findStartable(api: EelApi, executable: String): String? {
  api.exec.where(executable)?.let { return it.toString() }
  val path = EelPath.parseOrNull(executable, api.descriptor) ?: return null
  return if (api.fs.stat(path).resolveAndFollow().eelIt().getOrNull() != null) executable else null
}

private fun missingExecutable(api: EelApi, executable: String, arguments: List<String>): EngineResult.MissingPrerequisite =
  EngineResult.MissingPrerequisite(
    ContainerEngineBundle.message("engine.cli.executable.not.found", executable, api.descriptor.name),
    isExecutableAbsent = true,
    summary = ContainerEngineBundle.message("engine.summary.cli.not.found"),
    call = EngineCliCall(
      engineCommandLine(executable, arguments), exitCode = null, output = "", noExitCode = EngineCliCall.NoExitCode.NOT_STARTED,
    ),
  )

private suspend fun collect(process: EelProcess, commandLine: String): EngineResult<EngineCliOutput> = coroutineScope {
  var ended = false
  try {
    process.stdin.close(null)
    val stderr = async(Dispatchers.IO) { readTail(process.stderr) }
    val stdout = withContext(Dispatchers.IO) { readBounded(process.stdout) }
    when (stdout) {
      null -> {
        stderr.cancel()
        val message = ContainerEngineBundle.message("engine.cli.output.too.long", STDOUT_LIMIT.toString())
        failure(commandLine, message, EngineResult.Failure.Kind.UNREADABLE_OUTPUT)
      }
      else -> try {
        val exitCode = process.exitCode.await()
        ended = true
        EngineResult.Success(EngineCliOutput(exitCode, stdout, stderr.await(), commandLine))
      }
      catch (e: SafeDeferred.DeferredException) {
        failure(commandLine, e.message.orEmpty(), EngineResult.Failure.Kind.LOST)
      }
    }
  }
  finally {
    if (!ended) {
      withContext(NonCancellable) {
        killQuietly(process)
      }
    }
  }
}

private suspend fun killQuietly(process: EelProcess) {
  try {
    process.kill()
  }
  catch (_: EelUnavailableException) {
    // The environment is gone, and the process is gone with it.
  }
}

/** Returns null when [channel] gives more than [STDOUT_LIMIT] bytes. */
private suspend fun readBounded(channel: EelReceiveChannel): ByteArray? {
  val output = ByteArrayOutputStream()
  val buffer = ByteBuffer.allocate(DEFAULT_BUFFER_SIZE)
  while (receive(channel, buffer)) {
    buffer.flip()
    if (output.size() + buffer.remaining() > STDOUT_LIMIT) {
      return null
    }
    output.write(buffer.array(), buffer.arrayOffset() + buffer.position(), buffer.remaining())
    buffer.clear()
  }
  return output.toByteArray()
}

/** Reads [channel] to its end and returns the last [STDERR_TAIL_LIMIT] bytes, decoded as UTF-8. */
private suspend fun readTail(channel: EelReceiveChannel): String {
  val output = ByteArrayOutputStream()
  val buffer = ByteBuffer.allocate(DEFAULT_BUFFER_SIZE)
  var truncated = false
  while (receive(channel, buffer)) {
    buffer.flip()
    output.write(buffer.array(), buffer.arrayOffset() + buffer.position(), buffer.remaining())
    buffer.clear()
    if (output.size() > 2 * STDERR_TAIL_LIMIT) {
      val tail = output.toByteArray().copyOfRange(output.size() - STDERR_TAIL_LIMIT, output.size())
      output.reset()
      output.write(tail)
      truncated = true
    }
  }
  var bytes = output.toByteArray()
  if (bytes.size > STDERR_TAIL_LIMIT) {
    bytes = bytes.copyOfRange(bytes.size - STDERR_TAIL_LIMIT, bytes.size)
    truncated = true
  }
  // A cut can split a UTF-8 sequence. Skip its continuation bytes, which have the form 10xxxxxx.
  val start = if (truncated) bytes.indexOfFirst { it.toInt() and 0xC0 != 0x80 }.coerceAtLeast(0) else 0
  return bytes.decodeToString(startIndex = start)
}

/** Returns false at the end of [channel]. A receive error is the end of the stream, as [EelReceiveChannel.receive] permits. */
private suspend fun receive(channel: EelReceiveChannel, buffer: ByteBuffer): Boolean =
  try {
    when (channel.receive(buffer)) {
      ReadResult.EOF -> false
      ReadResult.NOT_EOF -> true
    }
  }
  catch (_: EelReceiveChannelException) {
    false
  }
