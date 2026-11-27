// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.frontend.session.persistentSessions

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.openapi.diagnostic.debug
import com.intellij.openapi.diagnostic.logger
import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.project.ProjectId
import fleet.rpc.client.durable
import fleet.rpc.core.Blob
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import org.jetbrains.plugins.terminal.TerminalProcessConnector
import org.jetbrains.plugins.terminal.TerminalProcessInfo
import org.jetbrains.plugins.terminal.TerminalProcessOutput
import org.jetbrains.plugins.terminal.persistentSessions.TerminalPersistentAttachOptions
import org.jetbrains.plugins.terminal.persistentSessions.TerminalPersistentSessionApi
import org.jetbrains.plugins.terminal.persistentSessions.TerminalPersistentSessionId
import org.jetbrains.plugins.terminal.persistentSessions.TerminalPersistentSessionInfo
import org.jetbrains.plugins.terminal.persistentSessions.TerminalPersistentSessionInputEvent
import org.jetbrains.plugins.terminal.persistentSessions.TerminalPersistentSessionOutputEvent
import org.jetbrains.plugins.terminal.persistentSessions.TerminalPersistentSessionsManagerApi
import org.jetbrains.plugins.terminal.persistentSessions.toLogString
import org.jetbrains.plugins.terminal.session.impl.dto.TerminalGridGeometryDto
import org.jetbrains.plugins.terminal.util.terminalApplicationScope
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The [TerminalProcessConnector] of a persistent session. The backend owns the process, and the connector reads and writes it over RPC.
 *
 * Each collection of [output] attaches to the persistent session, and each attach starts with a snapshot when the backend can take it.
 * The backend ends the attach of a client that takes no output in time, with no `Exited`. Then the connector attaches again.
 * The end of a collection detaches the client, and the process continues to run. [close] ends the process.
 * A null flow or channel of the API means that the backend has no such session. Then the connector ends as at `Exited`.
 */
internal class TerminalPersistentProcessConnector(
  private val projectId: ProjectId,
  info: TerminalPersistentSessionInfo,
  eelDescriptor: EelDescriptor,
  initialGeometry: TerminalGridGeometryDto,
) : TerminalProcessConnector {
  private val id: TerminalPersistentSessionId = info.id

  override val processInfo: TerminalProcessInfo = PersistentProcessInfo(projectId, info, eelDescriptor)

  /**
   * The input of all attaches. The forwarder of the current attach sends it to the backend.
   * Uses a limited capacity as a buffer for cases when connection drops.
   */
  private val input = Channel<TerminalPersistentSessionInputEvent>(1000)

  /** The size for the next attach. */
  @Volatile
  private var geometry: TerminalGridGeometryDto = initialGeometry

  /** True after `Exited` or a null flow or channel: the process exited, or another attach took the session. */
  @Volatile
  private var exited: Boolean = false

  private val closeRequested = AtomicBoolean(false)

  override val output: Flow<TerminalProcessOutput> = flow {
    while (true) {
      attach()
      if (exited) break
      LOG.info("The backend detached the client from the persistent session $id, because it took no output in time. Attaching again")
    }
  }

  private suspend fun FlowCollector<TerminalProcessOutput>.attach() {
    // durable attaches again after a lost connection.
    durable {
      // After `Exited`, an attach again would take the session from its new owner.
      if (exited) return@durable
      val api = TerminalPersistentSessionApi.getInstance()
      val remoteInput = api.getInputChannel(projectId, id)
      if (remoteInput == null) {
        LOG.info("The backend has no persistent session $id")
        exited = true
        return@durable
      }
      // Not on the read dispatcher: an emission below can block its only thread, and the input must still go out.
      // ATOMIC: the backend forwards the channel until the client closes it, so the finally block must run.
      val forwarding = launch(Dispatchers.Default, start = CoroutineStart.ATOMIC) {
        try {
          for (event in input) remoteInput.send(event)
        }
        finally {
          remoteInput.close()
        }
      }
      val attachGeometry = geometry
      LOG.info("Attaching to the persistent session $id at ${attachGeometry.gridSize}")
      try {
        val remoteOutput = api.getOutputFlow(projectId, id, TerminalPersistentAttachOptions(attachGeometry))
        if (remoteOutput == null) {
          LOG.info("The backend has no persistent session $id")
          exited = true
          return@durable
        }
        remoteOutput.collect { event ->
          when (event) {
            is TerminalPersistentSessionOutputEvent.Snapshot -> {
              LOG.debug { "Got a snapshot of ${event.bytes.bytes.size} bytes of the persistent session $id" }
              resizeAfterAttach(attachGeometry)
              emit(TerminalProcessOutput.Snapshot(event.bytes.bytes, event.shellIntegration))
            }
            TerminalPersistentSessionOutputEvent.SnapshotFailed -> {
              // The backend logs the cause.
              LOG.warn("The backend failed to take a snapshot of the persistent session $id. The terminal keeps its state")
              resizeAfterAttach(attachGeometry)
            }
            is TerminalPersistentSessionOutputEvent.Output -> emit(TerminalProcessOutput.Text(event.text))
            is TerminalPersistentSessionOutputEvent.Exited -> {
              val exitCode = event.exitCode
              if (exitCode != null) {
                LOG.info("The process of the persistent session $id exited with the code $exitCode")
              }
              else LOG.info("Another client took the persistent session $id")
              exited = true
            }
          }
        }
      }
      finally {
        forwarding.cancel()
      }
    }
  }

  /** A resize after the read of [attachGeometry] can reach the backend before the attach, and the attach sets the old size. */
  private fun resizeAfterAttach(attachGeometry: TerminalGridGeometryDto) {
    val currentGeometry = geometry
    if (currentGeometry != attachGeometry) {
      LOG.debug { "Sending the size ${currentGeometry.gridSize} to the persistent session $id after the attach" }
      input.trySend(TerminalPersistentSessionInputEvent.Resize(currentGeometry))
    }
  }

  override fun write(bytes: ByteArray) {
    input.trySend(TerminalPersistentSessionInputEvent.Write(Blob(bytes)))
  }

  override fun resize(geometry: TerminalGridGeometryDto) {
    this.geometry = geometry
    input.trySend(TerminalPersistentSessionInputEvent.Resize(geometry))
  }

  override fun clearBuffer() {
    input.trySend(TerminalPersistentSessionInputEvent.ClearBuffer)
  }

  /**
   * Ends the persistent session, and does not wait for the end. Does nothing after `Exited`, so that the close of a tab
   * does not end the process of another attach. Does nothing at a second call.
   */
  override fun close() {
    if (exited || !closeRequested.compareAndSet(false, true)) return
    LOG.info("Ending the persistent session $id")
    terminatePersistentSession(projectId, id)
  }

  override fun toString(): String {
    return "TerminalPersistentProcessConnector(id=$id)"
  }
}

/** Ends the persistent session with [id] in the terminal application scope, and does not wait for the end. */
internal fun terminatePersistentSession(projectId: ProjectId, id: TerminalPersistentSessionId) {
  terminalApplicationScope().launch {
    try {
      // The application scope outlives the tab, so the call can wait for a lost connection.
      durable { TerminalPersistentSessionsManagerApi.getInstance().terminateSession(projectId, id) }
    }
    catch (e: Exception) {
      rethrowControlFlowException(e)
      LOG.warn("Failed to end the persistent session $id", e)
    }
  }
}

private class PersistentProcessInfo(
  private val projectId: ProjectId,
  private val info: TerminalPersistentSessionInfo,
  override val eelDescriptor: EelDescriptor,
) : TerminalProcessInfo {
  override val processId: Long
    get() = info.processId

  override val isWinConPty: Boolean
    get() = info.isWinConPty

  override val isStateful: Boolean = true

  override suspend fun hasRunningCommands(): Boolean {
    return try {
      TerminalPersistentSessionApi.getInstance().hasRunningCommands(projectId, info.id)
    }
    catch (e: Exception) {
      rethrowControlFlowException(e)
      LOG.warn("Failed to check the running commands of the persistent session ${info.id}", e)
      false
    }
  }

  override suspend fun currentWorkingDirectory(): String? {
    return try {
      TerminalPersistentSessionApi.getInstance().getCurrentWorkingDirectory(projectId, info.id)
    }
    catch (e: Exception) {
      rethrowControlFlowException(e)
      LOG.warn("Failed to get the working directory of the persistent session ${info.id}", e)
      null
    }
  }

  override fun toString(): String {
    return "PersistentProcessInfo(id=${info.id}, processId=${info.processId}, eelDescriptor=$eelDescriptor, " +
           "${info.options.toLogString(envDiff = false)})"
  }
}

private val LOG = logger<TerminalPersistentProcessConnector>()
