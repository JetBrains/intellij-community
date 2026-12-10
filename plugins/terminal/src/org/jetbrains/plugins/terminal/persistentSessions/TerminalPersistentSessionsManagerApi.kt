// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.terminal.persistentSessions

// @spec community/plugins/terminal/openspec/specs/persistent-sessions/spec.md

import com.intellij.platform.ide.productMode.IdeProductMode
import com.intellij.platform.project.ProjectId
import com.intellij.platform.rpc.lite.LiteRemoteApiProviderService
import com.intellij.platform.util.annotations.paths.OsPath
import fleet.rpc.RemoteApi
import fleet.rpc.Rpc
import fleet.rpc.remoteApiDescriptor
import kotlinx.serialization.Serializable
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.plugins.terminal.LocalTerminalDirectRunner
import org.jetbrains.plugins.terminal.session.impl.dto.TerminalGridGeometryDto
import org.jetbrains.plugins.terminal.session.toTermSize
import org.jetbrains.plugins.terminal.startup.TerminalProcessType

/**
 * Starts, finds and ends the persistent sessions of a project.
 *
 * A persistent session is a process on the backend, together with an emulator that parses all output of the process.
 * The session continues to run when the client disconnects. It ends when its process exits or when the backend project closes.
 * A project that is not open has no sessions.
 */
@ApiStatus.Internal
@Rpc
interface TerminalPersistentSessionsManagerApi : RemoteApi<Unit> {
  /**
   * Starts the process of a new session with [id]. If a session with [id] runs or starts already, returns it and starts nothing.
   * The cancellation of the call does not stop the start.
   *
   * @throws IllegalStateException if the project is not open.
   */
  suspend fun startSession(
    projectId: ProjectId,
    id: TerminalPersistentSessionId,
    options: TerminalPersistentSessionStartOptions,
  ): TerminalPersistentSessionInfo

  /** Waits for a start in progress. Returns null when no session with [id] runs in the project. */
  suspend fun getSession(projectId: ProjectId, id: TerminalPersistentSessionId): TerminalPersistentSessionInfo?

  /**
   * Ends the process of the session with [id], and removes the session at once. Does nothing for an unknown [id].
   * For a start in progress, ends the process after the start.
   */
  suspend fun terminateSession(projectId: ProjectId, id: TerminalPersistentSessionId)

  companion object {
    /** @throws IllegalStateException in IJ Light mode, as [TerminalPersistentSessionApi.getInstance] does. */
    suspend fun getInstance(): TerminalPersistentSessionsManagerApi {
      check(!IdeProductMode.isLight) { "Persistent terminal sessions need a backend, and the Light mode has none" }
      return LiteRemoteApiProviderService.awaitConnectionAndResolve(remoteApiDescriptor<TerminalPersistentSessionsManagerApi>())
    }
  }
}

/** The id of a persistent session. The client makes it. */
@ApiStatus.Internal
@Serializable
data class TerminalPersistentSessionId(val uid: String) {
  override fun toString(): String = uid
}

/** The values that the backend needs to start the process of a persistent session. */
@ApiStatus.Internal
@Serializable
data class TerminalPersistentSessionStartOptions(
  /** The command with its arguments. The paths in it are native paths on the backend machine. */
  val shellCommand: List<String>,
  /** The native path on the backend machine, without the Eel prefix. */
  val workingDirectory: @OsPath String,
  val envVariables: Map<String, String>,
  val processType: TerminalProcessType,
  /** The size of the PTY and of the emulator at the start. */
  val geometry: TerminalGridGeometryDto,
  /** The scrollback limit of the emulator of the session. A snapshot carries it to the emulator of the client. */
  val maxScrollbackBytes: Int,
)

/** Formats the options for a log in the format of [LocalTerminalDirectRunner], and masks the secret variables. */
@ApiStatus.Internal
fun TerminalPersistentSessionStartOptions.toLogString(envDiff: Boolean): String {
  val termSize = geometry.gridSize.toTermSize()
  return LocalTerminalDirectRunner.stringifyStartOptions(shellCommand, workingDirectory, termSize, envVariables, envDiff)
}

@ApiStatus.Internal
@Serializable
data class TerminalPersistentSessionInfo(
  val id: TerminalPersistentSessionId,
  /** The options of the start of the session. */
  val options: TerminalPersistentSessionStartOptions,
  val processId: Long,
  val isWinConPty: Boolean,
)
