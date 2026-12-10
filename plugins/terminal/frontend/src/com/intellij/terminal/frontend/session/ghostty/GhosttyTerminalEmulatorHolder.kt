// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.frontend.session.ghostty

// @spec community/plugins/terminal/openspec/specs/persistent-sessions/spec.md
// @spec community/plugins/terminal/openspec/specs/clipboard-protocols/spec.md

import com.intellij.openapi.diagnostic.logger
import com.intellij.platform.eel.path.EelPath
import com.intellij.terminal.JBTerminalSystemSettingsProviderBase
import com.intellij.terminal.emulator.ColorScheme
import com.intellij.terminal.emulator.CursorShape
import com.intellij.terminal.emulator.ScreenChange
import com.intellij.terminal.emulator.TerminalClipboardWrite
import com.intellij.terminal.emulator.TerminalClipboardWriteResult
import com.intellij.terminal.emulator.TerminalColor
import com.intellij.terminal.emulator.TerminalCustomCommandListener
import com.intellij.terminal.emulator.TerminalEmulator
import com.intellij.terminal.emulator.TerminalGridGeometry
import com.intellij.terminal.emulator.TerminalListener
import com.intellij.terminal.frontend.session.TerminalClipboardWriter
import com.intellij.terminal.frontend.session.TerminalShellIntegrationController
import org.jetbrains.plugins.terminal.session.impl.TerminalBeepEvent
import org.jetbrains.plugins.terminal.session.impl.TerminalCursorPositionChangedEvent
import org.jetbrains.plugins.terminal.session.impl.TerminalOutputEvent
import org.jetbrains.plugins.terminal.session.impl.TerminalShellIntegrationEvent
import org.jetbrains.plugins.terminal.session.impl.TerminalStateChangedEvent
import org.jetbrains.plugins.terminal.session.impl.dto.CursorShapeDto
import org.jetbrains.plugins.terminal.session.impl.dto.KeyEventProcessingResultDto
import org.jetbrains.plugins.terminal.session.impl.dto.TerminalColorSchemeDto
import org.jetbrains.plugins.terminal.session.impl.dto.TerminalRgbColorDto
import org.jetbrains.plugins.terminal.session.impl.dto.TerminalStateDto
import org.jetbrains.plugins.terminal.session.impl.dto.toCursorShape
import java.awt.event.KeyEvent
import java.awt.event.MouseEvent
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/**
 * The emulator of a [GhosttyTerminalSession], its configuration and its projection into output events.
 *
 * Not thread-safe.
 */
internal class GhosttyTerminalEmulatorHolder(
  /**
   * A new emulator, or an emulator from a snapshot. The holder owns it and closes it.
   * The holder applies [configuration] and the listeners, so also the state that `TerminalEmulator.encodeSnapshot` does not keep.
   */
  private val emulator: TerminalEmulator,
  configuration: GhosttyEmulatorConfiguration,
  private val shellIntegrationController: TerminalShellIntegrationController,
  settings: JBTerminalSystemSettingsProviderBase,
) : AutoCloseable {
  // A field: the listener then needs no service lookup under the lock of the session.
  private val clipboardWriter: TerminalClipboardWriter = TerminalClipboardWriter.getInstance()

  /** The configuration after the last setter. */
  var configuration: GhosttyEmulatorConfiguration = configuration
    private set

  // Projects emulator state into the output-event DTOs and owns the
  // incremental-emission bookkeeping. Created with the emulator; closed on teardown.
  private val projector = TerminalEmulatorOutputProjector(emulator)

  // Encode AWT key/mouse events into PTY bytes through the emulator.
  private val keyEncoder = TerminalEmulatorKeyEventEncoder(emulator, settings, configuration.isWinConPty)
  private val mouseEncoder = TerminalEmulatorMouseEventEncoder(emulator, settings)

  // Diffing state.
  private var lastScrollbackRows = -1
  private var lastCursorLine = -1L
  private var lastCursorColumn = -1
  private var lastState: TerminalStateDto? = null

  // Whether anything projection reads (emulator content, modes) may have changed since
  // the last projection. Lets the polling job skip idle ticks outright — otherwise every
  // tick of an idle session pays the FFI dirty poll, state snapshot, and cursor row reads.
  // Starts true so the first tick after a collector appears emits the initial frame.
  private var changedSinceLastProjection = true

  // The working directory of the last projection. The next tick projects a different one.
  private var lastProjectedDirectory: EelPath? = null

  // The sync watchdog: the deadline of the synchronized-output (DEC 2026) block that holds frames back,
  // or null when none is armed. See isDeferringForSyncOutput().
  private var syncWatchdogDeadline: TimeMark? = null

  // One-shot output events (shell integration, bell) collected during a write and
  // flushed by buildEvents().
  private val pendingEvents = ArrayList<TerminalOutputEvent>()

  // Projections not emitted yet, in projection order. The session emits them (see takeBatches).
  private val pendingBatches = ArrayList<List<TerminalOutputEvent>>()

  // Emulator replies to host queries (DSR, DA, OSC reports) and color scheme reports, collected during a write
  // or a color scheme change and written to the PTY by the session later. They must not be written inline:
  // the write-pty effect fires synchronously inside emulator.write, so a full PTY buffer would park the read
  // thread inside ghostty's vt_write (see terminal.h: effects "must not block for too long ... they are
  // blocking further IO processing").
  private val pendingResponses = ArrayList<ByteArray>()

  init {
    emulator.listener = object : TerminalListener {
      // Fires synchronously inside emulator.write (or emulator.setColorScheme). Queue only: see [pendingResponses].
      override fun onRespondToHost(data: ByteArray) {
        pendingResponses.add(data)
      }

      // Fires synchronously inside emulator.write.
      override fun onBell() {
        pendingEvents.add(TerminalBeepEvent)
      }

      // Fires synchronously inside emulator.write. The result is the status that the program gets, so it must be final here.
      // The write goes to [clipboardWriter] here and not into [pendingEvents]: a one-shot output event waits for
      // a projection and for a collector. See decision 2026-12-07-ijpl-255616-the-frontend-writes-the-clipboard-for-a-program, D1.
      // No queue as for [pendingResponses]: [TerminalClipboardWriter.write] does not block, so the lock of the session is no problem.
      override fun onClipboardWrite(write: TerminalClipboardWrite): TerminalClipboardWriteResult {
        val result = clipboardWriter.check(write.location)
        when (result) {
          TerminalClipboardWriteResult.ACCEPTED -> clipboardWriter.write(write)
          TerminalClipboardWriteResult.DENIED, TerminalClipboardWriteResult.UNSUPPORTED -> Unit
        }
        return result
      }
    }

    // OSC 1341 (JetBrains shell integration): the emulator's custom-command listener fires synchronously
    // inside emulator.write, and the controller delivers the parsed events to the sink of the session on the same thread.
    emulator.customCommandListener = TerminalCustomCommandListener(shellIntegrationController::processCustomCommand)

    // Windows host is using ConPTY that has its own buffer: it stores screen lines only,
    // and when terminal size grows, it can't pull scrollback lines to the screen.
    // So, we have to disable the scrollback pull in the Windows case to ensure
    // that emulator and ConPTY buffers are in sync after resize.
    emulator.setResizePullScrollback(!configuration.isWinConPty)

    configuration.terminfoName?.let { name ->
      // TERM comes from the user environment, so a name that the emulator rejects must not stop the session.
      runCatching { emulator.setTerminfoName(name) }
        .onFailure { LOG.warn("Failed to set the terminfo name '$name'", it) }
    }

    // A new emulator has the grid of the configuration, and an emulator from a snapshot has the grid of the snapshot.
    // A resize to the same grid ends a synchronized-output block, so resize only to another grid.
    if (emulator.size != configuration.geometry.gridSize) {
      emulator.resize(configuration.geometry)
    }
    configuration.defaultCursorShape?.let(::applyDefaultCursorShape)
    // No mode 2031 report: a new emulator cannot have the mode on, and the program of a restored emulator has the colors.
    configuration.colorScheme?.let { applyColorScheme(it, sendReport = false) }
  }

  fun write(text: String) {
    emulator.write(text)
    changedSinceLastProjection = true
  }

  fun resize(geometry: TerminalGridGeometry) {
    emulator.resize(geometry)
    changedSinceLastProjection = true
    configuration = configuration.copy(geometry = geometry)
  }

  fun setColorScheme(colorScheme: TerminalColorSchemeDto) {
    applyColorScheme(colorScheme, sendReport = true)
    configuration = configuration.copy(colorScheme = colorScheme)
  }

  fun setDefaultCursorShape(cursorShape: CursorShapeDto) {
    applyDefaultCursorShape(cursorShape)
    changedSinceLastProjection = true
    configuration = configuration.copy(defaultCursorShape = cursorShape)
  }

  /** Clears the primary screen and the history. Returns false on the alternate screen. */
  fun clearBuffer(): Boolean {
    // Emit VT sequence to clear both the screen and scrollback.
    // But skip the alternate buffer case: neither JediTerm's nor real Ghostty's own Cmd+K touches it.
    if (emulator.usingAlternateScreen) return false
    emulator.write(CLEAR_BUFFER_SEQUENCE)
    changedSinceLastProjection = true
    return true
  }

  fun encodeKeyEvent(e: KeyEvent): KeyEventProcessingResultDto = keyEncoder.encodeKeyEvent(e)

  fun encodeMouseEvent(e: MouseEvent, x: Int, y: Int): ByteArray? = mouseEncoder.encodeMouseEvent(e, x, y)

  fun focusLost() {
    keyEncoder.focusLost()
  }

  /**
   * Queues [event] and projects at once.
   * Commands force a projection to ensure that the event is delivered in order with other emulator changes.
   */
  fun onShellIntegrationEvent(event: TerminalShellIntegrationEvent, currentDirectory: EelPath?) {
    pendingEvents.add(event)
    // Bypass the synchronized-output deferral on purpose.
    // A half-drawn frame costs less than an OSC 1341 command boundary that lands at the wrong offset.
    project(bypassSyncOutputDeferral = true, currentDirectory)
  }

  /** Projects when something changed since the last projection, or when the sync watchdog expired. */
  fun projectIfChanged(currentDirectory: EelPath?) {
    val forcePaint = consumeExpiredSyncWatchdog()
    // isHistoryReplaced is scoped only to the primary screen buffer.
    if (changedSinceLastProjection || forcePaint || currentDirectory != lastProjectedDirectory ||
        (projector.isHistoryReplaced && !emulator.usingAlternateScreen)) {
      project(bypassSyncOutputDeferral = forcePaint, currentDirectory)
    }
  }

  /** Projects the final frame at EOF, also inside an open synchronized-output block. */
  fun projectFinalFrame(currentDirectory: EelPath?) {
    project(bypassSyncOutputDeferral = true, currentDirectory)
  }

  /** Hands over the projections queued since the last call, leaving [pendingBatches] empty. */
  fun takeBatches(): List<List<TerminalOutputEvent>> {
    if (pendingBatches.isEmpty()) return emptyList()
    val taken = ArrayList(pendingBatches)
    pendingBatches.clear()
    return taken
  }

  /**
   * Hands over the emulator replies queued by the write-pty
   * effect since the last call, leaving [pendingResponses] empty. Allocates nothing on
   * the common path, where no query was answered.
   */
  fun takeResponses(): List<ByteArray> {
    if (pendingResponses.isEmpty()) return emptyList()
    val taken = ArrayList(pendingResponses)
    pendingResponses.clear()
    return taken
  }

  /** Closes the projector and the emulator. */
  override fun close() {
    runCatching { projector.close() }
    emulator.close()
  }

  private fun applyColorScheme(colorScheme: TerminalColorSchemeDto, sendReport: Boolean) {
    emulator.setDefaultForegroundColor(colorScheme.foreground.toEmulatorColor())
    emulator.setDefaultBackgroundColor(colorScheme.background.toEmulatorColor())
    emulator.setDefaultAnsiColors(colorScheme.ansiColors.map { it.toEmulatorColor() })
    // Last, because it can send the color scheme report (mode 2031), after which the program queries the new colors.
    emulator.setColorScheme(if (colorScheme.isDark) ColorScheme.DARK else ColorScheme.LIGHT, sendReport)
  }

  private fun applyDefaultCursorShape(cursorShape: CursorShapeDto) {
    emulator.setDefaultCursorShape(cursorShape.toEmulatorCursorShape())
    emulator.setDefaultCursorBlinking(cursorShape.toCursorShape().isBlinking)
  }

  /**
   * Projects the current emulator state into output events.
   *
   * [bypassSyncOutputDeferral] paints the mid-block state that
   * [isDeferringForSyncOutput] would otherwise keep holding back. It is set for
   * the watchdog's force-paint request, the read loop's history-eviction flush, and
   * the final frame at EOF — the cases where waiting for the block to close is worse
   * than a mid-block frame.
   */
  private fun buildEvents(bypassSyncOutputDeferral: Boolean, currentDirectory: EelPath?): List<TerminalOutputEvent> {
    if (!bypassSyncOutputDeferral && isDeferringForSyncOutput()) return emptyList()

    // Cleared only past the deferral gate: a deferred frame leaves the flag set, so
    // the polling job keeps attempting (and keeps the sync-output watchdog armed)
    // until the block closes or the watchdog paints.
    changedSinceLastProjection = false
    lastProjectedDirectory = currentDirectory

    val events = ArrayList<TerminalOutputEvent>(2)

    val previousState = lastState
    val state = projector.buildState(shellIntegrationController.isShellIntegrationEnabled, currentDirectory)
    val stateEvent = if (state != previousState) TerminalStateChangedEvent(state) else null
    lastState = state
    // The consumer routes content and cursor updates to the primary or alternate
    // buffer model depending on what buffer is active now.
    // So, when it changes, we need to emit the state event first, and only then new content updates.
    // In every other case the state event stays after the content it accompanies.
    val bufferSwitched = state.isAlternateScreenBuffer != previousState?.isAlternateScreenBuffer
    if (stateEvent != null && bufferSwitched) {
      events.add(stateEvent)
    }

    val change = emulator.takeChanges()
    val scrollbackRows = emulator.scrollbackRows
    // isHistoryReplaced: the projector replaced the history with the screen alone and restores it on the
    // first projection that finalizes nothing, so it has to run even when nothing changed.
    // Actual only for the primary buffer.
    // bufferSwitched: ensure that a newly activated buffer reports its pending changes.
    val contentChanged = change != ScreenChange.None ||
                         scrollbackRows != lastScrollbackRows ||
                         bufferSwitched ||
                         (projector.isHistoryReplaced && !emulator.usingAlternateScreen)
    lastScrollbackRows = scrollbackRows

    if (contentChanged) {
      val content = projector.buildContentUpdate(change)
      events.add(content)
      lastCursorLine = content.cursorLogicalLineIndex
      lastCursorColumn = content.cursorColumnIndex
    }
    else if (emulator.cursor.visible) {
      val (line, column) = projector.computeCursor()
      if (line != lastCursorLine || column != lastCursorColumn) {
        events.add(TerminalCursorPositionChangedEvent(line, column))
        lastCursorLine = line
        lastCursorColumn = column
      }
    }

    if (stateEvent != null && !bufferSwitched) {
      events.add(stateEvent)
    }

    // One-shot events queued during this write (shell integration, bell) are reported
    // last, after the content/cursor/state updates they relate to.
    if (pendingEvents.isNotEmpty()) {
      events.addAll(pendingEvents)
      pendingEvents.clear()
    }

    return events
  }

  /** Projects the emulator state now and queues it together with the events queued so far (see [takeBatches]). */
  private fun project(bypassSyncOutputDeferral: Boolean, currentDirectory: EelPath?) {
    val events = buildEvents(bypassSyncOutputDeferral, currentDirectory)
    if (events.isNotEmpty()) {
      pendingBatches.add(events)
    }
  }

  /**
   * Whether this frame has to be held back because the
   * program is inside a synchronized-output block (DEC 2026), and maintains the
   * watchdog that bounds how long that can last.
   *
   * Mode 2026 is a presentation hint only: the emulator keeps applying input to its
   * grid throughout the block, so deferring here just leaves the change set
   * unconsumed until the block ends, and the frame the program was building is then
   * emitted whole instead of half-drawn.
   *
   * The catch is that nothing forces a program to close its block — it may crash,
   * hang, or simply be buggy mid-frame — and once that happens no further output
   * arrives to re-check the flag, so the view would stay frozen for good. So the first
   * deferred frame arms [syncWatchdogDeadline]; the first projection tick after
   * [SYNC_OUTPUT_TIMEOUT] paints anyway, and the next deferred frame arms it again — a
   * wedged-but-active block repaints at that cadence instead of freezing. Ghostty's
   * own app layer bounds a block with the same 1000 ms timer (`sync_reset_ms` in
   * `termio/Thread.zig`), which is where the value comes from.
   *
   * Deliberately not a per-block state machine: two blocks whose boundary arrives
   * inside one PTY chunk are indistinguishable from here (the mode reads as "on"
   * before and after the write), so deferral tracks only the currently observed mode.
   */
  private fun isDeferringForSyncOutput(): Boolean {
    if (!emulator.synchronizedOutput) {
      // No block open (or it just closed): the watchdog is obsolete, this
      // projection paints instead.
      syncWatchdogDeadline = null
      return false
    }
    // Measured from the first deferred frame since the previous paint, so a program
    // that keeps writing inside a block cannot push the deadline back indefinitely.
    if (syncWatchdogDeadline == null) {
      syncWatchdogDeadline = TimeSource.Monotonic.markNow() + SYNC_OUTPUT_TIMEOUT
    }
    return true
  }

  /**
   * Whether the sync watchdog expired;
   * consuming resets it, so one expiry paints one frame and cannot leak into
   * deferring the frames after it.
   */
  private fun consumeExpiredSyncWatchdog(): Boolean {
    val deadline = syncWatchdogDeadline
    if (deadline == null || !deadline.hasPassedNow()) return false
    syncWatchdogDeadline = null
    LOG.debug("Synchronized output (DEC 2026) held repaints for $SYNC_OUTPUT_TIMEOUT; painting anyway")
    return true
  }
}

/** The configuration of the emulator of a [GhosttyTerminalSession]. */
internal data class GhosttyEmulatorConfiguration(
  val geometry: TerminalGridGeometry,
  val maxScrollbackBytes: Int,
  /** The `TERM` of the started process, which the emulator reports for the `XTGETTCAP` query `TN`; null if not set. */
  val terminfoName: String?,
  /** Whether the emulator should make adjustments to be ConPTY-compatible. */
  val isWinConPty: Boolean,
  val colorScheme: TerminalColorSchemeDto?,
  val defaultCursorShape: CursorShapeDto?,
)

private val LOG = logger<GhosttyTerminalEmulatorHolder>()

/**
 * How long a DEC 2026 synchronized-output block may hold repaints back before the
 * session paints anyway.
 */
private val SYNC_OUTPUT_TIMEOUT: Duration = 1000.milliseconds

/** The VT sequence `clear` sends (ED2 + the E3 extension) but without the cursor-home. */
private val CLEAR_BUFFER_SEQUENCE: ByteArray = "\u001B[2J\u001B[3J".encodeToByteArray()

private fun TerminalRgbColorDto.toEmulatorColor(): TerminalColor.Rgb = TerminalColor.Rgb(red, green, blue)

private fun CursorShapeDto.toEmulatorCursorShape(): CursorShape = when (this) {
  CursorShapeDto.BLINK_BLOCK, CursorShapeDto.STEADY_BLOCK -> CursorShape.BLOCK
  CursorShapeDto.BLINK_UNDERLINE, CursorShapeDto.STEADY_UNDERLINE -> CursorShape.UNDERLINE
  CursorShapeDto.BLINK_VERTICAL_BAR, CursorShapeDto.STEADY_VERTICAL_BAR -> CursorShape.BAR
}
