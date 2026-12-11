// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.terminal

import org.jetbrains.plugins.terminal.session.impl.dto.TerminalProgressStateDto
import com.intellij.platform.eel.EelDescriptor
import kotlinx.coroutines.flow.Flow
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.plugins.terminal.persistentSessions.TerminalShellIntegrationState
import org.jetbrains.plugins.terminal.session.impl.dto.TerminalGridGeometryDto
import kotlin.time.Duration

/**
 * The connection of a terminal session to its process: the output, the input and the process facts.
 */
@ApiStatus.Internal
interface TerminalProcessConnector {
  val processInfo: TerminalProcessInfo

  /**
   * The output of the process. Cold: each collection starts to read the process.
   * Collect it in one coroutine at a time, on a dispatcher that allows blocking calls.
   */
  val output: Flow<TerminalProcessOutput>

  /** Can block. */
  fun write(bytes: ByteArray)

  /** Can block. */
  fun resize(geometry: TerminalGridGeometryDto)

  /** Tells the process side that the user cleared the history. */
  fun clearBuffer()

  /**
   * Terminates the process in the background, and does not wait for the termination. Only the first call terminates it.
   * A cancellation of the caller does not stop the termination. See [TerminalProcessTerminator].
   */
  fun close()

  /** Waits up to [timeout] for the termination of [close]. Returns false at the timeout. Then the termination continues. */
  suspend fun awaitClosed(timeout: Duration): Boolean
}

/** An item of [TerminalProcessConnector.output]. */
@ApiStatus.Internal
sealed interface TerminalProcessOutput {
  data class Text(val text: String) : TerminalProcessOutput

  /**
   * Replaces the whole terminal state. The [bytes] come from `TerminalEmulator.encodeSnapshot`, and [shellIntegration] is the shell
   * integration state at the same point. [progress] carries the report that the binary snapshot omits.
   * Only a connector with a persistent process emits it (see [TerminalProcessInfo.isPersistent]).
   */
  class Snapshot(
    val bytes: ByteArray,
    val shellIntegration: TerminalShellIntegrationState,
    val progress: TerminalProgressStateDto = TerminalProgressStateDto(),
  ) : TerminalProcessOutput
}

@ApiStatus.Internal
interface TerminalProcessInfo {
  /** The Eel environment where the process runs. */
  val eelDescriptor: EelDescriptor

  val processId: Long

  val isWinConPty: Boolean

  /**
   * True when the process stores the state of the terminal emulation itself, and can run without a client.
   * Then it can emit a [TerminalProcessOutput.Snapshot] on a new [TerminalProcessConnector.output] collection,
   * and the close of the client project does not end it.
   */
  val isPersistent: Boolean

  suspend fun hasRunningCommands(): Boolean

  /** The working directory from the OS, for the tracker without shell integration. */
  suspend fun currentWorkingDirectory(): String?
}
