// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.backend.persistentSessions

// @spec community/plugins/terminal/openspec/specs/persistent-sessions/spec.md

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.openapi.diagnostic.debug
import com.intellij.openapi.diagnostic.logger
import com.intellij.platform.eel.path.EelPath
import com.intellij.platform.eel.provider.LocalEelDescriptor
import com.intellij.terminal.emulator.CellPixelSize
import com.intellij.terminal.emulator.TerminalGridGeometry
import com.intellij.terminal.emulator.TerminalSize
import com.intellij.util.TimeoutUtil
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.plugins.terminal.TerminalEelProcessConnector
import org.jetbrains.plugins.terminal.TerminalProcessOutput
import org.jetbrains.plugins.terminal.persistentSessions.TerminalPersistentSessionId
import org.jetbrains.plugins.terminal.persistentSessions.TerminalPersistentSessionInfo
import org.jetbrains.plugins.terminal.persistentSessions.TerminalPersistentSessionInputEvent
import org.jetbrains.plugins.terminal.persistentSessions.TerminalPersistentSessionOutputEvent
import org.jetbrains.plugins.terminal.persistentSessions.TerminalPersistentSessionStartOptions
import org.jetbrains.plugins.terminal.persistentSessions.toLogString
import org.jetbrains.plugins.terminal.session.TerminalGridSize
import org.jetbrains.plugins.terminal.session.impl.dto.TerminalGridGeometryDto
import org.jetbrains.plugins.terminal.session.toTermSize
import org.jetbrains.plugins.terminal.startProcess
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * A shell process on the backend and its mirror: an emulator that parses all output of the process.
 *
 * A client attaches through [outputFlow]. It gets a snapshot of the mirror and then the output after the snapshot.
 * The output goes only to the last attach. Without an attach, the session reads the process into the mirror only.
 * The session reads the process from the first attach, so the PTY keeps the output until then.
 */
internal class TerminalPersistentSession private constructor(
  val id: TerminalPersistentSessionId,
  private val options: TerminalPersistentSessionStartOptions,
  /** The session reads, writes, resizes and ends the process only through it. */
  private val connector: TerminalEelProcessConnector,
  /** Guarded by [mutex]. The session closes it at the exit of the process. */
  private val mirror: TerminalMirrorEmulatorHolder,
  /** The read loop and the input forwarders run in this scope. */
  private val coroutineScope: CoroutineScope,
  /** Called once at the exit of the process. */
  private val onTerminated: (TerminalPersistentSession) -> Unit,
) {
  val info: TerminalPersistentSessionInfo = TerminalPersistentSessionInfo(
    id = id,
    options = options,
    processId = connector.processInfo.processId,
    isWinConPty = connector.processInfo.isWinConPty,
  )

  // The read blocks its thread for the whole session, so it must not hold a permit of the shared Dispatchers.IO limit.
  private val readDispatcher = Dispatchers.IO.limitedParallelism(1, "TerminalPersistentSession read loop")

  // A PTY write or resize can block with no bound, for example when the process does not read its input.
  // So the input has its own view too, and it does not wait for the read loop.
  private val inputDispatcher = Dispatchers.IO.limitedParallelism(1, "TerminalPersistentSession input")

  private val mutex = Mutex()

  /**
   * The attach of the last flow of [outputFlow], until that flow ends or the process exits. Guarded by [mutex].
   * It can be an ended attach: the flow of a client that is gone can wait in `emit` until its RPC call ends.
   */
  private var currentAttach: Attach? = null

  /** True after the exit of the process. Written under [mutex]. */
  @Volatile
  private var isClosed: Boolean = false

  // Each PTY resize reads this geometry on [inputDispatcher], so the last PTY resize gives the size of the last mirror resize.
  @Volatile
  private var mirrorGeometry: TerminalGridGeometryDto = options.geometry

  /** Used only on [inputDispatcher]. */
  private var ptyGridSize: TerminalGridSize = options.geometry.gridSize

  /** True after the first failure of [mirror]. Guarded by [mutex]. */
  private var isMirrorFailureLogged: Boolean = false

  private val isReadLoopStarted = AtomicBoolean(false)
  private val isTerminating = AtomicBoolean(false)
  private val terminated = CompletableDeferred<Unit>()

  /**
   * Attaches to the session when the collection starts. See `TerminalPersistentSessionApi.getOutputFlow`.
   */
  fun outputFlow(geometry: TerminalGridGeometryDto): Flow<TerminalPersistentSessionOutputEvent> = flow {
    val attach = Attach()
    try {
      if (!attach(attach, geometry)) {
        attach.end.complete(AttachEnd.Replaced)
        emit(TerminalPersistentSessionOutputEvent.Exited(null))
        return@flow
      }
      if (emitSnapshot(attach)) {
        while (true) {
          // The output clause is the first, so the flow sends all output of the attach before the end.
          val output = select<TerminalPersistentSessionOutputEvent.Output?> {
            attach.output.onReceive { it }
            attach.end.onAwait { null }
          } ?: break
          emit(output)
        }
      }
      when (val end = attach.end.await()) {
        is AttachEnd.Exit -> emit(TerminalPersistentSessionOutputEvent.Exited(end.exitCode))
        AttachEnd.Replaced -> emit(TerminalPersistentSessionOutputEvent.Exited(null))
        // No `Exited`: the client attaches again and gets a snapshot.
        AttachEnd.Lagging -> Unit
      }
    }
    finally {
      // The end of the collection detaches the client. Then the read loop drops the output for this attach.
      if (attach.end.complete(AttachEnd.Replaced)) {
        LOG.info("The client of the persistent session $id detached")
      }
      // The collection can be cancelled already.
      withContext(NonCancellable) {
        detach(attach)
      }
    }
  }

  /** Removes [attach] from the session after its end, so that the session keeps no reference to its snapshot and output. */
  private suspend fun detach(attach: Attach) {
    mutex.withLock {
      if (currentAttach === attach) currentAttach = null
    }
  }

  /**
   * Emits the snapshot of [attach]. Returns false when the attach ends before the cut.
   * It is a separate function, so that no local variable of [outputFlow] keeps the bytes during the rest of the collection.
   */
  private suspend fun FlowCollector<TerminalPersistentSessionOutputEvent>.emitSnapshot(attach: Attach): Boolean {
    // The cut can wait for the next output. A new attach or the exit can end this attach before it.
    val snapshot = select<TerminalPersistentSessionOutputEvent?> {
      attach.snapshot.onReceive { it }
      attach.end.onAwait { null }
    } ?: return false
    emit(snapshot)
    return true
  }

  /**
   * Returns a new channel. Its forwarder handles the items in their order until the client closes the channel.
   * After the exit of the process, the forwarder drops the items.
   */
  fun createInputChannel(): SendChannel<TerminalPersistentSessionInputEvent> {
    val channel = Channel<TerminalPersistentSessionInputEvent>(Channel.BUFFERED)
    LOG.debug { "A client opened an input channel of the persistent session $id" }
    coroutineScope.launch(inputDispatcher + CoroutineName("TerminalPersistentSession input")) {
      for (event in channel) {
        try {
          handleInput(event)
        }
        catch (e: Exception) {
          rethrowControlFlowException(e)
          if (!isClosed) LOG.warn("Failed to handle ${event::class.simpleName} of the persistent session $id", e)
        }
      }
    }
    return channel
  }

  suspend fun hasRunningCommands(): Boolean = connector.processInfo.hasRunningCommands()

  suspend fun getCurrentWorkingDirectory(): String? = connector.processInfo.currentWorkingDirectory()

  /**
   * Terminates the process, and does not wait for its exit. The session ends when the read loop sees the exit.
   * The log gets [reason] with the id of the process. Only the first call terminates the process.
   */
  fun terminate(reason: String) {
    if (!isTerminating.compareAndSet(false, true)) return
    LOG.info("Terminating the process ${connector.processInfo.processId} of the persistent session $id, because $reason")
    // A session with no attach has no read loop yet. It must see the exit too.
    startReadLoop()
    connector.close()
  }

  /** Waits for the end of the session: the process exited, and the session released the mirror. */
  suspend fun awaitTermination() {
    terminated.await()
  }

  /** Makes [attach] the current attach. Returns false after the exit of the process. */
  private suspend fun attach(attach: Attach, geometry: TerminalGridGeometryDto): Boolean {
    val isCut = mutex.withLock {
      if (isClosed) return false
      // The previous attach ends here. The read loop then drops its output, so nothing waits for its client.
      val isTakeover = currentAttach?.end?.complete(AttachEnd.Replaced) == true
      LOG.info("A client attached to the persistent session $id at ${geometry.gridSize}" + if (isTakeover) ", and it ended the previous attach" else "")
      currentAttach = attach
      resizeMirror(geometry)
      tryCut(attach)
    }
    if (!isCut) {
      LOG.info("The output of the persistent session $id ends inside a sequence that a snapshot cannot carry. " +
               "The snapshot for the attach waits for the next output")
    }
    // No wait: a PTY write can block the input view until the read loop sends the output to this attach.
    coroutineScope.launch(inputDispatcher + CoroutineName("TerminalPersistentSession PTY resize")) {
      resizePty()
    }
    startReadLoop()
    return true
  }

  /** Call under [mutex]. Returns false when the mirror is inside a sequence that a snapshot cannot carry. */
  private fun tryCut(attach: Attach): Boolean {
    val snapshot = try {
      mirror.cut() ?: return false
    }
    catch (t: Throwable) {
      rethrowControlFlowException(t)
      // A cut again can fail the same way. So the attach continues without a snapshot.
      LOG.error("Failed to take a snapshot of the persistent session $id. The client keeps its terminal state", t)
      TerminalPersistentSessionOutputEvent.SnapshotFailed
    }
    if (snapshot is TerminalPersistentSessionOutputEvent.Snapshot) {
      LOG.debug { "The persistent session $id took a snapshot of ${snapshot.bytes.bytes.size} bytes" }
    }
    attach.isCut = true
    attach.snapshot.trySend(snapshot)
    return true
  }

  /** Call under [mutex]. */
  private fun resizeMirror(geometry: TerminalGridGeometryDto) {
    if (withMirror(onFailure = false) { it.resize(geometry.toEmulatorGeometry()) }) {
      LOG.debug { "The mirror of the persistent session $id gets the size ${geometry.gridSize}" }
    }
    mirrorGeometry = geometry
  }

  /** Call on [inputDispatcher]. */
  private fun resizePty() {
    val geometry = mirrorGeometry
    if (geometry.gridSize == ptyGridSize || isClosed) return
    try {
      connector.resize(geometry)
      ptyGridSize = geometry.gridSize
      LOG.debug { "The PTY of the persistent session $id has the size ${geometry.gridSize}" }
    }
    catch (e: Exception) {
      rethrowControlFlowException(e)
      LOG.warn("Failed to resize the PTY of the persistent session $id", e)
    }
  }

  private suspend fun handleInput(event: TerminalPersistentSessionInputEvent) {
    when (event) {
      is TerminalPersistentSessionInputEvent.Write -> connector.write(event.bytes.bytes)
      is TerminalPersistentSessionInputEvent.Resize -> {
        val isResized = mutex.withLock {
          if (isClosed) return@withLock false
          resizeMirror(event.geometry)
          true
        }
        if (isResized) resizePty()
      }
      TerminalPersistentSessionInputEvent.ClearBuffer -> mutex.withLock {
        if (!isClosed && withMirror(onFailure = false) { it.clearBuffer() }) {
          LOG.debug { "The persistent session $id cleared the history of its mirror" }
        }
      }
    }
  }

  private fun startReadLoop() {
    if (!isReadLoopStarted.compareAndSet(false, true)) return
    // ATOMIC: the finally block must end the session also when the scope is cancelled before the start.
    coroutineScope.launch(readDispatcher + CoroutineName("TerminalPersistentSession read loop"), start = CoroutineStart.ATOMIC) {
      var endReason = "the output of the process ended"
      try {
        connector.output.collect { output ->
          when (output) {
            is TerminalProcessOutput.Text -> onText(output.text)
            is TerminalProcessOutput.Snapshot -> error("The Eel connector sends no snapshot")
          }
        }
      }
      catch (t: Throwable) {
        endReason = if (t is CancellationException) "the read loop was cancelled" else "the read loop failed"
        rethrowControlFlowException(t)
        LOG.warn("The read loop of the persistent session $id failed", t)
      }
      finally {
        withContext(NonCancellable) {
          // Without the read loop, nothing reads the output. So the process must not continue to run.
          terminate(endReason)
          end(connector.awaitExit())
        }
      }
    }
  }

  private suspend fun onText(text: String) {
    // One hold covers the mirror write and the choice of the target. So the text is in the snapshot or in the output of the attach, once.
    val target = mutex.withLock {
      withMirror(onFailure = Unit) { it.write(text) }
      val attach = currentAttach
      if (attach != null && !attach.isCut && !attach.end.isCompleted) {
        // The text is in the mirror, so the snapshot of a successful cut has it.
        tryCut(attach)
        null
      }
      else {
        attach
      }
    }
    // Outside the mutex: a new attach must not wait while a slow client holds this send.
    if (target != null && !target.send(TerminalPersistentSessionOutputEvent.Output(text)) && target.end.complete(AttachEnd.Lagging)) {
      LOG.info("The client of the persistent session $id took no output for $LAGGING_CLIENT_TIMEOUT. Ending the attach")
    }
  }

  /**
   * Returns the result of [operation] on [mirror], or [onFailure] when the mirror fails. Call under [mutex].
   * A failure does not end the session, and the mirror takes the next output, as the emulator of the client does.
   * Logs the first failure only, because a broken mirror can fail at each output.
   */
  private inline fun <T> withMirror(onFailure: T, operation: (TerminalMirrorEmulatorHolder) -> T): T {
    return try {
      operation(mirror)
    }
    catch (t: Throwable) {
      rethrowControlFlowException(t)
      if (!isMirrorFailureLogged) {
        isMirrorFailureLogged = true
        LOG.error("The mirror of the persistent session $id failed. The session continues. The next failures go to the debug log", t)
      }
      else {
        LOG.debug("The mirror of the persistent session $id failed", t)
      }
      onFailure
    }
  }

  private suspend fun end(exitCode: Int) {
    LOG.info("The persistent session $id ended")
    // The manager forgets the session first. So a client that gets `Exited` finds no session.
    onTerminated(this)
    try {
      mutex.withLock {
        isClosed = true
        currentAttach?.end?.complete(AttachEnd.Exit(exitCode))
        currentAttach = null
        mirror.close()
      }
    }
    finally {
      terminated.complete(Unit)
    }
  }

  /** One collection of [outputFlow]. */
  private class Attach {
    /**
     * The state of the mirror at the cut, or `SnapshotFailed`. The flow takes it from the channel, so the attach does not keep the bytes.
     */
    val snapshot = Channel<TerminalPersistentSessionOutputEvent>(1)

    /** True after the cut. Guarded by the mutex of the session. */
    var isCut: Boolean = false

    /**
     * The output after the cut. The capacity is small, so a slow client stops the read loop, and the PTY gets the backpressure.
     * The wait has a limit, because the RPC call of a client that is gone can stay alive until the client connects again.
     */
    val output = Channel<TerminalPersistentSessionOutputEvent.Output>(OUTPUT_CAPACITY)

    val end = CompletableDeferred<AttachEnd>()

    /**
     * Waits while [output] is full, up to [LAGGING_CLIENT_TIMEOUT]. Returns false on timeout.
     * Drops [event] when the attach ends, so the read loop does not wait for an ended attach.
     */
    suspend fun send(event: TerminalPersistentSessionOutputEvent.Output): Boolean {
      val isDone = withTimeoutOrNull(LAGGING_CLIENT_TIMEOUT) {
        select {
          end.onAwait {}
          output.onSend(event) {}
        }
      }
      return isDone != null
    }
  }

  /** How an attach ends. */
  private sealed interface AttachEnd {
    /** The process exited. The flow sends `Exited` with the exit code. */
    class Exit(val exitCode: Int) : AttachEnd

    /** The client detached, or another attach took the session. The flow sends `Exited(null)`. */
    data object Replaced : AttachEnd

    /** The client took no output for [LAGGING_CLIENT_TIMEOUT]. The flow ends without `Exited`, so the client attaches again. */
    data object Lagging : AttachEnd
  }

  companion object {
    /** Starts the process. Its output stays in the PTY until the first attach or [terminate]. */
    suspend fun start(
      id: TerminalPersistentSessionId,
      options: TerminalPersistentSessionStartOptions,
      coroutineScope: CoroutineScope,
      onTerminated: (TerminalPersistentSession) -> Unit,
    ): TerminalPersistentSession {
      val mirror = TerminalMirrorEmulatorHolder(options.geometry.toEmulatorGeometry(), options.maxScrollbackBytes)
      val startNano = System.nanoTime()
      val connector = try {
        startTerminalProcess(options)
      }
      catch (e: Throwable) {
        mirror.close()
        throw e
      }
      val startMillis = TimeoutUtil.getDurationMillis(startNano)
      LOG.info("Started the process ${connector.processInfo.processId} of the persistent session $id in $startMillis ms " +
               "from ${options.toLogString(envDiff = !LOG.isDebugEnabled)}")
      return TerminalPersistentSession(id, options, connector, mirror, coroutineScope, onTerminated)
    }

    private suspend fun startTerminalProcess(options: TerminalPersistentSessionStartOptions): TerminalEelProcessConnector {
      val workingDirectory = EelPath.parse(options.workingDirectory, LocalEelDescriptor)
      val termSize = options.geometry.gridSize.toTermSize()
      val processHolder = withContext(Dispatchers.IO) {
        startProcess(LocalEelDescriptor, options.shellCommand, options.envVariables, workingDirectory, termSize)
      }
      return TerminalEelProcessConnector.create(processHolder)
    }
  }
}

private fun TerminalGridGeometryDto.toEmulatorGeometry(): TerminalGridGeometry =
  TerminalGridGeometry(TerminalSize(gridSize.columns, gridSize.rows), CellPixelSize(cellSize.width, cellSize.height))

private val LOG = logger<TerminalPersistentSession>()

private const val OUTPUT_CAPACITY: Int = 16

/**
 * The longest wait for a client that takes no output. The value is a compromise of two costs:
 * - With a closed client, a process that prints stops for up to this time. The host keeps the RPC call of a closed client alive.
 * - The output after a snapshot waits until the snapshot crosses the network. A short limit detaches a client that receives a big snapshot,
 *   and its next attach sends the snapshot again.
 *
 * 10 s covers about 12 MB on the wire at 10 Mbit/s.
 */
private val LAGGING_CLIENT_TIMEOUT: Duration = 10.seconds
