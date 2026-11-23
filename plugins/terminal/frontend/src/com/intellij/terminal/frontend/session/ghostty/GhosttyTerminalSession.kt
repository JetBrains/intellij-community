// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.frontend.session.ghostty

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.diagnostic.trace
import com.intellij.openapi.project.Project
import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.path.EelPath
import com.intellij.platform.eel.provider.LocalEelDescriptor
import com.intellij.platform.util.coroutines.childScope
import com.intellij.terminal.JBTerminalSystemSettingsProviderBase
import com.intellij.terminal.emulator.CellPixelSize
import com.intellij.terminal.emulator.TerminalEmulator
import com.intellij.terminal.emulator.TerminalGridGeometry
import com.intellij.terminal.emulator.TerminalListener
import com.intellij.terminal.emulator.createTerminalEmulator
import com.intellij.terminal.frontend.session.ObservableTtyConnector
import com.intellij.terminal.frontend.session.TerminalShellIntegrationController
import com.intellij.terminal.frontend.session.addWorkingDirectoryListener
import com.intellij.terminal.frontend.session.getInitialWorkingDirectory
import com.intellij.terminal.frontend.session.toCellPixelSize
import com.intellij.terminal.frontend.session.toTerminalGridGeometry
import com.intellij.terminal.frontend.session.toTerminalSize
import com.intellij.util.AwaitCancellationAndInvoke
import com.intellij.util.awaitCancellationAndInvoke
import com.jediterm.terminal.TtyConnector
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
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.VisibleForTesting
import org.jetbrains.plugins.terminal.LocalTerminalTtyConnector
import org.jetbrains.plugins.terminal.ShellStartupOptions
import org.jetbrains.plugins.terminal.TerminalEmulatorType
import org.jetbrains.plugins.terminal.TerminalUtil
import org.jetbrains.plugins.terminal.block.ui.TerminalUiUtils
import org.jetbrains.plugins.terminal.original
import org.jetbrains.plugins.terminal.session.impl.TerminalClearBufferEvent
import org.jetbrains.plugins.terminal.session.impl.TerminalCloseEvent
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
import org.jetbrains.plugins.terminal.session.toTermSize
import org.jetbrains.plugins.terminal.startup.TerminalProcessType
import java.awt.event.KeyEvent
import java.awt.event.MouseEvent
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
 * - a read loop feeds PTY output ([TtyConnector.read]) to [TerminalEmulator.write];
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
  private val ttyConnector: TtyConnector,
  initialConfiguration: GhosttyEmulatorConfiguration,
  initialWorkingDirectory: EelPath?,
  private val shellIntegrationController: TerminalShellIntegrationController,
  settings: JBTerminalSystemSettingsProviderBase,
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

  private val holder = GhosttyTerminalEmulatorHolder(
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

  @Volatile
  override var isClosed: Boolean = false
    private set

  /**
   * Set once teardown starts, so the read loop stops touching the (about to be closed)
   * emulator.
   */
  @Volatile
  private var disposed: Boolean = false

  private val localTtyConnector: LocalTerminalTtyConnector?
    get() = ttyConnector.original as? LocalTerminalTtyConnector

  override val eelDescriptor: EelDescriptor
    /**
     * Falls back to [LocalEelDescriptor] when [ttyConnector] isn't a [LocalTerminalTtyConnector].
     * In production, [ttyConnector] is always a [LocalTerminalTtyConnector].
     * The fallback is test-only, exercised by tests driving the session through a fake connector.
     */
    get() = localTtyConnector?.eelDescriptor ?: LocalEelDescriptor

  private var missingLocalTtyConnectorLogged = false

  override val processId: Long
    /**
     * In production, [ttyConnector] is always a [LocalTerminalTtyConnector].
     * Miss can happen only in tests where a fake connector is used, so `LOG.error` to fail the test.
     */
    get() {
      val connector = localTtyConnector
      if (connector == null) {
        if (!missingLocalTtyConnectorLogged) {
          missingLocalTtyConnectorLogged = true
          LOG.error("Unable to find LocalTerminalTtyConnector in $ttyConnector")
        }
        return -1
      }
      return connector.shellEelProcess.eelProcess.pid.value
    }

  /**
   * Invoked by the working-directory tracker; the new value is reported by the next
   * projection tick.
   */
  fun updateCurrentDirectory(directory: EelPath?) {
    emulatorLock.withLock {
      currentDirectory = directory
    }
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
      val buffer = CharArray(4096)
      try {
        while (true) {
          val count = ttyConnector.read(buffer, 0, buffer.size)
          if (count <= 0) break // EOF
          var responses: List<ByteArray> = emptyList()
          // emitLock first: while an emission waits for the collector, the read loop stops reading the PTY.
          emitLock.withLock {
            var batches: List<List<TerminalOutputEvent>> = emptyList()
            emulatorLock.withLock {
              if (disposed) break
              val input = String(buffer, 0, count)
              LOG.trace { "Writing to emulator: ${input.escapeControlCharactersForLog()}" }
              holder.write(input)
              // Take batches that may have been added by the shell integration event force projection.
              // It is empty in the regular case.
              batches = holder.takeBatches()
              responses = holder.takeResponses()
            }
            emitBatches(batches)
          }
          flushResponses(responses)
        }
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
      // A cancellation does not stop a blocked read. close() makes the process exit, and then the read returns.
      runCatching { ttyConnector.close() }
      emulatorLock.withLock {
        runCatching { holder.close() }
      }
    }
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
    return !isClosed && withContext(Dispatchers.IO) {
      TerminalUtil.hasRunningCommands(ttyConnector)
    }
  }

  private fun handleInput(event: TerminalInputEvent) {
    when (event) {
      // Do not log the bytes themselves: they are the user's keystrokes.
      is TerminalWriteBytesEvent -> runCatching { ttyConnector.write(event.bytes) }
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
        val newSize = event.newGeometry.gridSize
        runCatching { ttyConnector.resize(newSize.toTermSize()) }
          .onFailure { if (!disposed) LOG.warn("Failed to resize the PTY to $newSize", it) }
        // The reflowed frame is picked up by the next projection tick.
      }
      is TerminalClearBufferEvent -> handleClearBuffer()
      is TerminalCloseEvent -> runCatching { ttyConnector.close() }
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
      // Send Ctrl+L to the shell, so it redraws the prompt
      runCatching { ttyConnector.write(CTRL_L_BYTE) }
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
      runCatching { ttyConnector.write(response) }
        .onFailure { if (!disposed) LOG.warn("Failed to write an emulator reply (${response.size} bytes) to the PTY", it) }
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

internal fun createGhosttyTerminalSession(
  project: Project?,
  ttyConnector: TtyConnector,
  options: ShellStartupOptions,
  settings: JBTerminalSystemSettingsProviderBase,
  coroutineScope: CoroutineScope,
): TerminalSession {
  val initialTermSize = options.initialTermSize ?: error("Initial term size must be set")
  val shellIntegrationController = TerminalShellIntegrationController()
  // The observable wrapper is what the session writes through, so the heuristic
  // working-directory tracker below can watch for Enter presses in the written bytes.
  val observableTtyConnector = ttyConnector as? ObservableTtyConnector ?: ObservableTtyConnector(ttyConnector)
  val session = GhosttyTerminalSession(
    ttyConnector = observableTtyConnector,
    initialConfiguration = GhosttyEmulatorConfiguration(
      geometry = TerminalGridGeometry(
        gridSize = initialTermSize.toTerminalSize(),
        cellSize = options.initialCellPixelSize?.toCellPixelSize() ?: CellPixelSize.UNKNOWN,
      ),
      // Ghostty's scrollback is measured in bytes, not characters.
      // Taking into account that a single cell is ~9 bytes, then, to occupy `defaultMaxOutputLength` chars,
      // we need `9 x defaultMaxOutputLength`, in the case of very dense output.
      // Let's use 10 as a multiplier to have a bit more.
      // But in the case of sparse output, such bytes budget may include even fewer characters.
      maxScrollbackBytes = 10 * TerminalUiUtils.getDefaultMaxOutputLength(),
      terminfoName = options.envVariables["TERM"],
      isWinConPty = (observableTtyConnector.original as? LocalTerminalTtyConnector)?.isWinConPty() == true,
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
    addWorkingDirectoryListener(observableTtyConnector, shellIntegrationController, workingDirectoryTrackingScope) { directory ->
      session.updateCurrentDirectory(directory)
    }
  }
  session.start()
  return session
}
