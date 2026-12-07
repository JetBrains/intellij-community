// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.emulator.impl.ghostty

import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.diagnostic.logger
import com.intellij.terminal.emulator.Cell
import com.intellij.terminal.emulator.CellPixelSize
import com.intellij.terminal.emulator.CellStyle
import com.intellij.terminal.emulator.CellWidth
import com.intellij.terminal.emulator.ColorScheme
import com.intellij.terminal.emulator.Cursor
import com.intellij.terminal.emulator.CursorShape
import com.intellij.terminal.emulator.HistoryMark
import com.intellij.terminal.emulator.KittyKeyboardFlag
import com.intellij.terminal.emulator.MouseEncoding
import com.intellij.terminal.emulator.MouseProtocol
import com.intellij.terminal.emulator.ScreenChange
import com.intellij.terminal.emulator.TerminalColor
import com.intellij.terminal.emulator.TerminalCustomCommandListener
import com.intellij.terminal.emulator.TerminalEmulator
import com.intellij.terminal.emulator.TerminalGridGeometry
import com.intellij.terminal.emulator.TerminalInputModifier
import com.intellij.terminal.emulator.TerminalKeyAction
import com.intellij.terminal.emulator.TerminalKeyEvent
import com.intellij.terminal.emulator.TerminalListener
import com.intellij.terminal.emulator.TerminalMouseAction
import com.intellij.terminal.emulator.TerminalMouseButton
import com.intellij.terminal.emulator.TerminalMouseEvent
import com.intellij.terminal.emulator.TerminalProgress
import com.intellij.terminal.emulator.TerminalProgressState
import com.intellij.terminal.emulator.TerminalRow
import com.intellij.terminal.emulator.TerminalSize
import com.intellij.terminal.emulator.Underline
import com.intellij.terminal.emulator.impl.ghostty.bindings.GhosttyCellContentTag
import com.intellij.terminal.emulator.impl.ghostty.bindings.GhosttyCellData
import com.intellij.terminal.emulator.impl.ghostty.bindings.GhosttyCellWide
import com.intellij.terminal.emulator.impl.ghostty.bindings.GhosttyColorScheme
import com.intellij.terminal.emulator.impl.ghostty.bindings.GhosttyCursorStyle
import com.intellij.terminal.emulator.impl.ghostty.bindings.GhosttyKeyAction
import com.intellij.terminal.emulator.impl.ghostty.bindings.GhosttyKeyEncoderOption
import com.intellij.terminal.emulator.impl.ghostty.bindings.GhosttyLayouts
import com.intellij.terminal.emulator.impl.ghostty.bindings.GhosttyLayouts.C_BYTE
import com.intellij.terminal.emulator.impl.ghostty.bindings.GhosttyLayouts.C_FLOAT
import com.intellij.terminal.emulator.impl.ghostty.bindings.GhosttyLayouts.C_INT
import com.intellij.terminal.emulator.impl.ghostty.bindings.GhosttyLayouts.C_LONG
import com.intellij.terminal.emulator.impl.ghostty.bindings.GhosttyLayouts.C_PTR
import com.intellij.terminal.emulator.impl.ghostty.bindings.GhosttyLayouts.C_SHORT
import com.intellij.terminal.emulator.impl.ghostty.bindings.GhosttyLayouts.GRID_REF
import com.intellij.terminal.emulator.impl.ghostty.bindings.GhosttyLayouts.MODE_CONFIG_OFF_VALUE
import com.intellij.terminal.emulator.impl.ghostty.bindings.GhosttyLayouts.POINT
import com.intellij.terminal.emulator.impl.ghostty.bindings.GhosttyLayouts.POINT_COORD
import com.intellij.terminal.emulator.impl.ghostty.bindings.GhosttyLayouts.POINT_COORD_OFF_Y
import com.intellij.terminal.emulator.impl.ghostty.bindings.GhosttyLayouts.POINT_OFF_TAG
import com.intellij.terminal.emulator.impl.ghostty.bindings.GhosttyLayouts.POINT_OFF_X
import com.intellij.terminal.emulator.impl.ghostty.bindings.GhosttyLayouts.POINT_OFF_Y
import com.intellij.terminal.emulator.impl.ghostty.bindings.GhosttyLayouts.PROGRESS_REPORT_OFF_PROGRESS
import com.intellij.terminal.emulator.impl.ghostty.bindings.GhosttyLayouts.PROGRESS_REPORT_OFF_STATE
import com.intellij.terminal.emulator.impl.ghostty.bindings.GhosttyLayouts.PROGRESS_REPORT_SIZE
import com.intellij.terminal.emulator.impl.ghostty.bindings.GhosttyLayouts.STRING
import com.intellij.terminal.emulator.impl.ghostty.bindings.GhosttyLayouts.STRING_OFF_LEN
import com.intellij.terminal.emulator.impl.ghostty.bindings.GhosttyLayouts.STYLE_COLOR_OFF_VALUE
import com.intellij.terminal.emulator.impl.ghostty.bindings.GhosttyLayouts.STYLE_OFF_BG
import com.intellij.terminal.emulator.impl.ghostty.bindings.GhosttyLayouts.STYLE_OFF_FG
import com.intellij.terminal.emulator.impl.ghostty.bindings.GhosttyLayouts.STYLE_OFF_FLAGS
import com.intellij.terminal.emulator.impl.ghostty.bindings.GhosttyLayouts.STYLE_SIZE
import com.intellij.terminal.emulator.impl.ghostty.bindings.GhosttyLayouts.allocateString
import com.intellij.terminal.emulator.impl.ghostty.bindings.GhosttyMode
import com.intellij.terminal.emulator.impl.ghostty.bindings.GhosttyMods
import com.intellij.terminal.emulator.impl.ghostty.bindings.GhosttyMouseAction
import com.intellij.terminal.emulator.impl.ghostty.bindings.GhosttyMouseButton
import com.intellij.terminal.emulator.impl.ghostty.bindings.GhosttyMouseEncoderOption
import com.intellij.terminal.emulator.impl.ghostty.bindings.GhosttyOptionAsAlt
import com.intellij.terminal.emulator.impl.ghostty.bindings.GhosttyPointTag
import com.intellij.terminal.emulator.impl.ghostty.bindings.GhosttyRenderStateData
import com.intellij.terminal.emulator.impl.ghostty.bindings.GhosttyRenderStateDirty
import com.intellij.terminal.emulator.impl.ghostty.bindings.GhosttyRenderStateOption
import com.intellij.terminal.emulator.impl.ghostty.bindings.GhosttyRenderStateRowData
import com.intellij.terminal.emulator.impl.ghostty.bindings.GhosttyRenderStateRowOption
import com.intellij.terminal.emulator.impl.ghostty.bindings.GhosttyResult
import com.intellij.terminal.emulator.impl.ghostty.bindings.GhosttyRowData
import com.intellij.terminal.emulator.impl.ghostty.bindings.GhosttySgrUnderline
import com.intellij.terminal.emulator.impl.ghostty.bindings.GhosttyStyleColorTag
import com.intellij.terminal.emulator.impl.ghostty.bindings.GhosttyStyleFlags
import com.intellij.terminal.emulator.impl.ghostty.bindings.GhosttyTerminalData
import com.intellij.terminal.emulator.impl.ghostty.bindings.GhosttyTerminalOption
import com.intellij.terminal.emulator.impl.ghostty.bindings.GhosttyTerminalProgressState
import com.intellij.terminal.emulator.impl.ghostty.bindings.LibGhosttyVt
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.lang.invoke.MethodHandles
import java.lang.invoke.MethodType
import java.nio.charset.StandardCharsets

/**
 * A [TerminalEmulator] backed by the ghostty VT engine (libghostty-vt). This class owns the native
 * memory (a shared [Arena] + an automatic one for the reusable scratch buffers) and maps ghostty's C API onto the
 * engine-agnostic [TerminalEmulator] surface; [LibGhosttyVt] holds the actual FFM downcall handles.
 * All ghostty-specific types stay private to this class.
 *
 * Only the slice of the C API needed to mirror the screen + scrollback is used: terminal lifecycle,
 * `vt_write`, `terminal_get` for geometry/modes, the render state for dirty tracking, and the
 * grid-reference read path (`grid_ref` → `grid_ref_cell` → `cell_get_multi`, with
 * `grid_ref_style` / `grid_ref_graphemes` / `grid_ref_hyperlink_uri` reached only for cells that
 * carry a style, grapheme cluster, or hyperlink, and `grid_ref_row` for the wrap flag).
 *
 * The shared library file is resolved by [com.intellij.terminal.emulator.impl.ghostty.bindings.LibGhosttyVtLocator].
 *
 * Not thread-safe: serialize all calls externally (it uses a shared Arena but reusable scratch
 * buffers).
 *
 * @param terminal the native terminal. The emulator owns it: [close] frees it, and a failed constructor frees it too.
 */
internal class GhosttyTerminalEmulator private constructor(
  private val terminal: MemorySegment,
  initialCellSize: CellPixelSize,
) : TerminalEmulator {

  // Shared (not confined): the embedding touches ghostty from more than one thread (the VT read
  // loop and the resize executor). Callers MUST serialize access externally. Holds what close() frees.
  private val arena: Arena = Arena.ofShared()

  // The scratch buffers below, freed by the garbage collector with this emulator. A downcall acquires and
  // releases the session of each segment argument: an atomic update for a shared arena, nothing for an
  // automatic one. ensureOpen() in each entry point keeps the buffers from use after close().
  private val scratchArena: Arena = Arena.ofAuto()

  // Render state: a viewport snapshot with its own dirty tracking, used by takeChanges() (render.h).
  private val renderState: MemorySegment
  private var closed = false

  // Whether a broken-contract grid read has been reported; see logGridReadFailure.
  private var gridReadFailureLogged = false

  override var listener: TerminalListener? = null

  override var customCommandListener: TerminalCustomCommandListener? = null

  // Sniffs OSC 1341 "custom command" sequences out of the raw write() stream: ghostty treats them as
  // unknown OSC and drops them, so we scan for them ourselves and forward to customCommandListener.
  private val customCommandSniffer = OscCustomCommandSniffer { args -> customCommandListener?.onCustomCommand(args) }

  // Last OSC 9;4 report, set by the progress-report effect and kept until the program replaces or removes
  // it (see [progress]).
  private var progressReport: TerminalProgress? = null

  // The color scheme that the color-scheme callback reports (see [setColorScheme]); null leaves the query unanswered.
  private var colorScheme: ColorScheme? = null

  private val sizeHandler: GhosttySizeHandler = GhosttySizeHandler(initialCellSize, ::terminalGetU16)
  private val xtversion: GhosttyXtversion = GhosttyXtversion()
  private val clipboardWrite: GhosttyClipboardWrite = GhosttyClipboardWrite { listener }

  // One instance for each place that makes a native call with callbacks. See [GhosttyWindowsCallbackStackCommitter].

  /**
   * Covers the callbacks from `ghostty_terminal_vt_write`: [onWritePty], [onBell], [onProgressReport],
   * [onColorSchemeQuery], the size query, the XTVERSION query, the clipboard write, and the log callback.
   */
  private val writeStackCommitter: GhosttyWindowsCallbackStackCommitter = GhosttyWindowsCallbackStackCommitter()

  /**
   * Covers the callbacks from `ghostty_terminal_resize`: [onWritePty] for the in-band size report (mode 2048),
   * and the log callback.
   */
  private val resizeStackCommitter: GhosttyWindowsCallbackStackCommitter = GhosttyWindowsCallbackStackCommitter()

  // Reusable scratch buffers + cell holder (this instance is single-threaded).
  private val scratchPoint: MemorySegment = scratchArena.allocate(POINT)
  private val scratchGridRef: MemorySegment = scratchArena.allocate(GRID_REF)
  private val scratchCell: MemorySegment = scratchArena.allocate(8L)
  private val scratchRow: MemorySegment = scratchArena.allocate(8L)
  private val scratchOut: MemorySegment = scratchArena.allocate(16L)
  private val scratchStyle: MemorySegment = scratchArena.allocate(STYLE_SIZE)
  private var scratchUri: MemorySegment = scratchArena.allocate(256L)     // grows on OUT_OF_SPACE
  private val scratchUriLen: MemorySegment = scratchArena.allocate(C_LONG)
  private var scratchGraphemes: MemorySegment = scratchArena.allocate(8L * C_INT.byteSize()) // uint32[8]; grows on OUT_OF_SPACE
  private val scratchGraphemesLen: MemorySegment = scratchArena.allocate(C_LONG)
  private val scratchCellData = CellData()

  // One ghostty_cell_get_multi call reads every per-cell scalar readCell needs: [scratchCellKeys]
  // lists the GhosttyCellData codes and [scratchCellValues] the matching output addresses inside
  // [scratchCellOut] (laid out at the CELL_OUT_OFF_* offsets). Filled once; the addresses are
  // stable because the arena never moves allocations.
  private val scratchCellOut: MemorySegment = scratchArena.allocate(20L)
  private val scratchCellKeys: MemorySegment = scratchArena.allocate(C_INT, CELL_MULTI_KEYS.size.toLong()).also { keys ->
    CELL_MULTI_KEYS.forEachIndexed { i, key -> keys.setAtIndex(C_INT, i.toLong(), key.code) }
  }
  private val scratchCellValues: MemorySegment = scratchArena.allocate(C_PTR, CELL_MULTI_KEYS.size.toLong()).also { values ->
    CELL_OUT_OFFSETS.forEachIndexed { i, offset -> values.setAtIndex(C_PTR, i.toLong(), scratchCellOut.asSlice(offset)) }
  }
  private val scratchCellWritten: MemorySegment = scratchArena.allocate(C_LONG)

  // Styles of the row being built, keyed by the cells' style id, so a run of equally styled cells
  // costs one native style read and shares one CellStyle instance. Style ids are page-local (only
  // id 0 — the default style — is universal) and a row never spans pages, so the cache must not
  // outlive one buildRow.
  private val rowStyleCache = HashMap<Int, CellStyle>()

  // The style of the last background-only cell; see backgroundOnlyStyle.
  private var lastBackgroundOnlyStyle: BackgroundOnlyStyle? = null

  // The one and only input buffer for [write], which feeds longer input through it a chunk at a time. Both
  // halves of that matter: the arena frees nothing while this emulator lives, so allocating per write
  // would grow native usage with the *total* bytes ever written, and growing this buffer on demand would
  // strand every superseded segment for the same reason.
  private val scratchWrite: MemorySegment = scratchArena.allocate(WRITE_BUFFER_BYTES)

  // Per-row dirty tracking (render.h row iterator). [rowIterSlot] holds the reusable iterator handle;
  // [scratchFalse] is a zeroed bool passed to clear a row's dirty flag once consumed.
  private val rowIterSlot: MemorySegment = scratchArena.allocate(C_PTR)
  private val scratchFalse: MemorySegment = scratchArena.allocate(1L)

  // The live 256-color palette, cached in Kotlin as packed 0xRRGGBB so lookups never touch native
  // memory. [scratchPalette] is only the staging buffer for the bulk read done by ensurePaletteLoaded
  // when [paletteDirty] (set by every write, which may carry OSC 4 / 104, and by setDefaultAnsiColors),
  // and for the bulk write done by setDefaultAnsiColors.
  private val scratchPalette: MemorySegment = scratchArena.allocate(256L * 3)
  private val paletteCache = IntArray(256)
  private var paletteDirty = true

  // Key/mouse encoders and their reusable event objects (key/encoder.h, mouse/encoder.h). Encoder
  // options are refreshed from the terminal on every encode call, so a program flipping DECCKM or a
  // mouse mode mid-session is picked up without any mirroring.
  private val keyEncoder: MemorySegment
  private val keyEvent: MemorySegment
  private val mouseEncoder: MemorySegment
  private val mouseEvent: MemorySegment
  private var scratchEncode: MemorySegment = scratchArena.allocate(128L)  // grows on OUT_OF_SPACE
  private val scratchEncodeLen: MemorySegment = scratchArena.allocate(C_LONG)
  private var scratchKeyText: MemorySegment = scratchArena.allocate(64L)  // grows on demand (IME strings)
  private val scratchKeyTextString: MemorySegment = scratchArena.allocate(STRING) // GhosttyString over scratchKeyText
  private val scratchMousePosition: MemorySegment = scratchArena.allocate(GhosttyLayouts.MOUSE_POSITION)
  private val scratchMouseSize: MemorySegment = scratchArena.allocate(GhosttyLayouts.MOUSE_ENCODER_SIZE_BYTES)

  /** See [setOptionAsAlt]; applied on every encode, because `set_from_terminal` resets it. */
  private var optionAsAlt = false

  init {
    // Tracks what has been created so far, so a failure partway through can roll back what already
    // succeeded: this constructor either fully succeeds or leaves no native handles behind, since a
    // thrown exception here discards the half-built instance without ever running close().
    var renderStateHandle: MemorySegment? = null
    var rowIteratorCreated = false
    var keyEncoderHandle: MemorySegment? = null
    var keyEventHandle: MemorySegment? = null
    var mouseEncoderHandle: MemorySegment? = null
    var mouseEventHandle: MemorySegment? = null
    try {
      // The decoder applies the default image storage limit, so a decoded terminal needs this call too.
      GhosttyKittyGraphics.disable(terminal)
      GhosttyGlyphProtocol.disable(terminal)

      val outRenderState = arena.allocate(C_PTR)
      val renderResult = try {
        LibGhosttyVt.renderStateNew(MemorySegment.NULL, outRenderState)
      } catch (t: Throwable) {
        throw RuntimeException("ghostty_render_state_new failed", t)
      }
      if (renderResult != GhosttyResult.SUCCESS) {
        throw IllegalStateException("ghostty_render_state_new returned $renderResult")
      }
      renderStateHandle = outRenderState.get(C_PTR, 0L)

      // Create the reusable per-row dirty iterator ([rowIterSlot] receives the handle); takeChanges()
      // re-populates it from the render state each frame.
      val rowIterResult = try {
        LibGhosttyVt.renderStateRowIteratorNew(MemorySegment.NULL, rowIterSlot)
      } catch (t: Throwable) {
        throw RuntimeException("ghostty_render_state_row_iterator_new failed", t)
      }
      if (rowIterResult != GhosttyResult.SUCCESS) {
        throw IllegalStateException("ghostty_render_state_row_iterator_new returned $rowIterResult")
      }
      rowIteratorCreated = true

      // Install the write-pty effect once; it routes engine responses to the current [listener].
      try {
        val handle = MethodHandles.lookup().bind(this, "onWritePty",
          MethodType.methodType(Void.TYPE, MemorySegment::class.java, MemorySegment::class.java,
            MemorySegment::class.java, java.lang.Long.TYPE))
        val stub = LibGhosttyVt.writePtyUpcallStub(handle, arena)
        val r = LibGhosttyVt.terminalSet(terminal, GhosttyTerminalOption.WRITE_PTY.code, stub)
        if (r != GhosttyResult.SUCCESS) {
          throw IllegalStateException("ghostty_terminal_set(WRITE_PTY) returned $r")
        }
      } catch (t: Throwable) {
        throw RuntimeException("installing write-pty effect failed", t)
      }

      // Install the bell effect; it notifies the current [listener] on BEL (0x07).
      try {
        val bellHandle = MethodHandles.lookup().bind(this, "onBell",
          MethodType.methodType(Void.TYPE, MemorySegment::class.java, MemorySegment::class.java))
        val bellStub = LibGhosttyVt.bellUpcallStub(bellHandle, arena)
        val r = LibGhosttyVt.terminalSet(terminal, GhosttyTerminalOption.BELL.code, bellStub)
        if (r != GhosttyResult.SUCCESS) {
          throw IllegalStateException("ghostty_terminal_set(BELL) returned $r")
        }
      } catch (t: Throwable) {
        throw RuntimeException("installing bell effect failed", t)
      }

      // Install the progress-report effect; it records the program's OSC 9;4 reports for [progress].
      try {
        val progressHandle = MethodHandles.lookup().bind(this, "onProgressReport",
          MethodType.methodType(Void.TYPE, MemorySegment::class.java, MemorySegment::class.java,
            MemorySegment::class.java))
        val progressStub = LibGhosttyVt.progressReportUpcallStub(progressHandle, arena)
        val r = LibGhosttyVt.terminalSet(terminal, GhosttyTerminalOption.PROGRESS_REPORT.code, progressStub)
        if (r != GhosttyResult.SUCCESS) {
          throw IllegalStateException("ghostty_terminal_set(PROGRESS_REPORT) returned $r")
        }
      } catch (t: Throwable) {
        throw RuntimeException("installing progress-report effect failed", t)
      }

      // Install the color-scheme callback; it answers the program's CSI ? 996 n with [colorScheme].
      try {
        val colorSchemeHandle = MethodHandles.lookup().bind(this, "onColorSchemeQuery",
          MethodType.methodType(java.lang.Boolean.TYPE, MemorySegment::class.java, MemorySegment::class.java,
            MemorySegment::class.java))
        val colorSchemeStub = LibGhosttyVt.colorSchemeUpcallStub(colorSchemeHandle, arena)
        val r = LibGhosttyVt.terminalSet(terminal, GhosttyTerminalOption.COLOR_SCHEME.code, colorSchemeStub)
        if (r != GhosttyResult.SUCCESS) {
          throw IllegalStateException("ghostty_terminal_set(COLOR_SCHEME) returned $r")
        }
      } catch (t: Throwable) {
        throw RuntimeException("installing color-scheme callback failed", t)
      }

      sizeHandler.install(terminal, arena)
      xtversion.install(terminal, arena)
      clipboardWrite.install(terminal, arena)

      keyEncoderHandle = createInputHandle("ghostty_key_encoder_new", LibGhosttyVt::keyEncoderNew)
      keyEventHandle = createInputHandle("ghostty_key_event_new", LibGhosttyVt::keyEventNew)
      mouseEncoderHandle = createInputHandle("ghostty_mouse_encoder_new", LibGhosttyVt::mouseEncoderNew)
      mouseEventHandle = createInputHandle("ghostty_mouse_event_new", LibGhosttyVt::mouseEventNew)

      // Motion deduplication is left to the embedder, which knows the real event stream; with it on,
      // the encoder would silently drop repeated motion in the same cell.
      try {
        scratchOut.set(C_BYTE, 0L, 0)
        LibGhosttyVt.mouseEncoderSet(mouseEncoderHandle, GhosttyMouseEncoderOption.TRACK_LAST_CELL.code, scratchOut)
          .requireSuccess("ghostty_mouse_encoder_set(TRACK_LAST_CELL)")
      } catch (t: Throwable) {
        throw RuntimeException("configuring the mouse encoder failed", t)
      }
    } catch (t: Throwable) {
      if (mouseEventHandle != null) {
        try { LibGhosttyVt.mouseEventFree(mouseEventHandle) } catch (suppressed: Throwable) { t.addSuppressed(suppressed) }
      }
      if (mouseEncoderHandle != null) {
        try { LibGhosttyVt.mouseEncoderFree(mouseEncoderHandle) } catch (suppressed: Throwable) { t.addSuppressed(suppressed) }
      }
      if (keyEventHandle != null) {
        try { LibGhosttyVt.keyEventFree(keyEventHandle) } catch (suppressed: Throwable) { t.addSuppressed(suppressed) }
      }
      if (keyEncoderHandle != null) {
        try { LibGhosttyVt.keyEncoderFree(keyEncoderHandle) } catch (suppressed: Throwable) { t.addSuppressed(suppressed) }
      }
      if (rowIteratorCreated) {
        try { LibGhosttyVt.renderStateRowIteratorFree(rowIterSlot.get(C_PTR, 0L)) } catch (suppressed: Throwable) { t.addSuppressed(suppressed) }
      }
      if (renderStateHandle != null) {
        try { LibGhosttyVt.renderStateFree(renderStateHandle) } catch (suppressed: Throwable) { t.addSuppressed(suppressed) }
      }
      try { LibGhosttyVt.terminalFree(terminal) } catch (suppressed: Throwable) { t.addSuppressed(suppressed) }
      try { arena.close() } catch (suppressed: Throwable) { t.addSuppressed(suppressed) }
      throw t
    }
    renderState = renderStateHandle!!
    keyEncoder = keyEncoderHandle
    keyEvent = keyEventHandle
    mouseEncoder = mouseEncoderHandle
    mouseEvent = mouseEventHandle
  }

  /** Create a handle via a `(allocator, out) -> result` constructor, failing fast like the other init steps. */
  private fun createInputHandle(what: String, create: (MemorySegment, MemorySegment) -> GhosttyResult): MemorySegment {
    val out = arena.allocate(C_PTR)
    val result = try {
      create(MemorySegment.NULL, out)
    } catch (t: Throwable) {
      throw RuntimeException("$what failed", t)
    }
    if (result != GhosttyResult.SUCCESS) {
      throw IllegalStateException("$what returned $result")
    }
    return out.get(C_PTR, 0L)
  }

  /** Fails like the other native calls when a setter of the key or mouse encoding API rejects its value. */
  private fun GhosttyResult.requireSuccess(call: String) {
    if (this != GhosttyResult.SUCCESS) {
      throw IllegalStateException("$call returned $this")
    }
  }

  // ---- geometry / state ----

  override val size: TerminalSize
    get() = TerminalSize(sizeHandler.columns, sizeHandler.rows)

  // The native count is a size_t, but the row count is bounded by the scrollback size limit (see
  // createTerminalEmulator): even the largest possible limit holds only a few hundred million rows,
  // well within Int range, so narrowing needs no overflow guard.
  override val scrollbackRows: Int
    get() = terminalGetSize(GhosttyTerminalData.SCROLLBACK_ROWS).toInt()

  override val cursor: Cursor
    get() = Cursor(
      terminalGetU16(GhosttyTerminalData.CURSOR_X),
      terminalGetU16(GhosttyTerminalData.CURSOR_Y),
      terminalGetBool(GhosttyTerminalData.CURSOR_VISIBLE),
    )

  override val cursorShape: CursorShape
    get() = readCursorShape()

  override val cursorBlinking: Boolean
    get() = readCursorBlinking()

  override fun setDefaultCursorShape(shape: CursorShape) {
    ensureOpen()
    try {
      scratchOut.set(C_INT, 0L, shape.toGhosttyCursorStyle().code)
      val r = LibGhosttyVt.terminalSet(terminal, GhosttyTerminalOption.DEFAULT_CURSOR_STYLE.code, scratchOut)
      if (r != GhosttyResult.SUCCESS) {
        throw IllegalStateException("ghostty_terminal_set(DEFAULT_CURSOR_STYLE) returned $r")
      }
    } catch (t: Throwable) {
      throw RuntimeException("ghostty_terminal_set(DEFAULT_CURSOR_STYLE) failed", t)
    }
  }

  override fun setDefaultCursorBlinking(blinking: Boolean) {
    ensureOpen()
    try {
      scratchOut.set(C_BYTE, 0L, if (blinking) 1 else 0)
      val r = LibGhosttyVt.terminalSet(terminal, GhosttyTerminalOption.DEFAULT_CURSOR_BLINK.code, scratchOut)
      if (r != GhosttyResult.SUCCESS) {
        throw IllegalStateException("ghostty_terminal_set(DEFAULT_CURSOR_BLINK) returned $r")
      }
    } catch (t: Throwable) {
      throw RuntimeException("ghostty_terminal_set(DEFAULT_CURSOR_BLINK) failed", t)
    }
  }

  private fun CursorShape.toGhosttyCursorStyle(): GhosttyCursorStyle = when (this) {
    CursorShape.BAR -> GhosttyCursorStyle.BAR
    CursorShape.BLOCK -> GhosttyCursorStyle.BLOCK
    CursorShape.UNDERLINE -> GhosttyCursorStyle.UNDERLINE
  }

  override val title: String
    get() = readTitle()

  override fun setTerminfoName(name: String) {
    ensureOpen()
    // The engine copies the name, so the memory is only needed during the call.
    val result = try {
      Arena.ofConfined().use { callArena ->
        LibGhosttyVt.terminalSet(terminal, GhosttyTerminalOption.TERMINFO_NAME.code, allocateString(callArena, name))
      }
    } catch (t: Throwable) {
      throw RuntimeException("ghostty_terminal_set(TERMINFO_NAME) failed", t)
    }
    require(result == GhosttyResult.SUCCESS) { "ghostty_terminal_set(TERMINFO_NAME) returned $result for '$name'" }
  }

  override val progress: TerminalProgress?
    get() {
      ensureOpen()
      return progressReport
    }

  override val foregroundColor: TerminalColor.Rgb?
    get() = terminalGetRgb(GhosttyTerminalData.COLOR_FOREGROUND)

  override val backgroundColor: TerminalColor.Rgb?
    get() = terminalGetRgb(GhosttyTerminalData.COLOR_BACKGROUND)

  override fun setDefaultForegroundColor(color: TerminalColor.Rgb) {
    terminalSetRgb(GhosttyTerminalOption.COLOR_FOREGROUND, color)
  }

  override fun setDefaultBackgroundColor(color: TerminalColor.Rgb) {
    terminalSetRgb(GhosttyTerminalOption.COLOR_BACKGROUND, color)
  }

  override fun setColorScheme(scheme: ColorScheme, sendReport: Boolean) {
    ensureOpen()
    colorScheme = scheme
    if (!sendReport || !modeEnabled(GhosttyMode.COLOR_SCHEME_REPORT)) {
      return
    }
    val report = try {
      encodeToBytes { buf, size, outLen -> LibGhosttyVt.colorSchemeReportEncode(scheme.toGhostty().code, buf, size, outLen) }
    } catch (t: Throwable) {
      throw RuntimeException("ghostty color scheme report encoding failed", t)
    }
    listener?.onRespondToHost(report)
  }

  private fun ColorScheme.toGhostty(): GhosttyColorScheme = when (this) {
    ColorScheme.LIGHT -> GhosttyColorScheme.LIGHT
    ColorScheme.DARK -> GhosttyColorScheme.DARK
  }

  override fun paletteColor(index: Int): TerminalColor.Rgb {
    require(index in 0..255) { "palette index must be in 0..255, was $index" }
    ensureOpen()
    return paletteRgb(index)
  }

  override fun setDefaultAnsiColors(colors: List<TerminalColor.Rgb>) {
    require(colors.size == 16) { "there must be 16 ANSI colors, was ${colors.size}" }
    ensureOpen()
    try {
      // The engine takes all 256 slots, so start from its default palette to keep slots 16..255.
      val read = LibGhosttyVt.terminalGet(terminal, GhosttyTerminalData.COLOR_PALETTE_DEFAULT.code, scratchPalette)
      if (read != GhosttyResult.SUCCESS) {
        throw IllegalStateException("ghostty_terminal_get(COLOR_PALETTE_DEFAULT) returned $read")
      }
      colors.forEachIndexed { index, color ->
        val offset = index.toLong() * 3L
        scratchPalette.set(C_BYTE, offset, color.red.toByte())
        scratchPalette.set(C_BYTE, offset + 1L, color.green.toByte())
        scratchPalette.set(C_BYTE, offset + 2L, color.blue.toByte())
      }
      val r = LibGhosttyVt.terminalSet(terminal, GhosttyTerminalOption.COLOR_PALETTE.code, scratchPalette)
      if (r != GhosttyResult.SUCCESS) {
        throw IllegalStateException("ghostty_terminal_set(COLOR_PALETTE) returned $r")
      }
    } catch (t: Throwable) {
      throw RuntimeException("setting the default ANSI colors failed", t)
    }
    paletteDirty = true
  }

  override val usingAlternateScreen: Boolean
    get() = terminalGetInt(GhosttyTerminalData.ACTIVE_SCREEN) == 1

  override val applicationCursorKeys: Boolean get() = modeEnabled(GhosttyMode.DECCKM)
  override val applicationKeypad: Boolean get() = modeEnabled(GhosttyMode.KEYPAD_KEYS)
  override val bracketedPaste: Boolean get() = modeEnabled(GhosttyMode.BRACKETED_PASTE)
  override val kittyKeyboardFlags: Set<KittyKeyboardFlag>
    get() {
      val bits = terminalGetU8(GhosttyTerminalData.KITTY_KEYBOARD_FLAGS)
      return KittyKeyboardFlag.entries.filterTo(HashSet()) { bits and (1 shl it.ordinal) != 0 }
    }
  override val synchronizedOutput: Boolean get() = modeEnabled(GhosttyMode.SYNC_OUTPUT)

  override val mouseProtocol: MouseProtocol
    get() = when {
      modeEnabled(GhosttyMode.ANY_MOUSE) -> MouseProtocol.ANY
      modeEnabled(GhosttyMode.BUTTON_MOUSE) -> MouseProtocol.BUTTON
      modeEnabled(GhosttyMode.NORMAL_MOUSE) -> MouseProtocol.NORMAL
      modeEnabled(GhosttyMode.X10_MOUSE) -> MouseProtocol.X10
      else -> MouseProtocol.NONE
    }

  override val mouseEncoding: MouseEncoding
    get() = when {
      modeEnabled(GhosttyMode.SGR_PIXELS_MOUSE) -> MouseEncoding.SGR_PIXELS
      modeEnabled(GhosttyMode.SGR_MOUSE) -> MouseEncoding.SGR
      modeEnabled(GhosttyMode.URXVT_MOUSE) -> MouseEncoding.URXVT
      modeEnabled(GhosttyMode.UTF8_MOUSE) -> MouseEncoding.UTF8
      else -> MouseEncoding.DEFAULT
    }

  // ---- input ----

  override fun write(data: ByteArray) {
    ensureOpen()
    if (customCommandListener != null) {
      // The sniffer relays the data itself, splitting it at each custom command so that the listener runs
      // with the preceding output already applied and the following output not yet.
      customCommandSniffer.feed(data) { offset, length -> writeToVt(data, offset, length) }
    }
    else {
      writeToVt(data, 0, data.size)
    }
  }

  /**
   * Feeds `data[offset, offset + length)` to the engine.
   *
   * Marks the palette dirty per slice, not once per [write]. A listener that reads the palette between two
   * slices must see what the slices before it changed.
   */
  private fun writeToVt(data: ByteArray, offset: Int, length: Int) {
    writeStackCommitter.commit()
    paletteDirty = true // a write may change the palette (OSC 4 / 104 / RIS)

    // Feed [scratchWrite]-sized chunks.
    // An empty write still reaches the engine.
    var written = 0
    do {
      val chunk = minOf(length - written, WRITE_BUFFER_BYTES.toInt())
      MemorySegment.copy(data, offset + written, scratchWrite, C_BYTE, 0L, chunk)
      try {
        LibGhosttyVt.terminalVtWrite(terminal, scratchWrite, chunk.toLong())
      } catch (t: Throwable) {
        throw RuntimeException("ghostty_terminal_vt_write failed", t)
      }
      written += chunk
    }
    while (written < length)
  }

  override fun resize(geometry: TerminalGridGeometry) {
    ensureOpen()
    resizeStackCommitter.commit()
    sizeHandler.resize(terminal, geometry)
  }

  override fun setResizePullScrollback(pull: Boolean) {
    ensureOpen()
    try {
      scratchOut.set(C_BYTE, 0L, if (pull) 1 else 0)
      val r = LibGhosttyVt.terminalSet(terminal, GhosttyTerminalOption.RESIZE_PULL_SCROLLBACK.code, scratchOut)
      if (r != GhosttyResult.SUCCESS) {
        throw IllegalStateException("ghostty_terminal_set(RESIZE_PULL_SCROLLBACK) returned $r")
      }
    } catch (t: Throwable) {
      throw RuntimeException("ghostty_terminal_set(RESIZE_PULL_SCROLLBACK) failed", t)
    }
  }

  // ---- encoding input into PTY bytes ----

  override fun setOptionAsAlt(enabled: Boolean) {
    optionAsAlt = enabled
  }

  override fun encodeKeyEvent(event: TerminalKeyEvent): ByteArray {
    ensureOpen()
    try {
      LibGhosttyVt.keyEventSetAction(keyEvent, event.action.toGhostty().code).requireSuccess("ghostty_key_event_set_action")
      // TerminalKey mirrors GhosttyKey entry by entry, so the ordinal is the C value.
      LibGhosttyVt.keyEventSetKey(keyEvent, event.key.ordinal).requireSuccess("ghostty_key_event_set_key")
      LibGhosttyVt.keyEventSetMods(keyEvent, modsBits(event.modifiers)).requireSuccess("ghostty_key_event_set_mods")
      LibGhosttyVt.keyEventSetConsumedMods(keyEvent, modsBits(event.consumedModifiers))
        .requireSuccess("ghostty_key_event_set_consumed_mods")
      setKeyEventText(event.text)
      LibGhosttyVt.keyEventSetUnshiftedCodepoint(keyEvent, event.unshiftedCodepoint)
        .requireSuccess("ghostty_key_event_set_unshifted_codepoint")
      LibGhosttyVt.keyEventSetComposing(keyEvent, event.composing).requireSuccess("ghostty_key_event_set_composing")

      LibGhosttyVt.keyEncoderSetFromTerminal(keyEncoder, terminal).requireSuccess("ghostty_key_encoder_set_from_terminal")
      // No terminal mode carries this option, and set_from_terminal has just reset it.
      scratchOut.set(C_INT, 0L, (if (optionAsAlt) GhosttyOptionAsAlt.TRUE else GhosttyOptionAsAlt.FALSE).code)
      LibGhosttyVt.keyEncoderSet(keyEncoder, GhosttyKeyEncoderOption.MACOS_OPTION_AS_ALT.code, scratchOut)
        .requireSuccess("ghostty_key_encoder_set(MACOS_OPTION_AS_ALT)")
      return encodeToBytes { buf, size, outLen -> LibGhosttyVt.keyEncoderEncode(keyEncoder, keyEvent, buf, size, outLen) }
    } catch (t: Throwable) {
      throw RuntimeException("ghostty key encoding failed", t)
    }
  }

  override fun encodeMouseEvent(event: TerminalMouseEvent): ByteArray {
    ensureOpen()
    try {
      LibGhosttyVt.mouseEncoderSetFromTerminal(mouseEncoder, terminal).requireSuccess("ghostty_mouse_encoder_set_from_terminal")
      // The encoder converts surface pixels to cells; 1x1-pixel cells make the cell coordinates of
      // [event] pass through unchanged. SGR-pixels reports then carry cell-granularity values, which
      // is the best this cell-based API can do.
      scratchMouseSize.fill(0)
      scratchMouseSize.set(C_LONG, 0L, GhosttyLayouts.MOUSE_ENCODER_SIZE_BYTES)
      val (columns, rows) = size
      scratchMouseSize.set(C_INT, GhosttyLayouts.MOUSE_ENCODER_SIZE_OFF_SCREEN_WIDTH, columns)
      scratchMouseSize.set(C_INT, GhosttyLayouts.MOUSE_ENCODER_SIZE_OFF_SCREEN_HEIGHT, rows)
      scratchMouseSize.set(C_INT, GhosttyLayouts.MOUSE_ENCODER_SIZE_OFF_CELL_WIDTH, 1)
      scratchMouseSize.set(C_INT, GhosttyLayouts.MOUSE_ENCODER_SIZE_OFF_CELL_HEIGHT, 1)
      LibGhosttyVt.mouseEncoderSet(mouseEncoder, GhosttyMouseEncoderOption.SIZE.code, scratchMouseSize)
        .requireSuccess("ghostty_mouse_encoder_set(SIZE)")

      // Button-event tracking (mode 1002) reports motion only while a button is held.
      val anyButtonPressed = event.button != null && event.action != TerminalMouseAction.RELEASE
      scratchOut.set(C_BYTE, 0L, if (anyButtonPressed) 1 else 0)
      LibGhosttyVt.mouseEncoderSet(mouseEncoder, GhosttyMouseEncoderOption.ANY_BUTTON_PRESSED.code, scratchOut)
        .requireSuccess("ghostty_mouse_encoder_set(ANY_BUTTON_PRESSED)")

      LibGhosttyVt.mouseEventSetAction(mouseEvent, event.action.toGhostty().code).requireSuccess("ghostty_mouse_event_set_action")
      val button = event.button
      if (button != null) {
        LibGhosttyVt.mouseEventSetButton(mouseEvent, button.toGhostty().code).requireSuccess("ghostty_mouse_event_set_button")
      }
      else {
        LibGhosttyVt.mouseEventClearButton(mouseEvent).requireSuccess("ghostty_mouse_event_clear_button")
      }
      LibGhosttyVt.mouseEventSetMods(mouseEvent, modsBits(event.modifiers)).requireSuccess("ghostty_mouse_event_set_mods")
      scratchMousePosition.set(C_FLOAT, GhosttyLayouts.MOUSE_POSITION_OFF_X, event.column.toFloat())
      scratchMousePosition.set(C_FLOAT, GhosttyLayouts.MOUSE_POSITION_OFF_Y, event.row.toFloat())
      LibGhosttyVt.mouseEventSetPosition(mouseEvent, scratchMousePosition).requireSuccess("ghostty_mouse_event_set_position")

      return encodeToBytes { buf, size, outLen -> LibGhosttyVt.mouseEncoderEncode(mouseEncoder, mouseEvent, buf, size, outLen) }
    } catch (t: Throwable) {
      throw RuntimeException("ghostty mouse encoding failed", t)
    }
  }

  /** Run an encode call against [scratchEncode], growing it once on `OUT_OF_SPACE`; empty when nothing to send. */
  private inline fun encodeToBytes(encode: (buf: MemorySegment, size: Long, outLen: MemorySegment) -> GhosttyResult): ByteArray {
    scratchEncodeLen.set(C_LONG, 0L, 0L)
    var result = encode(scratchEncode, scratchEncode.byteSize(), scratchEncodeLen)
    if (result == GhosttyResult.OUT_OF_SPACE) {
      scratchEncode = scratchArena.allocate(scratchEncodeLen.get(C_LONG, 0L))
      result = encode(scratchEncode, scratchEncode.byteSize(), scratchEncodeLen)
    }
    if (result != GhosttyResult.SUCCESS) {
      throw IllegalStateException("encoding returned $result")
    }
    val len = scratchEncodeLen.get(C_LONG, 0L)
    if (len <= 0L) {
      return ByteArray(0)
    }
    return scratchEncode.asSlice(0L, len).toArray(C_BYTE)
  }

  /** Stage [text] in [scratchKeyText] and point the key event at it; the event borrows the buffer until re-set. */
  private fun setKeyEventText(text: String) {
    val bytes = text.encodeToByteArray()
    if (bytes.size > scratchKeyText.byteSize()) {
      scratchKeyText = scratchArena.allocate(bytes.size.toLong())
    }
    MemorySegment.copy(bytes, 0, scratchKeyText, C_BYTE, 0L, bytes.size)
    scratchKeyTextString.set(C_PTR, 0L, scratchKeyText)
    scratchKeyTextString.set(C_LONG, STRING_OFF_LEN, bytes.size.toLong())
    LibGhosttyVt.keyEventSetUtf8(keyEvent, scratchKeyTextString).requireSuccess("ghostty_key_event_set_utf8")
  }

  private fun modsBits(modifiers: Set<TerminalInputModifier>): Short {
    var bits = 0
    for (modifier in modifiers) {
      bits = bits or when (modifier) {
        TerminalInputModifier.SHIFT -> GhosttyMods.SHIFT
        TerminalInputModifier.CTRL -> GhosttyMods.CTRL
        TerminalInputModifier.ALT -> GhosttyMods.ALT
        TerminalInputModifier.SUPER -> GhosttyMods.SUPER
        TerminalInputModifier.CAPS_LOCK -> GhosttyMods.CAPS_LOCK
        TerminalInputModifier.NUM_LOCK -> GhosttyMods.NUM_LOCK
      }
    }
    return bits.toShort()
  }

  private fun TerminalKeyAction.toGhostty(): GhosttyKeyAction = when (this) {
    TerminalKeyAction.PRESS -> GhosttyKeyAction.PRESS
    TerminalKeyAction.RELEASE -> GhosttyKeyAction.RELEASE
    TerminalKeyAction.REPEAT -> GhosttyKeyAction.REPEAT
  }

  private fun TerminalMouseAction.toGhostty(): GhosttyMouseAction = when (this) {
    TerminalMouseAction.PRESS -> GhosttyMouseAction.PRESS
    TerminalMouseAction.RELEASE -> GhosttyMouseAction.RELEASE
    TerminalMouseAction.MOTION -> GhosttyMouseAction.MOTION
  }

  private fun TerminalMouseButton.toGhostty(): GhosttyMouseButton = when (this) {
    TerminalMouseButton.LEFT -> GhosttyMouseButton.LEFT
    TerminalMouseButton.RIGHT -> GhosttyMouseButton.RIGHT
    TerminalMouseButton.MIDDLE -> GhosttyMouseButton.MIDDLE
    TerminalMouseButton.WHEEL_UP -> GhosttyMouseButton.FOUR
    TerminalMouseButton.WHEEL_DOWN -> GhosttyMouseButton.FIVE
  }

  // ---- reading the grid ----

  override fun screenLine(row: Int): TerminalRow = buildRow(GhosttyPointTag.ACTIVE, row)

  override fun isScreenLineWrapped(row: Int): Boolean {
    ensureOpen()
    return readRowWrapped(GhosttyPointTag.ACTIVE, row)
  }

  override fun scrollbackLine(row: Int): TerminalRow = buildRow(GhosttyPointTag.HISTORY, row)

  override fun isScrollbackLineWrapped(row: Int): Boolean {
    ensureOpen()
    return readRowWrapped(GhosttyPointTag.HISTORY, row)
  }

  private fun buildRow(pointTag: GhosttyPointTag, y: Int): TerminalRow {
    ensureOpen()
    rowStyleCache.clear() // style ids are only comparable within one page; a row never spans pages
    val width = sizeHandler.columns
    val cells = ArrayList<Cell>(width)
    for (x in 0 until width) {
      cells.add(if (readCell(pointTag, x, y, scratchCellData)) scratchCellData.toCell() else Cell.Empty)
    }
    return TerminalRow(cells, wrapped = readRowWrapped(pointTag, y))
  }

  /**
   * Whether the row at ([pointTag], [y]) soft-wraps into the next one (`GHOSTTY_ROW_DATA_WRAP`); false when
   * the row is out of bounds. Read from the row behind the grid ref of its first cell.
   */
  private fun readRowWrapped(pointTag: GhosttyPointTag, y: Int): Boolean {
    scratchGridRef.fill(0.toByte())
    scratchPoint.fill(0.toByte())
    scratchPoint.set(C_INT, POINT_OFF_TAG, pointTag.code)
    scratchPoint.set(C_SHORT, POINT_OFF_X, 0)
    scratchPoint.set(C_INT, POINT_OFF_Y, y)
    try {
      if (LibGhosttyVt.terminalGridRef(terminal, scratchPoint, scratchGridRef) != GhosttyResult.SUCCESS) {
        return false // INVALID_VALUE: the row is out of bounds
      }
      val rowRead = LibGhosttyVt.gridRefRow(scratchGridRef, scratchRow)
      if (rowRead != GhosttyResult.SUCCESS) {
        logGridReadFailure("ghostty_grid_ref_row", rowRead)
        return false
      }
      scratchOut.set(C_BYTE, 0L, 0)
      val read = LibGhosttyVt.rowGet(scratchRow.get(C_LONG, 0L), GhosttyRowData.WRAP.code, scratchOut)
      if (read != GhosttyResult.SUCCESS) {
        logGridReadFailure("ghostty_row_get(WRAP)", read)
        return false
      }
      return scratchOut.get(C_BYTE, 0L).toInt() != 0
    } catch (t: Throwable) {
      throw RuntimeException("ghostty row read failed", t)
    }
  }

  // ---- change tracking ----

  override fun takeChanges(): ScreenChange {
    ensureOpen()
    try {
      if (LibGhosttyVt.renderStateUpdate(renderState, terminal) != GhosttyResult.SUCCESS) {
        return ScreenChange.All // conservative: repaint everything if the delta can't be read
      }
      scratchOut.set(C_INT, 0L, 0)
      if (LibGhosttyVt.renderStateGet(renderState, GhosttyRenderStateData.DIRTY.code, scratchOut) != GhosttyResult.SUCCESS) {
        return ScreenChange.All
      }
      val dirty = GhosttyRenderStateDirty.of(scratchOut.get(C_INT, 0L))
      if (dirty == GhosttyRenderStateDirty.FALSE) {
        return ScreenChange.None
      }
      // The global and per-row dirty layers are independent (render.h: resetting one does not reset the
      // other), so always drain the per-row flags — even on a FULL frame — so a later PARTIAL frame does
      // not re-report rows this frame already covered.
      val changedRows = collectAndClearDirtyRows()
      scratchOut.set(C_INT, 0L, GhosttyRenderStateDirty.FALSE.code)
      LibGhosttyVt.renderStateSet(renderState, GhosttyRenderStateOption.DIRTY.code, scratchOut)
      return when {
        dirty == GhosttyRenderStateDirty.FULL -> ScreenChange.All
        changedRows.isEmpty() -> ScreenChange.None
        else -> ScreenChange.Rows(changedRows)
      }
    } catch (t: Throwable) {
      throw RuntimeException("ghostty render-state dirty poll failed", t)
    }
  }

  override fun formatVt(): ByteArray? {
    ensureOpen()
    return GhosttyVtFormatter.format(terminal)
  }

  override fun markHistoryBoundary(): HistoryMark {
    ensureOpen()
    return GhosttyHistoryMark()
  }

  override fun encodeSnapshot(): ByteArray? {
    ensureOpen()
    if (customCommandSniffer.isInsideCommand) return null
    return GhosttySnapshot.encode(terminal)
  }

  override fun close() {
    if (closed) {
      return
    }
    closed = true
    var failure: Throwable? = null
    // Each step is isolated so that one native free failing does not skip (and thereby leak) the rest.
    fun free(action: () -> Unit) {
      try {
        action()
      } catch (t: Throwable) {
        val current = failure
        if (current == null) failure = t else current.addSuppressed(t)
      }
    }
    free { LibGhosttyVt.keyEventFree(keyEvent) }
    free { LibGhosttyVt.keyEncoderFree(keyEncoder) }
    free { LibGhosttyVt.mouseEventFree(mouseEvent) }
    free { LibGhosttyVt.mouseEncoderFree(mouseEncoder) }
    free { LibGhosttyVt.renderStateRowIteratorFree(rowIterSlot.get(C_PTR, 0L)) }
    free { LibGhosttyVt.renderStateFree(renderState) }
    free { LibGhosttyVt.terminalFree(terminal) }
    free { arena.close() }
    failure?.let { throw RuntimeException("freeing ghostty native handles failed", it) }
  }

  // ---- ghostty internals (private) ----

  // Invoked from native code (the upcall stub) during ghostty_terminal_vt_write.
  @Suppress("unused", "UNUSED_PARAMETER")
  private fun onWritePty(terminal: MemorySegment, userdata: MemorySegment, data: MemorySegment, len: Long) {
    val l = listener
    if (l == null || len <= 0L) {
      return
    }
    l.onRespondToHost(data.reinterpret(len).toArray(C_BYTE))
  }

  // Invoked from native code (the upcall stub) when the program rings the bell (BEL, 0x07).
  @Suppress("unused", "UNUSED_PARAMETER")
  private fun onBell(terminal: MemorySegment, userdata: MemorySegment) {
    listener?.onBell()
  }

  /**
   * Invoked from native code (the upcall stub) when the program reports progress via OSC 9;4; [report]
   * points at a borrowed `GhosttyTerminalProgressReport` valid only for this call.
   *
   * Never throws: an unmodeled state or an out-of-range percentage is dropped or coerced
   * rather than raised. An exception thrown out of an FFM upcall terminates the JVM.
   */
  @Suppress("unused", "UNUSED_PARAMETER")
  private fun onProgressReport(terminal: MemorySegment, userdata: MemorySegment, report: MemorySegment) {
    val struct = report.reinterpret(PROGRESS_REPORT_SIZE)
    val state = GhosttyTerminalProgressState.of(struct.get(C_INT, PROGRESS_REPORT_OFF_STATE)) ?: return
    // `progress` is -1 when the program omitted (or malformed) the percentage, otherwise 0..100.
    val percent = struct.get(C_BYTE, PROGRESS_REPORT_OFF_PROGRESS).toInt().takeIf { it in 0..100 }
    progressReport = when (state) {
      GhosttyTerminalProgressState.REMOVE -> null
      GhosttyTerminalProgressState.SET -> TerminalProgress(TerminalProgressState.NORMAL, percent)
      GhosttyTerminalProgressState.ERROR -> TerminalProgress(TerminalProgressState.ERROR, percent)
      GhosttyTerminalProgressState.INDETERMINATE -> TerminalProgress(TerminalProgressState.INDETERMINATE, percent)
      GhosttyTerminalProgressState.PAUSE -> TerminalProgress(TerminalProgressState.PAUSED, percent)
    }
  }

  /**
   * Invoked from native code (the upcall stub) when the program queries the color scheme (`CSI ? 996 n`).
   * Fills [out] (a `GhosttyColorScheme`) and returns true, or returns false to leave the query unanswered.
   */
  @Suppress("unused", "UNUSED_PARAMETER")
  private fun onColorSchemeQuery(terminal: MemorySegment, userdata: MemorySegment, out: MemorySegment): Boolean {
    val scheme = colorScheme ?: return false
    out.reinterpret(C_INT.byteSize()).set(C_INT, 0L, scheme.toGhostty().code)
    return true
  }

  /**
   * Read the cursor's drawing shape from the render state. Calls `render_state_update` to sync the
   * snapshot from the terminal; per render.h `update` only *accumulates* dirty (it never resets it),
   * so this does not disturb [takeChanges]' pull-based dirty tracking.
   */
  private fun readCursorShape(): CursorShape {
    ensureOpen()
    try {
      LibGhosttyVt.renderStateUpdate(renderState, terminal)
      scratchOut.set(C_INT, 0L, 0)
      if (LibGhosttyVt.renderStateGet(renderState, GhosttyRenderStateData.CURSOR_VISUAL_STYLE.code, scratchOut) != GhosttyResult.SUCCESS) {
        return CursorShape.BLOCK
      }
      return when (GhosttyCursorStyle.of(scratchOut.get(C_INT, 0L))) {
        GhosttyCursorStyle.BAR -> CursorShape.BAR
        GhosttyCursorStyle.UNDERLINE -> CursorShape.UNDERLINE
        // BLOCK, and BLOCK_HOLLOW (the unfocused-window render variant this headless engine never
        // emits), both surface as BLOCK; the embedder owns the hollow-on-unfocus decision.
        GhosttyCursorStyle.BLOCK, GhosttyCursorStyle.BLOCK_HOLLOW -> CursorShape.BLOCK
      }
    } catch (t: Throwable) {
      throw RuntimeException("ghostty render-state cursor shape read failed", t)
    }
  }

  /**
   * Read whether the cursor should currently blink from the render state (a C `bool`). Ghostty
   * computes this from the terminal modes, folding in both DECSCUSR odd/even parity and DEC private
   * mode 12. Uses the same render-state sync as [readCursorShape]; `render_state_update` only
   * accumulates dirty, so pull-based [takeChanges] is unaffected.
   */
  private fun readCursorBlinking(): Boolean {
    ensureOpen()
    try {
      LibGhosttyVt.renderStateUpdate(renderState, terminal)
      scratchOut.set(C_BYTE, 0L, 0.toByte())
      if (LibGhosttyVt.renderStateGet(renderState, GhosttyRenderStateData.CURSOR_BLINKING.code, scratchOut) != GhosttyResult.SUCCESS) {
        return false
      }
      return scratchOut.get(C_BYTE, 0L).toInt() != 0
    } catch (t: Throwable) {
      throw RuntimeException("ghostty render-state cursor blink read failed", t)
    }
  }

  /**
   * Populate the reusable row iterator from the current render state, then walk the viewport rows
   * (index 0 = top of the active screen), collecting the indices whose per-row dirty flag is set and
   * clearing each as it is consumed. Returns the changed active-screen row indices.
   */
  private fun collectAndClearDirtyRows(): IntArray {
    if (LibGhosttyVt.renderStateGet(renderState, GhosttyRenderStateData.ROW_ITERATOR.code, rowIterSlot) != GhosttyResult.SUCCESS) {
      return IntArray(0)
    }
    val iterator = rowIterSlot.get(C_PTR, 0L)
    val changed = ArrayList<Int>()
    var index = 0
    while (LibGhosttyVt.renderStateRowIteratorNext(iterator)) {
      scratchOut.set(C_BYTE, 0L, 0.toByte())
      val rowDirty = LibGhosttyVt.renderStateRowGet(iterator, GhosttyRenderStateRowData.DIRTY.code, scratchOut) == GhosttyResult.SUCCESS &&
                     scratchOut.get(C_BYTE, 0L).toInt() != 0
      if (rowDirty) {
        changed.add(index)
        LibGhosttyVt.renderStateRowSet(iterator, GhosttyRenderStateRowOption.DIRTY.code, scratchFalse)
      }
      index++
    }
    return changed.toIntArray()
  }

  /**
   * A [HistoryMark] backed by two ghostty tracked grid references (grid_ref_tracked.h).
   *
   * The [boundaryRef] pins the top of the active screen — the boundary between finalized scrollback
   * and the live screen. It follows that content as the screen scrolls, so [finalizedLineCount] stays exact
   * even after the scrollback byte cap begins evicting, where the raw [scrollbackRows] delta would plateau.
   *
   * The [tailRef] pins the newest history row. It helps to detect an erase of the history (`CSI 3 J`, a full reset): it frees
   * that row, and the library then reports the reference gone. The boundary alone cannot see such an erase:
   * it is on the active screen, which the erase leaves as it is.
   */
  private inner class GhosttyHistoryMark : HistoryMark {
    // A mark can be closed (its native refs freed) independently of the emulator, so it owns its own
    // arena + scratch rather than borrowing the emulator's shared one.
    private val markArena: Arena = Arena.ofShared()
    private val markPoint: MemorySegment = markArena.allocate(POINT)      // reused for track / set
    private val markCoord: MemorySegment = markArena.allocate(POINT_COORD)
    private val boundaryRef: MemorySegment = track(activeTop()) { markArena.close() }
    private val tailRef: MemorySegment = track(newestHistoryRow()) {
      LibGhosttyVt.trackedGridRefFree(boundaryRef)
      markArena.close()
    }
    private var markClosed = false

    override fun finalizedLineCount(): Int? {
      ensureOpen()
      ensureMarkOpen()
      if (screenY(tailRef) == null) {
        return null // the history above the boundary was erased, or evicted up to the boundary
      }
      // SCREEN y is the pinned line's absolute row: history occupies rows [0, scrollbackRows), then the
      // active screen. At anchor time the top active row is at y == scrollbackRows, so the number of
      // lines finalized since is the amount that absolute row has moved above the current boundary.
      val boundaryY = screenY(boundaryRef) ?: return null // the boundary was evicted from the bounded scrollback
      return scrollbackRows - boundaryY
    }

    override fun reset() {
      ensureOpen()
      ensureMarkOpen()
      repin(boundaryRef, activeTop())
      repin(tailRef, newestHistoryRow())
    }

    override fun close() {
      if (markClosed) {
        return
      }
      markClosed = true
      // Freeing a tracked ref is safe even after the terminal is freed (grid_ref_tracked.h), so this
      // works regardless of whether the emulator was closed first.
      try {
        try {
          LibGhosttyVt.trackedGridRefFree(boundaryRef)
        } finally {
          LibGhosttyVt.trackedGridRefFree(tailRef)
        }
      } catch (t: Throwable) {
        throw RuntimeException("ghostty_tracked_grid_ref_free failed", t)
      } finally {
        markArena.close()
      }
    }

    private fun ensureMarkOpen() {
      if (markClosed) {
        throw IllegalStateException("HistoryMark is closed")
      }
    }

    /** A new tracked ref at [point]. Runs [onFailure] before it throws, to free what the mark already holds. */
    private inline fun track(point: MemorySegment, onFailure: () -> Unit): MemorySegment {
      val outRef = markArena.allocate(C_PTR)
      val r = try {
        LibGhosttyVt.terminalGridRefTrack(terminal, point, outRef)
      } catch (t: Throwable) {
        onFailure()
        throw RuntimeException("ghostty_terminal_grid_ref_track failed", t)
      }
      if (r != GhosttyResult.SUCCESS) {
        onFailure()
        throw IllegalStateException("ghostty_terminal_grid_ref_track returned $r")
      }
      return outRef.get(C_PTR, 0L)
    }

    private fun repin(ref: MemorySegment, point: MemorySegment) {
      val r = try {
        LibGhosttyVt.trackedGridRefSet(ref, terminal, point)
      } catch (t: Throwable) {
        throw RuntimeException("ghostty_tracked_grid_ref_set failed", t)
      }
      if (r != GhosttyResult.SUCCESS) {
        throw IllegalStateException("ghostty_tracked_grid_ref_set returned $r")
      }
    }

    /** The SCREEN row of the cell that [ref] pins, or null when the library reports that row gone. */
    private fun screenY(ref: MemorySegment): Int? {
      val r = try {
        LibGhosttyVt.trackedGridRefPoint(ref, GhosttyPointTag.SCREEN.code, markCoord)
      } catch (t: Throwable) {
        throw RuntimeException("ghostty_tracked_grid_ref_point failed", t)
      }
      if (r == GhosttyResult.NO_VALUE) {
        return null
      }
      if (r != GhosttyResult.SUCCESS) {
        throw IllegalStateException("ghostty_tracked_grid_ref_point returned $r")
      }
      return markCoord.get(C_INT, POINT_COORD_OFF_Y)
    }

    /** [markPoint] filled with the top-left cell of the active screen: `ACTIVE (0, 0)`. */
    private fun activeTop(): MemorySegment = pointAt(GhosttyPointTag.ACTIVE, 0)

    /**
     * [markPoint] filled with the first cell of the newest history row. With no history, the point is the
     * active top instead: the tail then pins the boundary row and adds nothing to the boundary check.
     */
    private fun newestHistoryRow(): MemorySegment {
      val rows = scrollbackRows
      return if (rows > 0) pointAt(GhosttyPointTag.HISTORY, rows - 1) else activeTop()
    }

    private fun pointAt(tag: GhosttyPointTag, y: Int): MemorySegment {
      markPoint.fill(0.toByte())
      markPoint.set(C_INT, POINT_OFF_TAG, tag.code)
      markPoint.set(C_SHORT, POINT_OFF_X, 0.toShort())
      markPoint.set(C_INT, POINT_OFF_Y, y)
      return markPoint
    }
  }

  /** Fills a `GhosttyTerminalModeConfig` (`mode` in, `value` out) and reads it via [GhosttyTerminalData.MODE]. */
  private fun modeEnabled(mode: GhosttyMode): Boolean {
    ensureOpen()
    scratchOut.set(C_SHORT, 0L, mode.packed.toShort())
    scratchOut.set(C_BYTE, MODE_CONFIG_OFF_VALUE, 0.toByte())
    try {
      val r = LibGhosttyVt.terminalGet(terminal, GhosttyTerminalData.MODE.code, scratchOut)
      // Unknown modes return GHOSTTY_INVALID_VALUE; treat as "not enabled".
      return r == GhosttyResult.SUCCESS && scratchOut.get(C_BYTE, MODE_CONFIG_OFF_VALUE).toInt() != 0
    } catch (t: Throwable) {
      throw RuntimeException("ghostty_terminal_get(MODE) failed", t)
    }
  }

  private fun readTitle(): String {
    ensureOpen()
    scratchOut.fill(0.toByte()) // GhosttyString { const uint8_t* ptr; size_t len; }
    try {
      val r = LibGhosttyVt.terminalGet(terminal, GhosttyTerminalData.TITLE.code, scratchOut)
      if (r != GhosttyResult.SUCCESS) {
        return ""
      }
    } catch (t: Throwable) {
      throw RuntimeException("ghostty_terminal_get(TITLE) failed", t)
    }
    val ptr = scratchOut.get(C_LONG, 0L)
    val len = scratchOut.get(C_LONG, 8L)
    if (ptr == 0L || len <= 0L) {
      return ""
    }
    val bytes = MemorySegment.ofAddress(ptr).reinterpret(len).toArray(C_BYTE)
    return String(bytes, StandardCharsets.UTF_8)
  }

  /**
   * Resolve the cell at ([pointTag], x, y) into [out]; false when the point is out of
   * bounds, or (reported via [logGridReadFailure]) when the engine fails to read the
   * resolved cell.
   *
   * One `cell_get_multi` call covers every per-cell scalar; the expensive lookups run
   * only when those scalars say the cell has the data: graphemes for grapheme-cluster
   * cells, the URI for hyperlinked cells, and the style for a style id the current row
   * has not resolved yet (see [styleForId]).
   * A background-only cell (no text) carries its color directly in the cell instead of a style id,
   * so its [CellStyle] is built straight from that color, skipping [styleForId].
   */
  private fun readCell(pointTag: GhosttyPointTag, x: Int, y: Int, out: CellData): Boolean {
    ensureOpen()
    out.reset()
    scratchGridRef.fill(0.toByte())
    scratchPoint.fill(0.toByte())
    scratchPoint.set(C_INT, POINT_OFF_TAG, pointTag.code)
    scratchPoint.set(C_SHORT, POINT_OFF_X, x.toShort())
    scratchPoint.set(C_INT, POINT_OFF_Y, y)
    try {
      if (LibGhosttyVt.terminalGridRef(terminal, scratchPoint, scratchGridRef) != GhosttyResult.SUCCESS) {
        return false // INVALID_VALUE: the point is out of bounds
      }
      val cellRead = LibGhosttyVt.gridRefCell(scratchGridRef, scratchCell)
      if (cellRead != GhosttyResult.SUCCESS) {
        logGridReadFailure("ghostty_grid_ref_cell", cellRead)
        return false
      }
      val cell = scratchCell.get(C_LONG, 0L)
      val multiRead = LibGhosttyVt.cellGetMulti(cell, CELL_MULTI_KEYS.size.toLong(), scratchCellKeys, scratchCellValues, scratchCellWritten)
      if (multiRead != GhosttyResult.SUCCESS) {
        val failedKey = CELL_MULTI_KEYS.getOrNull(scratchCellWritten.get(C_LONG, 0L).toInt())
        logGridReadFailure("ghostty_cell_get_multi($failedKey)", multiRead)
        return false
      }
      out.codepoint = scratchCellOut.get(C_INT, CELL_OUT_OFF_CODEPOINT)
      out.wide = GhosttyCellWide.of(scratchCellOut.get(C_INT, CELL_OUT_OFF_WIDE))
      val contentTag = GhosttyCellContentTag.of(scratchCellOut.get(C_INT, CELL_OUT_OFF_CONTENT_TAG))
      if (contentTag == GhosttyCellContentTag.CODEPOINT_GRAPHEME) {
        out.combining = readGraphemeCombining()
      }
      out.style = when (contentTag) {
        // A background-only cell carries its color directly in the cell, not through a style id:
        // the engine skips the style map for a cell with no text.
        GhosttyCellContentTag.BG_COLOR_PALETTE -> {
          val index = scratchCellOut.get(C_BYTE, CELL_OUT_OFF_COLOR_PALETTE).toInt() and 0xFF
          backgroundOnlyStyle(GhosttyStyleColorTag.PALETTE, index)
        }
        GhosttyCellContentTag.BG_COLOR_RGB -> {
          val r = scratchCellOut.get(C_BYTE, CELL_OUT_OFF_COLOR_RGB).toInt() and 0xFF
          val g = scratchCellOut.get(C_BYTE, CELL_OUT_OFF_COLOR_RGB + 1).toInt() and 0xFF
          val b = scratchCellOut.get(C_BYTE, CELL_OUT_OFF_COLOR_RGB + 2).toInt() and 0xFF
          backgroundOnlyStyle(GhosttyStyleColorTag.RGB, (r shl 16) or (g shl 8) or b)
        }
        else -> styleForId(scratchCellOut.get(C_SHORT, CELL_OUT_OFF_STYLE_ID).toInt() and 0xFFFF)
      }
      if (scratchCellOut.get(C_BYTE, CELL_OUT_OFF_HAS_HYPERLINK).toInt() != 0) {
        out.hyperlink = readHyperlinkUri()
      }
      return true
    } catch (t: Throwable) {
      throw RuntimeException("ghostty cell read failed", t)
    }
  }

  /**
   * The [CellStyle] for a cell's [styleId], reading it through the current grid ref only when the
   * row being built has not resolved that id yet. Id 0 is always the default style; other ids are
   * page-local, which the per-row lifetime of [rowStyleCache] respects.
   */
  private fun styleForId(styleId: Int): CellStyle {
    if (styleId == 0) return CellStyle.Default
    return rowStyleCache.getOrPut(styleId) { readStyleFromGridRef() }
  }

  /**
   * The [CellStyle] of a background-only cell with the color [value] of kind [tag]. A painted background is a run
   * of equal cells, so the last style is kept and shared. The color is not page-local, so the style stays valid.
   */
  private fun backgroundOnlyStyle(tag: GhosttyStyleColorTag, value: Int): CellStyle {
    val last = lastBackgroundOnlyStyle
    if (last != null && last.tag == tag && last.value == value) return last.style
    val created = BackgroundOnlyStyle(tag, value, CellStyle(background = toColor(tag, value)))
    lastBackgroundOnlyStyle = created
    return created.style
  }

  /** Read the current grid ref's style; the default style if the engine fails the read. */
  private fun readStyleFromGridRef(): CellStyle {
    scratchStyle.fill(0.toByte())
    val styleRead = LibGhosttyVt.gridRefStyle(scratchGridRef, scratchStyle)
    if (styleRead != GhosttyResult.SUCCESS) {
      logGridReadFailure("ghostty_grid_ref_style", styleRead)
      return CellStyle.Default
    }
    val fgTag = GhosttyStyleColorTag.of(scratchStyle.get(C_BYTE, STYLE_OFF_FG).toInt() and 0xFF)
    val bgTag = GhosttyStyleColorTag.of(scratchStyle.get(C_BYTE, STYLE_OFF_BG).toInt() and 0xFF)
    val flags = scratchStyle.get(C_SHORT, STYLE_OFF_FLAGS).toInt() and 0xFFFF
    return CellStyle(
      foreground = toColor(fgTag, readColorValue(fgTag, STYLE_OFF_FG + STYLE_COLOR_OFF_VALUE)),
      background = toColor(bgTag, readColorValue(bgTag, STYLE_OFF_BG + STYLE_COLOR_OFF_VALUE)),
      bold = (flags and GhosttyStyleFlags.BOLD) != 0,
      faint = (flags and GhosttyStyleFlags.FAINT) != 0,
      italic = (flags and GhosttyStyleFlags.ITALIC) != 0,
      blink = (flags and GhosttyStyleFlags.BLINK) != 0,
      inverse = (flags and GhosttyStyleFlags.INVERSE) != 0,
      hidden = (flags and GhosttyStyleFlags.INVISIBLE) != 0,
      underline = when (GhosttySgrUnderline.of((flags and GhosttyStyleFlags.UNDERLINE_MASK) shr GhosttyStyleFlags.UNDERLINE_SHIFT)) {
        GhosttySgrUnderline.NONE -> Underline.NONE
        GhosttySgrUnderline.SINGLE -> Underline.SINGLE
        GhosttySgrUnderline.DOUBLE -> Underline.DOUBLE
        GhosttySgrUnderline.CURLY -> Underline.CURLY
        GhosttySgrUnderline.DOTTED -> Underline.DOTTED
        GhosttySgrUnderline.DASHED -> Underline.DASHED
      },
    )
  }

  /**
   * Records a grid read that failed where the C API contract permits no failure (the
   * grid ref was resolved successfully just before). The affected value falls back to
   * a safe default so one unreadable cell cannot take down the whole screen; logged
   * once per emulator because these reads run per cell on every repaint.
   */
  private fun logGridReadFailure(call: String, result: GhosttyResult) {
    if (!gridReadFailureLogged) {
      gridReadFailureLogged = true
      LOG.error("$call returned $result; affected reads fall back to defaults (reported once per emulator)")
    }
  }

  /** Read the current grid ref's OSC 8 hyperlink URI, or null if the cell carries no hyperlink. */
  private fun readHyperlinkUri(): String? {
    try {
      scratchUriLen.set(C_LONG, 0L, 0L)
      var r = LibGhosttyVt.gridRefHyperlinkUri(scratchGridRef, scratchUri, scratchUri.byteSize(), scratchUriLen)
      if (r == GhosttyResult.OUT_OF_SPACE) {
        scratchUri = scratchArena.allocate(scratchUriLen.get(C_LONG, 0L))
        r = LibGhosttyVt.gridRefHyperlinkUri(scratchGridRef, scratchUri, scratchUri.byteSize(), scratchUriLen)
      }
      if (r != GhosttyResult.SUCCESS) {
        // a no-hyperlink cell is SUCCESS + len 0
        logGridReadFailure("ghostty_grid_ref_hyperlink_uri", r)
        return null
      }
      val len = scratchUriLen.get(C_LONG, 0L)
      if (len <= 0L) {
        return null
      }
      return String(scratchUri.reinterpret(len).toArray(C_BYTE), StandardCharsets.UTF_8)
    } catch (t: Throwable) {
      throw RuntimeException("ghostty_grid_ref_hyperlink_uri failed", t)
    }
  }

  /**
   * The combining code points of the current grid ref's grapheme cluster: the code points after the
   * primary one (empty for a plain single-code-point cell, a spacer, or an empty cell). Grows
   * [scratchGraphemes] and retries on OUT_OF_SPACE.
   */
  private fun readGraphemeCombining(): List<Int> {
    try {
      scratchGraphemesLen.set(C_LONG, 0L, 0L)
      var capacity = scratchGraphemes.byteSize() / C_INT.byteSize()
      var r = LibGhosttyVt.gridRefGraphemes(scratchGridRef, scratchGraphemes, capacity, scratchGraphemesLen)
      if (r == GhosttyResult.OUT_OF_SPACE) {
        capacity = scratchGraphemesLen.get(C_LONG, 0L)
        scratchGraphemes = scratchArena.allocate(capacity * C_INT.byteSize())
        r = LibGhosttyVt.gridRefGraphemes(scratchGridRef, scratchGraphemes, capacity, scratchGraphemesLen)
      }
      if (r != GhosttyResult.SUCCESS) {
        // a text-less cell is SUCCESS + len 0
        logGridReadFailure("ghostty_grid_ref_graphemes", r)
        return emptyList()
      }
      val count = scratchGraphemesLen.get(C_LONG, 0L)
      if (count <= 1L) {
        return emptyList() // just the primary code point, or an empty cell
      }
      val combining = ArrayList<Int>((count - 1).toInt())
      for (i in 1 until count.toInt()) {
        combining.add(scratchGraphemes.get(C_INT, i.toLong() * C_INT.byteSize()))
      }
      return combining
    } catch (t: Throwable) {
      throw RuntimeException("ghostty_grid_ref_graphemes failed", t)
    }
  }

  /** For PALETTE: the index (0-255). For RGB: packed 0xRRGGBB. Else 0. */
  private fun readColorValue(tag: GhosttyStyleColorTag, valueOffset: Long): Int {
    if (tag == GhosttyStyleColorTag.PALETTE) {
      return scratchStyle.get(C_BYTE, valueOffset).toInt() and 0xFF
    }
    if (tag == GhosttyStyleColorTag.RGB) {
      val r = scratchStyle.get(C_BYTE, valueOffset).toInt() and 0xFF
      val g = scratchStyle.get(C_BYTE, valueOffset + 1).toInt() and 0xFF
      val b = scratchStyle.get(C_BYTE, valueOffset + 2).toInt() and 0xFF
      return (r shl 16) or (g shl 8) or b
    }
    return 0
  }

  private fun terminalGetU8(dataKind: GhosttyTerminalData): Int {
    ensureOpen()
    scratchOut.set(C_BYTE, 0L, 0.toByte())
    try {
      val r = LibGhosttyVt.terminalGet(terminal, dataKind.code, scratchOut)
      if (r != GhosttyResult.SUCCESS) {
        throw IllegalStateException("ghostty_terminal_get($dataKind) returned $r")
      }
    } catch (t: Throwable) {
      throw RuntimeException("ghostty_terminal_get failed", t)
    }
    return scratchOut.get(C_BYTE, 0L).toInt() and 0xFF
  }

  private fun terminalGetU16(dataKind: GhosttyTerminalData): Int {
    ensureOpen()
    scratchOut.set(C_SHORT, 0L, 0.toShort())
    val result = try {
      LibGhosttyVt.terminalGet(terminal, dataKind.code, scratchOut)
    }
    catch (t: Throwable) {
      throw RuntimeException("ghostty_terminal_get($dataKind) failed", t)
    }
    if (result != GhosttyResult.SUCCESS) {
      throw IllegalStateException("ghostty_terminal_get($dataKind) returned $result")
    }
    return scratchOut.get(C_SHORT, 0L).toInt() and 0xFFFF
  }

  private fun terminalGetInt(dataKind: GhosttyTerminalData): Int {
    ensureOpen()
    scratchOut.set(C_INT, 0L, 0)
    val result = try {
      LibGhosttyVt.terminalGet(terminal, dataKind.code, scratchOut)
    }
    catch (t: Throwable) {
      throw RuntimeException("ghostty_terminal_get($dataKind) failed", t)
    }
    if (result != GhosttyResult.SUCCESS) {
      throw IllegalStateException("ghostty_terminal_get($dataKind) returned $result")
    }
    return scratchOut.get(C_INT, 0L)
  }

  private fun terminalGetBool(dataKind: GhosttyTerminalData): Boolean {
    ensureOpen()
    scratchOut.set(C_BYTE, 0L, 0.toByte())
    try {
      val r = LibGhosttyVt.terminalGet(terminal, dataKind.code, scratchOut)
      if (r != GhosttyResult.SUCCESS) {
        return false
      }
    } catch (t: Throwable) {
      throw RuntimeException("ghostty_terminal_get failed", t)
    }
    return scratchOut.get(C_BYTE, 0L).toInt() != 0
  }

  private fun terminalGetSize(dataKind: GhosttyTerminalData): Long {
    ensureOpen()
    scratchOut.set(C_LONG, 0L, 0L)
    try {
      val r = LibGhosttyVt.terminalGet(terminal, dataKind.code, scratchOut)
      if (r != GhosttyResult.SUCCESS) {
        throw IllegalStateException("ghostty_terminal_get($dataKind) returned $r")
      }
    } catch (t: Throwable) {
      throw RuntimeException("ghostty_terminal_get failed", t)
    }
    return scratchOut.get(C_LONG, 0L)
  }

  /** Read an effective color (`GhosttyColorRgb` = 3 packed u8); null on `GHOSTTY_NO_VALUE` (unset). */
  private fun terminalGetRgb(dataKind: GhosttyTerminalData): TerminalColor.Rgb? {
    ensureOpen()
    scratchOut.fill(0.toByte())
    val r = try {
      LibGhosttyVt.terminalGet(terminal, dataKind.code, scratchOut)
    } catch (t: Throwable) {
      throw RuntimeException("ghostty_terminal_get failed", t)
    }
    if (r != GhosttyResult.SUCCESS) {
      return null
    }
    return TerminalColor.Rgb(
      scratchOut.get(C_BYTE, 0L).toInt() and 0xFF,
      scratchOut.get(C_BYTE, 1L).toInt() and 0xFF,
      scratchOut.get(C_BYTE, 2L).toInt() and 0xFF,
    )
  }

  /** Set a color option (`GhosttyColorRgb` = 3 packed u8). */
  private fun terminalSetRgb(option: GhosttyTerminalOption, color: TerminalColor.Rgb) {
    ensureOpen()
    try {
      scratchOut.set(C_BYTE, 0L, color.red.toByte())
      scratchOut.set(C_BYTE, 1L, color.green.toByte())
      scratchOut.set(C_BYTE, 2L, color.blue.toByte())
      val r = LibGhosttyVt.terminalSet(terminal, option.code, scratchOut)
      if (r != GhosttyResult.SUCCESS) {
        throw IllegalStateException("ghostty_terminal_set($option) returned $r")
      }
    } catch (t: Throwable) {
      throw RuntimeException("ghostty_terminal_set($option) failed", t)
    }
  }

  private fun ensureOpen() {
    if (closed) {
      throw IllegalStateException("GhosttyTerminalEmulator is closed")
    }
  }

  private fun CellData.toCell(): Cell {
    // Most cells of a screen are blank, so they share one instance.
    if (codepoint == 0 && wide == GhosttyCellWide.NARROW && style == CellStyle.Default && hyperlink == null) {
      return Cell.Empty
    }
    val cellWidth = when (wide) {
      GhosttyCellWide.NARROW -> CellWidth.NARROW
      GhosttyCellWide.WIDE -> CellWidth.WIDE
      GhosttyCellWide.SPACER_TAIL, GhosttyCellWide.SPACER_HEAD -> CellWidth.SPACER
    }
    return Cell(codepoint, cellWidth, style, hyperlink, combining)
  }

  // ANSI colors (0..15) surface as IndexedAnsi for the embedder to theme; extended palette colors
  // (16..255) surface as IndexedExtended, a live reference the embedder resolves via paletteColor()
  // so palette (OSC 4) changes are always reflected instead of being frozen onto a cell.
  private fun toColor(tag: GhosttyStyleColorTag, value: Int): TerminalColor = when (tag) {
    GhosttyStyleColorTag.PALETTE ->
      if (value < 16) TerminalColor.IndexedAnsi(value) else TerminalColor.IndexedExtended(value)
    GhosttyStyleColorTag.RGB -> TerminalColor.Rgb((value shr 16) and 0xFF, (value shr 8) and 0xFF, value and 0xFF)
    GhosttyStyleColorTag.NONE -> TerminalColor.Default
  }

  /**
   * Refresh [paletteCache] from ghostty if a write since the last refresh may have changed the palette
   * (OSC 4 / 104). One bulk `terminal_get` + a Kotlin copy; afterwards lookups are pure Kotlin.
   */
  private fun ensurePaletteLoaded() {
    if (!paletteDirty) {
      return
    }
    try {
      if (LibGhosttyVt.terminalGet(terminal, GhosttyTerminalData.COLOR_PALETTE.code, scratchPalette) != GhosttyResult.SUCCESS) {
        return // keep the prior cache and retry on the next read
      }
      for (i in 0 until 256) {
        val offset = i.toLong() * 3L
        val r = scratchPalette.get(C_BYTE, offset).toInt() and 0xFF
        val g = scratchPalette.get(C_BYTE, offset + 1L).toInt() and 0xFF
        val b = scratchPalette.get(C_BYTE, offset + 2L).toInt() and 0xFF
        paletteCache[i] = (r shl 16) or (g shl 8) or b
      }
      paletteDirty = false
    } catch (t: Throwable) {
      throw RuntimeException("ghostty_terminal_get(COLOR_PALETTE) failed", t)
    }
  }

  /**
   * Resolve palette [index] (0..255) to RGB, refreshing the Kotlin cache first if a write since the
   * last refresh may have dirtied it. Reached only via [paletteColor], so a frame that never resolves
   * a palette color triggers no reload.
   */
  private fun paletteRgb(index: Int): TerminalColor.Rgb {
    ensurePaletteLoaded()
    val packed = paletteCache[index]
    return TerminalColor.Rgb((packed shr 16) and 0xFF, (packed shr 8) and 0xFF, packed and 0xFF)
  }

  /** A background-only [style] and the raw color it was made from: [value] of kind [tag]. */
  private class BackgroundOnlyStyle(val tag: GhosttyStyleColorTag, val value: Int, val style: CellStyle)

  /** Mutable, reusable holder for a ghostty cell's raw content + style (avoids per-cell allocation). */
  private class CellData {
    var codepoint = 0
    var wide: GhosttyCellWide = GhosttyCellWide.NARROW
    var combining: List<Int> = emptyList()
    var hyperlink: String? = null
    var style: CellStyle = CellStyle.Default

    fun reset() {
      codepoint = 0
      wide = GhosttyCellWide.NARROW
      combining = emptyList()
      hyperlink = null
      style = CellStyle.Default
    }
  }

  companion object {
    /**
     * Creates a new native terminal.
     *
     * @param maxScrollbackBytes Maximum size, in bytes, of Ghostty's own scrollback pages.
     *   This is a page budget, not a text budget. It does not count characters,
     *   and it does not directly bound the retained text.
     *
     *   Ghostty stores every row in a fixed-size page. It evicts one whole page at a time, oldest
     *   first, and never evicts the page under the active viewport. Two pages is the enforced
     *   minimum, so a smaller budget silently becomes two pages.
     *
     *   One page holds a fixed byte size, about 400 KB, rounded up to the host's memory-page size. So
     *   the exact page size depends on the OS and the CPU architecture: about 400 KB on a 16 KB-page
     *   host (Apple Silicon macOS), about 392 KB on a typical 4 KB-page host (most x86_64 Linux).
     *
     *   Inside a page, every cell costs a fixed 8 bytes, whether it holds a character or is blank. A
     *   row of `cols` columns costs `8 * (cols + 1)` bytes; the `+1` is the row header. So:
     *   ```
     *   rowsPerPage = floor(pageGridBytes / (8 * (cols + 1)))
     *   ```
     *   `pageGridBytes` is the page's byte budget left after its style, grapheme, and hyperlink
     *   tables, about 383 KB on a 16 KB-page host. That gives about 591 rows per page at 80 columns,
     *   and about 317 rows per page at 150 columns.
     *
     *   A blank cell costs the same as a printed one. Sparse output (short lines) therefore retains
     *   far fewer real characters per byte than dense output (lines that fill the width).
     * @param maxContinuationBytes see [com.intellij.terminal.emulator.createTerminalEmulator].
     */
    fun create(initialGeometry: TerminalGridGeometry, maxScrollbackBytes: Long, maxContinuationBytes: Long = 0L): GhosttyTerminalEmulator {
      val terminal = Arena.ofConfined().use { callArena ->
        val outTerminal = callArena.allocate(C_PTR)
        val result = try {
          val (columns, rows) = initialGeometry.gridSize
          LibGhosttyVt.terminalNew(MemorySegment.NULL, outTerminal, columns.toShort(), rows.toShort())
        } catch (t: Throwable) {
          throw RuntimeException("ghostty_terminal_new failed", t)
        }
        if (result != GhosttyResult.SUCCESS) {
          throw IllegalStateException("ghostty_terminal_new returned $result")
        }
        val terminalHandle = outTerminal.get(C_PTR, 0L)
        try {
          // The scrollback budget is not a creation-time option: a fresh terminal starts at ghostty's own
          // default, so override it here, before any output can reach the engine. A limit of 0 disables
          // scrollback entirely.
          try {
            val maxScrollback = callArena.allocate(C_LONG) // size_t*
            maxScrollback.set(C_LONG, 0L, maxScrollbackBytes)
            val r = LibGhosttyVt.terminalSet(terminalHandle, GhosttyTerminalOption.SCROLLBACK_MAX_BYTES.code, maxScrollback)
            if (r != GhosttyResult.SUCCESS) {
              throw IllegalStateException("ghostty_terminal_set(SCROLLBACK_MAX_BYTES) returned $r")
            }
          } catch (t: Throwable) {
            throw RuntimeException("setting the scrollback byte limit failed", t)
          }

          // The tracking keeps only the sequences that start after it is on, so set it before any output.
          if (maxContinuationBytes > 0L) {
            try {
              val maxContinuation = callArena.allocate(C_LONG) // size_t*
              maxContinuation.set(C_LONG, 0L, maxContinuationBytes)
              val r = LibGhosttyVt.terminalSet(terminalHandle, GhosttyTerminalOption.CONTINUATION_MAX_BYTES.code, maxContinuation)
              if (r != GhosttyResult.SUCCESS) {
                throw IllegalStateException("ghostty_terminal_set(CONTINUATION_MAX_BYTES) returned $r")
              }
            } catch (t: Throwable) {
              throw RuntimeException("setting the continuation byte limit failed", t)
            }
          }
        }
        catch (t: Throwable) {
          try { LibGhosttyVt.terminalFree(terminalHandle) } catch (suppressed: Throwable) { t.addSuppressed(suppressed) }
          throw t
        }
        terminalHandle
      }
      return GhosttyTerminalEmulator(terminal, initialGeometry.cellSize)
    }

    /** See [com.intellij.terminal.emulator.restoreTerminalEmulator]. */
    fun restoreFromSnapshot(snapshot: ByteArray, cellSize: CellPixelSize): GhosttyTerminalEmulator =
      GhosttyTerminalEmulator(GhosttySnapshot.decode(snapshot), cellSize)
  }
}

/**
 * Capacity of the write buffer, and therefore the largest slice handed to the engine in one call. The
 * reworked terminal's read loop hands over at most 4096 chars per read, i.e. up to ~12 KB of UTF-8, so in
 * practice a write is a single chunk; anything larger is simply streamed through in several.
 */
private const val WRITE_BUFFER_BYTES: Long = 16L * 1024L

/**
 * The per-cell scalars fetched by `readCell`'s single `ghostty_cell_get_multi` call, in the order
 * their output slots are laid out in the output block (see the CELL_OUT_OFF_* offsets).
 */
private val CELL_MULTI_KEYS = arrayOf(
  GhosttyCellData.CODEPOINT,
  GhosttyCellData.CONTENT_TAG,
  GhosttyCellData.WIDE,
  GhosttyCellData.STYLE_ID,
  GhosttyCellData.HAS_HYPERLINK,
  GhosttyCellData.COLOR_PALETTE,
  GhosttyCellData.COLOR_RGB,
)

// Offsets of each key's output slot within the 20-byte output block in [CELL_MULTI_KEYS] order.
private const val CELL_OUT_OFF_CODEPOINT = 0L       // uint32_t
private const val CELL_OUT_OFF_CONTENT_TAG = 4L     // GhosttyCellContentTag
private const val CELL_OUT_OFF_WIDE = 8L            // GhosttyCellWide
private const val CELL_OUT_OFF_STYLE_ID = 12L       // uint16_t
private const val CELL_OUT_OFF_HAS_HYPERLINK = 14L  // bool
private const val CELL_OUT_OFF_COLOR_PALETTE = 15L  // uint8_t
private const val CELL_OUT_OFF_COLOR_RGB = 16L      // GhosttyColorRgb (3 packed uint8_t)
private val CELL_OUT_OFFSETS = longArrayOf(
  CELL_OUT_OFF_CODEPOINT,
  CELL_OUT_OFF_CONTENT_TAG,
  CELL_OUT_OFF_WIDE,
  CELL_OUT_OFF_STYLE_ID,
  CELL_OUT_OFF_HAS_HYPERLINK,
  CELL_OUT_OFF_COLOR_PALETTE,
  CELL_OUT_OFF_COLOR_RGB,
)

private val LOG: Logger = logger<GhosttyTerminalEmulator>()
