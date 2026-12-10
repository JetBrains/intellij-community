// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.terminal

// @spec community/plugins/terminal/openspec/specs/persistent-sessions/spec.md

import com.intellij.platform.eel.EelDescriptor
import com.jediterm.terminal.TtyConnector
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.plugins.terminal.arrangement.ProcessInfoUtil
import org.jetbrains.plugins.terminal.session.impl.dto.TerminalGridGeometryDto
import org.jetbrains.plugins.terminal.session.toTermSize
import org.jetbrains.plugins.terminal.util.CONNECTOR_CLOSING_TIMEOUT
import org.jetbrains.plugins.terminal.util.closeAndWaitFor
import java.nio.charset.StandardCharsets
import kotlin.time.Duration

/**
 * The [TerminalProcessConnector] of a process that the IDE starts through Eel.
 * It reads and writes the process through [ttyConnector]. The process does not survive the exit of the IDE that starts it.
 */
@ApiStatus.Internal
class TerminalEelProcessConnector(
  /** TODO: get rid of TtyConnector and use [TerminalProcessHolder] directly? */
  val ttyConnector: TtyConnector,
  override val processInfo: TerminalProcessInfo,
) : TerminalProcessConnector {
  private val terminator = TerminalProcessTerminator(processName(ttyConnector)) {
    val exitCode = ttyConnector.closeAndWaitFor(CONNECTOR_CLOSING_TIMEOUT)
    if (exitCode != null) "the process exited with the code $exitCode" else "the process did not exit"
  }

  override val output: Flow<TerminalProcessOutput> = flow {
    val buffer = CharArray(4096)
    while (true) {
      // Blocks until the process prints or exits. A cancellation does not stop it.
      val count = ttyConnector.read(buffer, 0, buffer.size)
      if (count <= 0) break // EOF
      emit(TerminalProcessOutput.Text(String(buffer, 0, count)))
    }
  }

  override fun write(bytes: ByteArray) {
    ttyConnector.write(bytes)
  }

  override fun resize(geometry: TerminalGridGeometryDto) {
    ttyConnector.resize(geometry.gridSize.toTermSize())
  }

  override fun clearBuffer() {
    // No action required
  }

  override fun close() {
    terminator.terminate()
  }

  override suspend fun awaitClosed(timeout: Duration): Boolean = terminator.await(timeout)

  /** Waits for the exit of the process and returns its exit code. Call it after the end of [output]. */
  suspend fun awaitExit(): Int = withContext(Dispatchers.IO) { ttyConnector.waitFor() }

  override fun toString(): String {
    return "TerminalEelProcessConnector(ttyConnector=$ttyConnector)"
  }

  companion object {
    /** Wraps a process of [startProcess], as [LocalTerminalDirectRunner.createTtyConnector] does. */
    fun create(processHolder: TerminalProcessHolder): TerminalEelProcessConnector {
      val ttyConnector = LocalTerminalTtyConnector(processHolder, StandardCharsets.UTF_8)
      return TerminalEelProcessConnector(ttyConnector, TerminalEelProcessInfo(ttyConnector))
    }
  }
}

private fun processName(ttyConnector: TtyConnector): String {
  val processId = (ttyConnector.original as? LocalTerminalTtyConnector)?.processHolder?.eelProcess?.pid?.value
  return if (processId != null) "the Eel process $processId" else "the process of $ttyConnector"
}

@ApiStatus.Internal
class TerminalEelProcessInfo(private val ttyConnector: LocalTerminalTtyConnector) : TerminalProcessInfo {
  override val eelDescriptor: EelDescriptor
    get() = ttyConnector.eelDescriptor

  override val processId: Long
    get() = ttyConnector.processHolder.eelProcess.pid.value

  override val isWinConPty: Boolean
    get() = ttyConnector.isWinConPty()

  override val isPersistent: Boolean
    get() = false

  override suspend fun hasRunningCommands(): Boolean {
    return withContext(Dispatchers.IO) {
      // The cast selects the overload that is not deprecated.
      TerminalUtil.hasRunningCommands(ttyConnector as TtyConnector)
    }
  }

  override suspend fun currentWorkingDirectory(): String? {
    return ProcessInfoUtil.getInstance().getCurrentWorkingDirectory(ttyConnector.process)
  }

  override fun toString(): String {
    return "TerminalEelProcessInfo(ttyConnector=$ttyConnector)"
  }
}
