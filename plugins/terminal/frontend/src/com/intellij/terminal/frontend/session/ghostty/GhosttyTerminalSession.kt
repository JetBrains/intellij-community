// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.frontend.session.ghostty

import com.intellij.terminal.emulator.TerminalProgress
import com.intellij.terminal.emulator.TerminalProgressState
import org.jetbrains.plugins.terminal.session.impl.dto.TerminalProgressStateDto
import org.jetbrains.plugins.terminal.session.impl.dto.TerminalProgressStatusDto
import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.openapi.Disposable
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.diagnostic.trace
import com.intellij.openapi.project.Project
import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.path.EelPath
import com.intellij.platform.util.coroutines.childScope
import com.intellij.terminal.JBTerminalSystemSettingsProviderBase
import com.intellij.terminal.emulator.CellPixelSize
import com.intellij.terminal.emulator.TerminalEmulator
import com.intellij.terminal.emulator.TerminalGridGeometry
import com.intellij.terminal.emulator.TerminalListener
import com.intellij.terminal.emulator.createTerminalEmulator
import com.intellij.terminal.emulator.restoreTerminalEmulator
import com.intellij.terminal.frontend.session.TerminalClipboardWriter
import com.intellij.terminal.frontend.session.TerminalShellIntegrationController
import com.intellij.terminal.frontend.session.addWorkingDirectoryListener
import com.intellij.terminal.frontend.session.getInitialWorkingDirectory
import com.intellij.terminal.frontend.session.toCellPixelSize
import com.intellij.terminal.frontend.session.toTerminalGridGeometry
import com.intellij.terminal.frontend.session.toTerminalSize
import com.intellij.util.AwaitCancellationAndInvoke
import com.intellij.util.awaitCancellationAndInvoke
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.VisibleForTesting
import org.jetbrains.plugins.terminal.ShellStartupOptions
import org.jetbrains.plugins.terminal.TerminalEmulatorType
import org.jetbrains.plugins.terminal.TerminalProcessConnector
import org.jetbrains.plugins.terminal.TerminalProcessOutput
import org.jetbrains.plugins.terminal.TerminalUtil
import org.jetbrains.plugins.terminal.block.ui.TerminalUiUtils
import org.jetbrains.plugins.terminal.session.impl.TerminalClearBufferEvent
import org.jetbrains.plugins.terminal.session.impl.TerminalInputEvent
import org.jetbrains.plugins.terminal.session.impl.TerminalOutputEvent
import org.jetbrains.plugins.terminal.session.impl.TerminalResizeEvent
import org.jetbrains.plugins.terminal.session.impl.TerminalSession
import org.jetbrains.plugins.terminal.session.impl.TerminalSessionTerminatedEvent
import org.jetbrains.plugins.terminal.session.impl.TerminalSetColorSchemeEvent
import org.jetbrains.plugins.terminal.session.impl.TerminalSetDefaultCursorShapeEvent
import org.jetbrains.plugins.terminal.session.impl.TerminalWriteBytesEvent
import org.jetbrains.plugins.terminal.session.impl.dto.KeyEventProcessingResultDto
import org.jetbrains.plugins.terminal.session.impl.dto.TerminalColorSchemeDto
import org.jetbrains.plugins.terminal.startup.TerminalProcessType
import java.awt.event.KeyEvent
import java.awt.event.MouseEvent
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/**
 * Experimental [TerminalSession] driven by the common [TerminalEmulator] API
 * (Ghostty-backed) instead of JediTerm. Selected by `createTerminalSession` when the
 * session's emulator is [TerminalEmulatorType.Ghostty].
 * The [GhosttyTerminalEmulatorHolder] owns the emulator, its projection and its encoders.
 *
 * - a read loop feeds the process output ([TerminalProcessConnector.output]) to [TerminalEmulator.write].
 *   A [TerminalProcessOutput.Snapshot] replaces the holder with a holder over the restored emulator;
 * - the emulator's grid + scrollback + modes are projected into the
 *   [TerminalOutputEvent] model (content / cursor / state) by
 *   [TerminalEmulatorOutputProjector] and pushed to [getOutputFlow] on a fixed cadence
 *   ([OUTPUT_POLL_INTERVAL], like the JediTerm pipeline), so a burst of writes
 *   coalesces into one delta;
 * - OSC 1341 shell-integration commands are received via
 *   [TerminalEmulator.customCommandListener], parsed by the shared
 *   [TerminalShellIntegrationController], and turned into
 *   `TerminalShellIntegrationEvent`s (and the shell-integration state flag).
 *   Each command forces a projection at its own position, off the [OUTPUT_POLL_INTERVAL] cadence.
 * - the bell ([TerminalListener.onBell]) becomes a `TerminalBeepEvent`;
 * - a clipboard write of the program ([TerminalListener.onClipboardWrite]) goes to [TerminalClipboardWriter]
 *   during the write to the emulator, and not through [getOutputFlow];
 * - emulator responses ([TerminalListener.onRespondToHost]) and input events are
 *   written back to the PTY;
 * - key and mouse events ([processKeyEvent] / [processMouseEvent]) are encoded into
 *   PTY bytes by the emulator's own encoders via [TerminalEmulatorKeyEventEncoder] /
 *   [TerminalEmulatorMouseEventEncoder], which also own the session-layer input policy
 *   (macOS editing chords, alt-as-Escape, which mouse events stay with the IDE).
 *
 * ### Known gaps vs. the JediTerm pipeline (this backend is experimental)
 * - **Partial state**: `isAutoNewLine` and `isAltSendsEscape` are absent from the
 *   emulator API, so they keep their defaults.
 * - **Scrollback overflow**: content updates are incremental (only the changed tail),
 *   tracked exactly via a [com.intellij.terminal.emulator.HistoryMark] — except that a
 *   burst fast enough to finalize more than the whole retained scrollback between two
 *   projection ticks makes the old numbering unrecoverable, so the projector resets to the
 *   retained scrollback (see [TerminalEmulatorOutputProjector.buildContentUpdate]) —
 *   already-shown history can be dropped in that case.
 * - **Buffer switch same-tick coalescing**: a switch that flips and flips back (or vice
 *   versa) between projection ticks — or inside one still-open synchronized-output
 *   block — is invisible, and whatever was drawn to the other buffer during that round
 *   trip is not reported until the corresponding buffer is enabled again.
 */
@ApiStatus.Internal
@VisibleForTesting
class GhosttyTerminalSession internal constructor(
  private val connector: TerminalProcessConnector,
  initialConfiguration: GhosttyEmulatorConfiguration,
  initialWorkingDirectory: EelPath?,
  private val shellIntegrationController: TerminalShellIntegrationController,
  private val settings: JBTerminalSystemSettingsProviderBase,
  override val coroutineScope: CoroutineScope,
) : TerminalSession {

  /**
   * The [holder] is not thread-safe: serialize the read loop and the resize/input
   * handler. The EDT takes it to encode key and mouse events, so nothing may wait for
   * the output collector while holding it (see [emitLock]).
   */
  private val emulatorLock = ReentrantLock()

  /**
   * Serializes the emissions to [outputFlow] in projection order, and is held while a
   * slow collector catches up. Only the read loop and the polling job take it, always
   * before [emulatorLock]; the EDT never does.
   */
  private val emitLock = ReentrantLock()

  // Guarded by emulatorLock. A snapshot replaces it (see onSnapshot).
  private var holder = GhosttyTerminalEmulatorHolder(
    createTerminalEmulator(initialConfiguration.geometry, initialConfiguration.maxScrollbackBytes),
    initialConfiguration,
    shellIntegrationController,
    settings,
  )

  private val inputChannel = Channel<TerminalInputEvent>(Channel.UNLIMITED)

  // Buffered and gated like the JediTerm pipeline's output flow (see
  // createTerminalOutputFlow): one element only, so an event emitted in response to a
  // user action (Ctrl+C) reaches the UI right away instead of queueing behind buffered
  // output.
  //
  // SUSPEND, not DROP_OLDEST: output events are incremental deltas, so a collector
  // missing one would desync from every update after it. Emissions wait for room — and
  // for a collector to exist at all (see tryEmitOutput) — while holding [emitLock], which
  // stalls the read loop and pushes the backpressure into the PTY. The same lock
  // serializes the emitters, so a projection cannot overtake an earlier one.
  private val outputFlow = MutableSharedFlow<List<TerminalOutputEvent>>(
    replay = 1,
    extraBufferCapacity = 0,
    onBufferOverflow = BufferOverflow.SUSPEND,
  )

  // The working directory reported in the session state: starts at getInitialWorkingDirectory
  // and is kept fresh by the working-directory tracker (see
  // createGhosttyTerminalSession). Guarded by emulatorLock; the next projection reports the
  // new value.
  private var currentDirectory: EelPath? = initialWorkingDirectory

  private val bytesWrittenListeners = CopyOnWriteArrayList<(ByteArray) -> Unit>()

  @Volatile
  override var isClosed: Boolean = false
    private set

  /**
   * Set once teardown starts, so the read loop stops touching the (about to be closed)
   * emulator.
   */
  @Volatile
  private var disposed: Boolean = false

  override val eelDescriptor: EelDescriptor
    get() = connector.processInfo.eelDescriptor

  override val processId: Long
    get() = connector.processInfo.processId

  /**
   * Invoked by the working-directory tracker; the new value is reported by the next
   * projection tick.
   */
  fun updateCurrentDirectory(directory: EelPath?) {
    emulatorLock.withLock {
      currentDirectory = directory
    }
  }

  /** Calls [listener] after each write to the process, until [parentDisposable] ends. */
  internal fun addBytesWrittenListener(parentDisposable: Disposable, listener: (ByteArray) -> Unit) {
    TerminalUtil.addItem(bytesWrittenListeners, listener, parentDisposable)
  }

  @OptIn(AwaitCancellationAndInvoke::class)
  fun start() {
    // The controller calls the sink synchronously inside emulator.write, i.e. under [emulatorLock] in the read loop.
    shellIntegrationController.addEventSink { event -> holder.onShellIntegrationEvent(event, currentDirectory) }

    // The read blocks its thread for the whole session, so it must not hold a permit of the shared Dispatchers.IO limit.
    // Otherwise, if a lot of terminals are created, it may cause starvation of Dispatchers.IO.
    val readDispatcher = Dispatchers.IO.limitedParallelism(1, "GhosttyTerminalSession read loop")
    // ATOMIC: the loop also runs in a scope that is canceled before the start, so the finally block reports the end.
    coroutineScope.launch(readDispatcher + CoroutineName("GhosttyTerminalSession read loop"), start = CoroutineStart.ATOMIC) {
      try {
        readProcessOutput(connector.output)
      }
      catch (t: Throwable) {
        rethrowControlFlowException(t)
        if (!disposed) LOG.warn("Terminal emulator read loop failed", t)
      }
      finally {
        isClosed = true
        // The polling job may be cancelled before its next tick: project the final
        // frame (a short-lived command's last output) before announcing termination.
        // requireCollector = false on both emissions — with nothing collecting they
        // must not wait, or teardown would hang; the replay slot keeps the last one
        // on a best effort.
        emitLock.withLock {
          val finalBatches = runCatching {
            emulatorLock.withLock {
              if (disposed) emptyList()
              else {
                // Also takes the batches that a failed write queued: the final frame is a delta after them.
                holder.projectFinalFrame(currentDirectory)
                holder.takeBatches()
              }
            }
          }.getOrDefault(emptyList())
          emitBatches(finalBatches, requireCollector = false)
          emitOutputBlocking(listOf(TerminalSessionTerminatedEvent), requireCollector = false)
        }
        coroutineScope.cancel()
      }
    }

    // A PTY write or resize can block with no bound: the process does not read its input, or the IJent connection is lost.
    // So, like the read loop, the input loop must not hold a permit of the shared Dispatchers.IO limit.
    val inputDispatcher = Dispatchers.IO.limitedParallelism(1, "GhosttyTerminalSession input loop")
    coroutineScope.launch(inputDispatcher + CoroutineName("GhosttyTerminalSession input loop")) {
      for (event in inputChannel) {
        try {
          handleInput(event)
        }
        catch (e: Exception) {
          LOG.warn("Failed to handle input event $event", e)
        }
      }
    }

    // Projects emulator changes into output events at a fixed cadence, the way the
    // JediTerm pipeline does (see createTerminalOutputFlow): the emulator absorbs any
    // amount of output into bounded state, and each tick emits one coalesced delta, so
    // a program spamming output produces ~50 event batches per second instead of one
    // per PTY read. Dispatchers.IO because the emission deliberately blocks under
    // [emitLock] while a slow collector catches up (see emitOutputBlocking).
    coroutineScope.launch(Dispatchers.IO) {
      while (true) {
        delay(OUTPUT_POLL_INTERVAL)
        // Nothing is collecting: leave the changes in the emulator instead of
        // computing an event batch nobody can take (see tryEmitOutput). The read loop
        // keeps feeding the emulator meanwhile, bounded by its history-eviction flush.
        if (outputFlow.subscriptionCount.value == 0) continue
        var responses: List<ByteArray> = emptyList()
        emitLock.withLock {
          var batches: List<List<TerminalOutputEvent>> = emptyList()
          emulatorLock.withLock {
            if (disposed) return@launch
            // An idle tick (nothing changed, no force paint pending) costs two lock
            // acquisitions and nothing else — no FFI reads.
            holder.projectIfChanged(currentDirectory)
            batches = holder.takeBatches()
            responses = holder.takeResponses()
          }
          emitBatches(batches)
        }
        flushResponses(responses)
      }
    }

    coroutineScope.awaitCancellationAndInvoke {
      disposed = true
      emulatorLock.withLock {
        runCatching { holder.close() }
      }
    }
  }

  private suspend fun readProcessOutput(output: Flow<TerminalProcessOutput>) {
    var isOutputFailureLogged = false
    output.collect { output ->
      try {
        when (output) {
          is TerminalProcessOutput.Text -> onText(output.text)
          is TerminalProcessOutput.Snapshot -> onSnapshot(output)
        }
      }
      catch (t: Throwable) {
        rethrowControlFlowException(t)
        // A fault of the emulator does not end the session, so it does not end the process. The next output still goes into the emulator.
        // Logs the first fault only, because a broken emulator can fail at each output. Call it in the read loop.
        if (!isOutputFailureLogged) {
          isOutputFailureLogged = true
          LOG.error("Failed to write the output of the process to the terminal emulator. The session continues. The next failures go to the debug log", t)
        }
        else {
          LOG.debug("Failed to write the output of the process to the terminal emulator", t)
        }
      }
    }
  }

  private fun onText(text: String) {
    var responses: List<ByteArray> = emptyList()
    // emitLock first: while an emission waits for the collector, the read loop stops reading the PTY.
    emitLock.withLock {
      var batches: List<List<TerminalOutputEvent>> = emptyList()
      emulatorLock.withLock {
        // The session scope is cancelled already, so the next emit ends the read loop.
        if (disposed) return
        LOG.trace { "Writing to emulator: ${text.escapeControlCharactersForLog()}" }
        holder.write(text)
        // Take batches that may have been added by the shell integration event force projection.
        // It is empty in the regular case.
        batches = holder.takeBatches()
        responses = holder.takeResponses()
      }
      emitBatches(batches)
    }
    flushResponses(responses)
  }

  /**
   * Replaces [holder] with a holder over the emulator that [snapshot] restores, with the configuration of the previous holder.
   * Then brings the shell integration to the state of [snapshot]. The first projection of the new holder replaces the whole output.
   * If the restore fails, the previous holder stays, and the output after the snapshot goes into it.
   */
  private fun onSnapshot(snapshot: TerminalProcessOutput.Snapshot) {
    val cellSize = emulatorLock.withLock { holder.configuration.geometry.cellSize }
    // Outside the locks: the decode of a long history takes some milliseconds, and the EDT waits for emulatorLock.
    val restored = try {
      restoreTerminalEmulator(snapshot.bytes, cellSize, snapshot.progress.toEmulatorProgress())
    }
    catch (t: Throwable) {
      rethrowControlFlowException(t)
      LOG.error("Failed to restore the terminal emulator from a snapshot of ${snapshot.bytes.size} bytes. The terminal keeps its state", t)
      return
    }
    var responses: List<ByteArray> = emptyList()
    emitLock.withLock {
      var batches: List<List<TerminalOutputEvent>> = emptyList()
      emulatorLock.withLock {
        if (disposed) {
          restored.close()
          return
        }
        val previous = holder
        holder = try {
          GhosttyTerminalEmulatorHolder(restored, previous.configuration, shellIntegrationController, settings)
        }
        catch (t: Throwable) {
          rethrowControlFlowException(t)
          restored.close()
          LOG.error("Failed to set up the terminal emulator from a snapshot. The terminal keeps its state", t)
          return
        }
        // The batches of the previous holder are earlier deltas. The first projection of the new holder follows them.
        batches = previous.takeBatches()
        // The new holder can have the size report of its resize.
        responses = previous.takeResponses() + holder.takeResponses()
        try {
          previous.close()
        }
        catch (t: Throwable) {
          rethrowControlFlowException(t)
          LOG.warn("Failed to close the terminal emulator that a snapshot replaces", t)
        }
        // The sink projects each restored event in the new holder, so the event gets the cursor of the restored emulator.
        shellIntegrationController.restore(snapshot.shellIntegration)
        batches += holder.takeBatches()
      }
      emitBatches(batches)
    }
    flushResponses(responses)
  }

  override fun processMouseEvent(e: MouseEvent, x: Int, y: Int): ByteArray? = emulatorLock.withLock {
    if (disposed) null else holder.encodeMouseEvent(e, x, y)
  }

  override fun processKeyEvent(e: KeyEvent): KeyEventProcessingResultDto = emulatorLock.withLock {
    if (disposed) KeyEventProcessingResultDto.Unhandled else holder.encodeKeyEvent(e)
  }

  override fun focusLost() {
    emulatorLock.withLock {
      if (!disposed) holder.focusLost()
    }
  }

  override suspend fun getInputChannel(): SendChannel<TerminalInputEvent> {
    if (isClosed) {
      return Channel<TerminalInputEvent>(capacity = 0).also { it.close() }
    }
    return inputChannel
  }

  override suspend fun getOutputFlow(): Flow<List<TerminalOutputEvent>> {
    if (isClosed) {
      return emptyFlow()
    }
    return outputFlow
  }

  override suspend fun hasRunningCommands(): Boolean {
    return !isClosed && connector.processInfo.hasRunningCommands()
  }

  private fun handleInput(event: TerminalInputEvent) {
    when (event) {
      // Do not log the bytes themselves: they are the user's keystrokes.
      is TerminalWriteBytesEvent -> runCatching { writeToProcess(event.bytes) }
        .onFailure { if (!disposed) LOG.warn("Failed to write ${event.bytes.size} bytes to the PTY", it) }
      is TerminalResizeEvent -> {
        var responses: List<ByteArray> = emptyList()
        emulatorLock.withLock {
          if (disposed) return
          holder.resize(event.newGeometry.toTerminalGridGeometry())
          responses = holder.takeResponses()
        }
        flushResponses(responses)
        // PTY resize must be called outside the lock: it is a blocking operation.
        // Especially in the case of remote connection to IJent - it can be stuck indefinitely if the connection is lost.
        runCatching { connector.resize(event.newGeometry) }
          .onFailure { if (!disposed) LOG.warn("Failed to resize the PTY to ${event.newGeometry.gridSize}", it) }
        // The reflowed frame is picked up by the next projection tick.
      }
      is TerminalClearBufferEvent -> handleClearBuffer()
      is TerminalSetColorSchemeEvent -> handleSetColorScheme(event.colorScheme)
      is TerminalSetDefaultCursorShapeEvent -> emulatorLock.withLock {
        if (disposed) return
        holder.setDefaultCursorShape(event.cursorShape)
      }
    }
  }

  private fun handleSetColorScheme(colorScheme: TerminalColorSchemeDto) {
    var responses: List<ByteArray> = emptyList()
    emulatorLock.withLock {
      if (disposed) return
      holder.setColorScheme(colorScheme)
      responses = holder.takeResponses()
    }
    flushResponses(responses)
  }

  private fun handleClearBuffer() {
    var responses: List<ByteArray> = emptyList()
    var wipedPrimaryScreen = false
    emulatorLock.withLock {
      if (disposed) return
      wipedPrimaryScreen = holder.clearBuffer()
      responses = holder.takeResponses()
    }
    flushResponses(responses)
    if (wipedPrimaryScreen) {
      connector.clearBuffer()
      // Send Ctrl+L to the shell, so it redraws the prompt
      runCatching { writeToProcess(CTRL_L_BYTE) }
        .onFailure { if (!disposed) LOG.warn("Failed to write Ctrl-L to the pty after Terminal.ClearBuffer", it) }
    }
  }

  /**
   * Must be called under [emitLock], *after* releasing [emulatorLock]: emits [batches] in
   * order. Stops at teardown, so a batch cannot reach the collector without the ones before it.
   */
  private fun emitBatches(batches: List<List<TerminalOutputEvent>>, requireCollector: Boolean = true) {
    for (batch in batches) {
      if (disposed) return
      emitOutputBlocking(batch, requireCollector)
    }
  }

  /**
   * Must be called *after* releasing [emulatorLock]: writes [responses] back to the pty, in the
   * order the emulator produced them. Blocking here is fine — the emulator is no longer
   * mid-parse and no other thread is waiting on us to let go of the lock.
   */
  private fun flushResponses(responses: List<ByteArray>) {
    for (response in responses) {
      runCatching { writeToProcess(response) }
        .onFailure { if (!disposed) LOG.warn("Failed to write an emulator reply (${response.size} bytes) to the PTY", it) }
    }
  }

  /** Every write of the session goes through this function, so the listeners of [addBytesWrittenListener] get all written bytes. */
  private fun writeToProcess(bytes: ByteArray) {
    connector.write(bytes)
    for (listener in bytesWrittenListeners) {
      try {
        listener(bytes)
      }
      catch (t: Throwable) {
        rethrowControlFlowException(t)
        LOG.error(t)
      }
    }
  }

  /**
   * Offers [events] to [outputFlow], reporting whether it accepted them.
   *
   * Fails while nothing is collecting, unless [requireCollector] is false: the single
   * buffered element would otherwise be overwritten by the next emission, and a lost
   * delta desyncs the collector from every update after it. Failing instead makes the
   * caller wait, which stops the read loop and lets the backpressure reach the shell.
   */
  private fun tryEmitOutput(events: List<TerminalOutputEvent>, requireCollector: Boolean): Boolean {
    val mayEmit = !requireCollector || outputFlow.subscriptionCount.value > 0
    return mayEmit && outputFlow.tryEmit(events)
  }

  /**
   * Emits [events] on [outputFlow], retrying with a short sleep until accepted and
   * bailing out only once torn down. Blocking rather than suspending is deliberate:
   * the emitters hold [emitLock] — a plain lock, which a coroutine must not
   * suspend under. See the [outputFlow] declaration for why dropping is not an option here.
   *
   * Never called under [emulatorLock]: the EDT waits for that lock,
   * and the collector may wait for the EDT.
   *
   * [requireCollector] is false only for the teardown emissions (the final frame and
   * [TerminalSessionTerminatedEvent]): by then there may be no collector left to wait
   * for, and waiting would hang teardown.
   */
  private fun emitOutputBlocking(events: List<TerminalOutputEvent>, requireCollector: Boolean = true) {
    while (!tryEmitOutput(events, requireCollector)) {
      if (disposed) return
      Thread.sleep(1)
    }
  }
}

private val LOG = logger<GhosttyTerminalSession>()

/**
 * How often emulator changes are projected into output events — the same cadence
 * as the JediTerm pipeline's output polling (see `createTerminalOutputFlow`).
 */
private val OUTPUT_POLL_INTERVAL: Duration = 20.milliseconds

private val CTRL_L_BYTE: ByteArray = byteArrayOf(0x0C)

/** Escapes control characters (e.g. `\e` for ESC) so raw PTY output is readable in the log. */
private fun String.escapeControlCharactersForLog(): String {
  if (none { it.code < 0x20 || it.code == 0x7F }) return this
  return buildString(length) {
    for (ch in this@escapeControlCharactersForLog) {
      when (ch) {
        '\u001B' -> append("\\e")
        '\n' -> append("\\n")
        '\r' -> append("\\r")
        '\t' -> append("\\t")
        '\b' -> append("\\b")
        '\u000C' -> append("\\f")
        else -> {
          if (ch.code < 0x20 || ch.code == 0x7F) {
            append("\\x").append(ch.code.toString(16).padStart(2, '0'))
          }
          else append(ch)
        }
      }
    }
  }
}

/** The scrollback limit in bytes of the Ghostty emulator of a session. The mirror of a persistent session uses the same limit. */
internal fun getGhosttyMaxScrollbackBytes(): Int {
  // Ghostty's scrollback is measured in bytes, not characters.
  // Taking into account that a single cell is ~9 bytes, then, to occupy `defaultMaxOutputLength` chars,
  // we need `9 x defaultMaxOutputLength`, in the case of very dense output.
  // Let's use 10 as a multiplier to have a bit more.
  // But in the case of sparse output, such bytes budget may include even fewer characters.
  return 10 * TerminalUiUtils.getDefaultMaxOutputLength()
}

internal fun createGhosttyTerminalSession(
  project: Project?,
  connector: TerminalProcessConnector,
  options: ShellStartupOptions,
  settings: JBTerminalSystemSettingsProviderBase,
  coroutineScope: CoroutineScope,
): TerminalSession {
  val initialTermSize = options.initialTermSize ?: error("Initial term size must be set")
  val shellIntegrationController = TerminalShellIntegrationController()
  val session = GhosttyTerminalSession(
    connector = connector,
    initialConfiguration = GhosttyEmulatorConfiguration(
      geometry = TerminalGridGeometry(
        gridSize = initialTermSize.toTerminalSize(),
        cellSize = options.initialCellPixelSize?.toCellPixelSize() ?: CellPixelSize.UNKNOWN,
      ),
      maxScrollbackBytes = getGhosttyMaxScrollbackBytes(),
      terminfoName = options.envVariables["TERM"],
      isWinConPty = connector.processInfo.isWinConPty,
      colorScheme = null,
      defaultCursorShape = null,
    ),
    initialWorkingDirectory = getInitialWorkingDirectory(options),
    shellIntegrationController = shellIntegrationController,
    settings = settings,
    coroutineScope = coroutineScope,
  )
  if (options.processType == TerminalProcessType.SHELL) {
    val workingDirectoryTrackingScope = coroutineScope.childScope("Working directory tracking")
    addWorkingDirectoryListener(
      session::addBytesWrittenListener,
      connector.processInfo,
      shellIntegrationController,
      workingDirectoryTrackingScope,
    ) { directory ->
      session.updateCurrentDirectory(directory)
    }
  }
  session.start()
  return session
}

private fun TerminalProgressStateDto.toEmulatorProgress(): TerminalProgress? {
  val state = when (status) {
    TerminalProgressStatusDto.NONE -> return null
    TerminalProgressStatusDto.NORMAL -> TerminalProgressState.NORMAL
    TerminalProgressStatusDto.ERROR -> TerminalProgressState.ERROR
    TerminalProgressStatusDto.INDETERMINATE -> TerminalProgressState.INDETERMINATE
    TerminalProgressStatusDto.WARNING -> TerminalProgressState.PAUSED
  }
  return TerminalProgress(state, percent?.coerceIn(0, 100))
}
