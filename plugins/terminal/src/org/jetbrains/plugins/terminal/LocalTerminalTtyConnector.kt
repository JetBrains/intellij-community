// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.terminal

import com.google.common.base.Ascii
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.diagnostic.debug
import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.EelOsFamily
import com.intellij.platform.eel.EelUnavailableException
import com.intellij.platform.eel.ExecuteProcessException
import com.intellij.platform.eel.SafeDeferred
import com.intellij.platform.eel.isPosix
import com.intellij.platform.eel.provider.utils.EelProcessExecutionResult
import com.intellij.platform.eel.provider.utils.awaitProcessResult
import com.intellij.platform.eel.provider.utils.stderrString
import com.intellij.platform.eel.provider.utils.stdoutString
import com.intellij.platform.eel.spawnProcess
import com.intellij.platform.ijent.IjentChildPtyProcessAdapter
import com.intellij.terminal.pty.PtyProcessTtyConnector
import com.intellij.util.io.awaitExit
import com.jediterm.core.util.TermSize
import com.pty4j.unix.UnixPtyProcess
import com.pty4j.windows.conpty.WinConPtyProcess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.plugins.terminal.util.terminalApplicationScope
import java.io.IOException
import java.nio.charset.Charset
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

@ApiStatus.Internal
class LocalTerminalTtyConnector internal constructor(
  val processHolder: TerminalProcessHolder,
  charset: Charset,
) : PtyProcessTtyConnector(processHolder.ptyProcess, charset) {
  private val ptyProcess: Process = processHolder.ptyProcess

  val eelDescriptor: EelDescriptor
    get() = processHolder.descriptor

  /**
   * Indicates whether the underlying process is Windows ConPTY (either local or remote).
   * It just compares the OS family because on Windows we use only ConPTY.
   * WSL processes are started via IJent, so they have [EelOsFamily.Posix].
   *
   * `ptyProcess is WinConPtyProcess` check will work only for local process, so prefer using [isWinConPty].
   */
  fun isWinConPty(): Boolean {
    return eelDescriptor.osFamily == EelOsFamily.Windows
  }

  private val closingActivitiesStarted = AtomicBoolean(false)

  /**
   * Closes `TtyConnector` asynchronously in the application-level scope.
   *
   * Note: the underlying child process may not have exited yet by the time the call returns.
   */
  override fun close() {
    terminalApplicationScope().launch(Dispatchers.IO) {
      try {
        closeSafely()
      }
      catch (e: LocalTtyConnectorClosingException) {
        LOG.warn(e.message, e.cause)
      }
    }
  }

  /**
   * Terminates the underlying [ptyProcess] with [TerminalProcessHolder.terminate].
   * When the process has already exited, it only closes the PTY. It does nothing at a second call.
   *
   * @throws LocalTtyConnectorClosingException if failed to perform the closing activities.
   */
  @Throws(LocalTtyConnectorClosingException::class)
  suspend fun closeSafely(): Unit = withContext(Dispatchers.IO + NonCancellable) {
    if (!closingActivitiesStarted.compareAndSet(false, true)) {
      return@withContext
    }

    if (!ptyProcess.isAlive) {
      processHolder.closeLocalPty()
      return@withContext
    }

    processHolder.terminate()
  }

  override fun resize(termSize: TermSize) {
    LOG.debug { "resize to $termSize" }
    super.resize(termSize)
  }
}

/**
 * Terminates the underlying [ptyProcess].
 * It executes the closing activities depending on the process type and usually performs it in several steps:
 * 1. Try to terminate the process gracefully
 * 2. Wait for the process to exit some meaningful time
 * 3. Destroys the process forcefully if it is still alive
 *
 * Note that there is no guarantee that the process will be terminated after this function returns.
 *
 * Uses [NonCancellable] to avoid being canceled in the middle in case of IDE closing.
 *
 * @throws LocalTtyConnectorClosingException if failed to perform the closing activities.
 */
@Throws(LocalTtyConnectorClosingException::class)
internal suspend fun TerminalProcessHolder.terminate(): Unit = withContext(Dispatchers.IO + NonCancellable) {
  when {
    ptyProcess is UnixPtyProcess -> {
      terminateLocalPosixProcess(this@terminate, ptyProcess)
    }
    ptyProcess is IjentChildPtyProcessAdapter && isPosix -> {
      terminateRemotePosixProcess(this@terminate)
    }
    else -> {
      if (ptyProcess is WinConPtyProcess && !ptyProcess.isBundledConPtyLibrary) {
        sendInterruptToWinConPtyProcess()
      }
      ptyProcess.destroy()
    }
  }
}

/**
 * Closes the PTY of a local Unix process, as the close of a terminal window does.
 * On macOS, a process cannot exit while its PTY keeps output that nobody reads, and the close drops that output.
 */
private fun TerminalProcessHolder.closeLocalPty() {
  val process = ptyProcess as? UnixPtyProcess ?: return
  try {
    process.inputStream.close()
  }
  catch (e: IOException) {
    LOG.warn("Failed to close the PTY of ${processInfo(this)}", e)
  }
}

private suspend fun terminateLocalPosixProcess(process: TerminalProcessHolder, ptyProcess: UnixPtyProcess) {
  LOG.debug { "Sending SIGHUP to ${processInfo(process)}" }

  ptyProcess.hangup()
  process.closeLocalPty()
  if (ptyProcess.awaitExit(1.seconds) == null) {
    LOG.info("${processInfo(process)} hasn't been terminated by SIGHUP, performing default termination (SIGTERM)")
    ptyProcess.destroy()
    if (ptyProcess.awaitExit(1.seconds) == null) {
      LOG.warn("${processInfo(process)} hasn't been terminated by SIGTERM, performing forceful termination (SIGKILL!!!)")
      ptyProcess.destroyForcibly()
    }
  }
}

private suspend fun terminateRemotePosixProcess(process: TerminalProcessHolder) {
  check(process.eelApi.platform.isPosix) { "Thin function is expected to be called only for posix process, but was: $process" }
  val ptyProcess = process.ptyProcess

  val shellPid = process.eelProcess.pid.value
  LOG.debug { "Sending SIGHUP to ${processInfo(process)}" }
  val killProcess = try {
    withTimeout(2.seconds) {
      process.eelApi.exec.spawnProcess("kill").args("-HUP", shellPid.toString()).eelIt()
    }
  }
  catch (e: ExecuteProcessException) {
    throw LocalTtyConnectorClosingException("Failed to send SIGHUP to ${processInfo(process)}", e)
  }
  catch (e: EelUnavailableException) {
    throw LocalTtyConnectorClosingException("Cannot send SIGHUP to ${processInfo(process)}: the environment is unavailable", e)
  }
  catch (_: TimeoutCancellationException) {
    throw LocalTtyConnectorClosingException("Failed to send SIGHUP to ${processInfo(process)}: timeout exceeded")
  }

  if (ptyProcess.awaitExit(5.seconds) == null) {
    val killProcessResult = try {
      withTimeoutOrNull(1.seconds) {
        killProcess.awaitProcessResult()
      }
    }
    catch (_: EelUnavailableException) {
      null
    }
    catch (e: SafeDeferred.FailedDeferred) {
      if (e.cause !is EelUnavailableException) throw e
      null
    }
    if (ptyProcess.isAlive) {
      LOG.warn("${processInfo(process)} hasn't been terminated by SIGHUP, performing forceful termination (SIGKILL!!!)\n" +
               "\"kill -HUP $shellPid\" => ${killProcessResult?.stringify()}")
      ptyProcess.destroyForcibly()
    }
  }
}

/**
 * Workaround for the ConPTY issue [#15373](https://github.com/microsoft/terminal/issues/15373)
 * which was fixed in Windows Terminal 1.22.
 * Even though this version is bundled with IDE, ConPTY can be loaded from the OS.
 *
 * See also [workaround discussion](https://github.com/microsoft/terminal/discussions/19030).
 */
private fun TerminalProcessHolder.sendInterruptToWinConPtyProcess() {
  val outputStream = ptyProcess.outputStream
  if (outputStream != null && ptyProcess.isAlive) {
    try {
      // ConPTY will process `0x03` and raise `CTRL_C_EVENT`.
      // This will hopefully terminate the whole process hierarchy of running user command,
      // which is a must for commands like `npm run dev`.
      outputStream.write(Ascii.ETX.toInt())
      outputStream.flush()
    }
    catch (e: IOException) {
      LOG.warn("Failed to send Ctrl+C to ${ptyProcess.javaClass.getSimpleName()}, alive:${ptyProcess.isAlive}", e)
    }
  }
}

/**
 * @return The exit value of the process if it exits within the timeout or null otherwise.
 */
private suspend fun Process.awaitExit(timeout: Duration): Int? {
  return withTimeoutOrNull(timeout) {
    this@awaitExit.awaitExit()
  }
}

private fun processInfo(process: TerminalProcessHolder): String {
  return "${process.ptyProcess::class.java.name}(${process.eelProcess.pid.value})"
}

private fun EelProcessExecutionResult.stringify(): String {
  return "(exitCode=$exitCode, stdout=$stdoutString, stderr=$stderrString)"
}

@ApiStatus.Internal
class LocalTtyConnectorClosingException(
  message: String,
  cause: Throwable? = null,
) : IllegalStateException(message, cause)

private val LOG: Logger = Logger.getInstance(LocalTerminalTtyConnector::class.java)
