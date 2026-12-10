// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.frontend.session.persistentSessions

// @spec community/plugins/terminal/openspec/specs/persistent-sessions/spec.md

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.openapi.diagnostic.debug
import com.intellij.openapi.diagnostic.logger
import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.project.ProjectId
import fleet.rpc.client.durable
import fleet.rpc.core.Blob
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import org.jetbrains.plugins.terminal.TerminalProcessConnector
import org.jetbrains.plugins.terminal.TerminalProcessInfo
import org.jetbrains.plugins.terminal.TerminalProcessOutput
import org.jetbrains.plugins.terminal.TerminalProcessTerminator
import org.jetbrains.plugins.terminal.persistentSessions.TerminalPersistentAttachOptions
import org.jetbrains.plugins.terminal.persistentSessions.TerminalPersistentSessionApi
import org.jetbrains.plugins.terminal.persistentSessions.TerminalPersistentSessionId
import org.jetbrains.plugins.terminal.persistentSessions.TerminalPersistentSessionInfo
import org.jetbrains.plugins.terminal.persistentSessions.TerminalPersistentSessionInputEvent
import org.jetbrains.plugins.terminal.persistentSessions.TerminalPersistentSessionOutputEvent
import org.jetbrains.plugins.terminal.persistentSessions.TerminalPersistentSessionsManagerApi
import org.jetbrains.plugins.terminal.persistentSessions.toLogString
import org.jetbrains.plugins.terminal.session.impl.dto.TerminalGridGeometryDto
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration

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
   * `Write`, `Resize` and `ClearBuffer` keep their order in it.
   * The capacity is a buffer for a lost connection. When it is full, the oldest input drops, so the last keys of the user stay.
   */
  private val input = Channel<TerminalPersistentSessionInputEvent>(INPUT_CAPACITY, BufferOverflow.DROP_OLDEST, ::onInputDropped)

  /** True from the first dropped input until the forwarder takes all buffered input. */
  private val isDroppingInput = AtomicBoolean(false)

  /** True when a dropped input was a resize. Then the forwarder sends the current size after the buffered input. */
  @Volatile
  private var isResizeDropped: Boolean = false

  /**
   * The input that the forwarder took from [input] and did not send, because its attach ended. The next forwarder sends it first.
   * Only the forwarders use it, and they do not overlap: `durable` waits for the forwarder of an attach before the next attach.
   */
  private var unsentInput: TerminalPersistentSessionInputEvent? = null

  /** The size for the next attach. */
  @Volatile
  private var geometry: TerminalGridGeometryDto = initialGeometry

  /** True after `Exited` or a null flow or channel: the process exited, or another attach took the session. */
  @Volatile
  private var exited: Boolean = false

  private val terminator = persistentSessionTerminator(projectId, id, "the persistent session $id with the process ${info.processId}") { exited }

  override val output: Flow<TerminalProcessOutput> = flow {
    while (true) {
      attach()
      if (exited) break
      LOG.info("The backend detached the client from the persistent session $id, because it took no output in time. Attaching again")
    }
  }

  private suspend fun FlowCollector<TerminalProcessOutput>.attach() {
    // durable attaches again after a lost connection. It retries only an RpcClientException, and it spins on UnresolvedServiceException.
    // So the body collects the flow: a failure of the collection retries too.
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
          while (true) {
            val event = unsentInput ?: nextInput()
            unsentInput = event
            remoteInput.send(event)
            unsentInput = null
          }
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

  /** Takes the next input for the forwarder. When [input] is empty, the drop of input ends. */
  private suspend fun nextInput(): TerminalPersistentSessionInputEvent {
    input.tryReceive().getOrNull()?.let { return it }
    isDroppingInput.set(false)
    if (isResizeDropped) {
      isResizeDropped = false
      return TerminalPersistentSessionInputEvent.Resize(geometry)
    }
    return input.receive()
  }

  /**
   * Called for an input that the backend does not get: the oldest input of a full [input],
   * or an input that the forwarder took when its attach ended.
   */
  private fun onInputDropped(event: TerminalPersistentSessionInputEvent) {
    if (exited) return
    if (event is TerminalPersistentSessionInputEvent.Resize) isResizeDropped = true
    if (isDroppingInput.compareAndSet(false, true)) {
      LOG.warn("The backend does not take the input of the persistent session $id in time. The oldest input drops, " +
               "and the last $INPUT_CAPACITY items stay")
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

  /** Ends the persistent session. Ends nothing after `Exited`, so that the close of a tab does not end the process of another attach. */
  override fun close() {
    terminator.terminate()
  }

  override suspend fun awaitClosed(timeout: Duration): Boolean = terminator.await(timeout)

  override fun toString(): String {
    return "TerminalPersistentProcessConnector(id=$id)"
  }
}

/** Ends the persistent session with [id], and does not wait for the end. */
internal fun terminatePersistentSession(projectId: ProjectId, id: TerminalPersistentSessionId) {
  persistentSessionTerminator(projectId, id, "the persistent session $id") { false }.terminate()
}

/** [name] names the session in the log. [isExited] is true after `Exited`. Then the terminator ends nothing. */
private fun persistentSessionTerminator(
  projectId: ProjectId,
  id: TerminalPersistentSessionId,
  name: String,
  isExited: () -> Boolean,
): TerminalProcessTerminator = TerminalProcessTerminator(name) {
  if (isExited()) return@TerminalProcessTerminator "nothing to terminate, because the process exited or another client took the session"
  // The application scope outlives the tab, so the call can wait for a lost connection.
  durable { TerminalPersistentSessionsManagerApi.getInstance().terminateSession(projectId, id) }
  "the backend ends the process"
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

  override val isPersistent: Boolean = true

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

private const val INPUT_CAPACITY: Int = 1000
