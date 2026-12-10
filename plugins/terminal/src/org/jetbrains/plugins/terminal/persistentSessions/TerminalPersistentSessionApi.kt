// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.terminal.persistentSessions

// @spec community/plugins/terminal/openspec/specs/persistent-sessions/spec.md

import com.intellij.platform.ide.productMode.IdeProductMode
import com.intellij.platform.project.ProjectId
import com.intellij.platform.rpc.lite.LiteRemoteApiProviderService
import fleet.rpc.RemoteApi
import fleet.rpc.Rpc
import fleet.rpc.core.Blob
import fleet.rpc.remoteApiDescriptor
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.plugins.terminal.session.impl.dto.TerminalGridGeometryDto

/**
 * The output, the input and the queries of one persistent session (see [TerminalPersistentSessionsManagerApi]).
 *
 * For an unknown id, each call answers with null or false.
 */
@ApiStatus.Internal
@Rpc
interface TerminalPersistentSessionApi : RemoteApi<Unit> {
  /**
   * Attaches to the session when the collection of the flow starts. Returns null for an unknown id.
   *
   * The flow starts with one [TerminalPersistentSessionOutputEvent.Snapshot] of the session state at the size of [options],
   * or with [TerminalPersistentSessionOutputEvent.SnapshotFailed]. Then it carries the output of the process after the snapshot.
   * [TerminalPersistentSessionOutputEvent.Exited] is the last item.
   * A new attach ends the flow of the previous attach with it too.
   * A flow can end with only [TerminalPersistentSessionOutputEvent.Exited], for example when the process exits before the collection.
   * The flow of a client that takes no output in time ends with no `Exited`.
   * The end of the collection detaches the client, and the process continues to run.
   */
  suspend fun getOutputFlow(
    projectId: ProjectId,
    id: TerminalPersistentSessionId,
    options: TerminalPersistentAttachOptions,
  ): Flow<TerminalPersistentSessionOutputEvent>?

  /**
   * Returns a new channel for each call, because the RPC closes the channel when the client disconnects.
   * The session handles the items of one channel in their order.
   * Returns null for an unknown id.
   */
  suspend fun getInputChannel(
    projectId: ProjectId,
    id: TerminalPersistentSessionId,
  ): SendChannel<TerminalPersistentSessionInputEvent>?

  /** Returns false for an unknown id. */
  suspend fun hasRunningCommands(projectId: ProjectId, id: TerminalPersistentSessionId): Boolean

  /** The working directory of the process from the OS. Returns null for an unknown id. */
  suspend fun getCurrentWorkingDirectory(projectId: ProjectId, id: TerminalPersistentSessionId): String?

  companion object {
    /**
     * @throws IllegalStateException in IJ Light mode. There `LiteRemoteApiProviderService.awaitConnectionAndResolve` waits with no end.
     */
    suspend fun getInstance(): TerminalPersistentSessionApi {
      check(!IdeProductMode.isLight) { "Persistent terminal sessions need a backend, and the Light mode has none" }
      return LiteRemoteApiProviderService.awaitConnectionAndResolve(remoteApiDescriptor<TerminalPersistentSessionApi>())
    }
  }
}

/** The options of one attach to a persistent session. */
@ApiStatus.Internal
@Serializable
data class TerminalPersistentAttachOptions(
  /** The size of the emulator of the client. The session resizes its emulator and the PTY to it before the snapshot. */
  val geometry: TerminalGridGeometryDto,
)

@ApiStatus.Internal
@Serializable
sealed interface TerminalPersistentSessionOutputEvent {
  /**
   * The whole state of the emulator of the session, from `TerminalEmulator.encodeSnapshot`, and the shell integration state at the same
   * point. One item, with no chunks.
   */
  @Serializable
  data class Snapshot(val bytes: Blob, val shellIntegration: TerminalShellIntegrationState) : TerminalPersistentSessionOutputEvent

  /** Comes in place of [Snapshot] when the emulator of the session fails to encode. The client keeps its own terminal state. */
  @Serializable
  data object SnapshotFailed : TerminalPersistentSessionOutputEvent

  @Serializable
  data class Output(val text: String) : TerminalPersistentSessionOutputEvent

  /** The last item: the process exited with [exitCode], or [exitCode] is null and the session has no process for this client. */
  @Serializable
  data class Exited(val exitCode: Int?) : TerminalPersistentSessionOutputEvent
}

/**
 * The OSC 1341 commands that set the shell integration state, as the emulator of a persistent session got them. A snapshot carries no
 * shell integration state, so the client applies these commands after the snapshot. Each command is a list of the arguments after
 * `1341`, as `TerminalCustomCommandListener` gets them.
 */
@ApiStatus.Internal
@Serializable
data class TerminalShellIntegrationState(
  /** The last `initialized` command. Null when the shell integration did not start. */
  val initialized: List<String>? = null,
  val aliasesReceived: List<String>? = null,
  /**
   * The commands of the current command block, in their order: `prompt_started`, `prompt_finished` and `command_started`.
   * Empty before the first prompt and after `command_finished`.
   */
  val currentBlock: List<List<String>> = emptyList(),
  val lastCommandFinished: List<String>? = null,
)

@ApiStatus.Internal
@Serializable
sealed interface TerminalPersistentSessionInputEvent {
  /** Writes [bytes] to the PTY. */
  @Serializable
  data class Write(val bytes: Blob) : TerminalPersistentSessionInputEvent

  /** Resizes the emulator of the session and the PTY. */
  @Serializable
  data class Resize(val geometry: TerminalGridGeometryDto) : TerminalPersistentSessionInputEvent

  /** Clears the screen and the history of the emulator of the session, but only on the primary screen. The PTY gets nothing. */
  @Serializable
  data object ClearBuffer : TerminalPersistentSessionInputEvent
}
