// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.emulator.impl.ghostty

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.terminal.emulator.impl.ghostty.bindings.GhosttyLayouts.C_BOOL
import com.intellij.terminal.emulator.impl.ghostty.bindings.GhosttyLayouts.C_BYTE
import com.intellij.terminal.emulator.impl.ghostty.bindings.GhosttyLayouts.C_INT
import com.intellij.terminal.emulator.impl.ghostty.bindings.GhosttyLayouts.C_LONG
import com.intellij.terminal.emulator.impl.ghostty.bindings.GhosttyLayouts.C_PTR
import com.intellij.terminal.emulator.impl.ghostty.bindings.GhosttyLayouts.C_SHORT
import com.intellij.terminal.emulator.impl.ghostty.bindings.GhosttyLayouts.MODE_CONFIG_OFF_VALUE
import com.intellij.terminal.emulator.impl.ghostty.bindings.GhosttyResult
import com.intellij.terminal.emulator.impl.ghostty.bindings.GhosttyTerminalData
import com.intellij.terminal.emulator.impl.ghostty.bindings.LibGhosttyVt
import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.MemorySegment
import java.lang.invoke.MethodHandle
import java.nio.charset.StandardCharsets

/**
 * Formats a terminal as the VT sequences that recreate it in another terminal of the same size.
 *
 * The output holds the scrollback and the active screen with their styles. It also restores the modes, the scrolling
 * region, the tab stops, the keyboard modes, the cursor and its style. It leaves the palette out, so the receiving
 * terminal keeps its own colors. Soft-wrapped rows stay one line, so the receiver wraps them again at its width.
 *
 * The library formats only the active screen. On the alternate screen, the output first holds the primary screen: a
 * copy of the terminal leaves the alternate screen the way the program entered it, and the copy is formatted. The
 * format of the alternate screen then starts with that mode, so the receiver enters the alternate screen over the
 * primary one, and shows the primary screen again when the program leaves the alternate screen.
 *
 * The output ends with the escape sequence or the UTF-8 character that the last write left unfinished. So the receiver
 * parses the next output from the same state: after `ESC[31`, the next `m` sets the color, and is not printed. The
 * terminal keeps these bytes only with its continuation tracking on (`CONTINUATION_MAX_BYTES`) and within its limit.
 * Otherwise no output can recreate the terminal, so the format fails, as the snapshot encode fails in the same state.
 */
internal object GhosttyVtFormatter {
  /** The extras of the VT output: every extra except the palette. */
  private const val EXTRAS: Int = GhosttyFormatterExtras.ALL and GhosttyFormatterExtras.PALETTE.inv()

  /**
   * The extras of the primary screen under the alternate screen. The modes and the scrolling region belong to the
   * terminal, not to a screen, so the format of the alternate screen restores them. Set before the alternate rows, they
   * would move those rows.
   */
  private const val PRIMARY_EXTRAS: Int =
    EXTRAS and (GhosttyFormatterExtras.MODES or GhosttyFormatterExtras.SCROLLING_REGION).inv()

  /** `GHOSTTY_TERMINAL_SCREEN_ALTERNATE`. */
  private const val ALTERNATE_SCREEN: Int = 1

  /**
   * The DEC private modes of the alternate screen, for [GhosttyTerminalData.MODE]. A DEC private mode id is its number.
   * 1049 clears the screen on entry, and saves the cursor on entry and restores it on exit.
   */
  private const val ALT_SCREEN_SAVE_CURSOR_MODE: Int = 1049

  /** The alternate screen that is cleared on exit. */
  private const val ALT_SCREEN_MODE: Int = 1047

  /** The legacy alternate screen, never cleared. */
  private const val ALT_SCREEN_LEGACY_MODE: Int = 47

  /** CAN: ends an unfinished escape sequence, so the sequence after it starts from the ground state. */
  private const val CANCEL: String = "\u0018"

  /**
   * Formats [terminal] as VT bytes, encoded as UTF-8. No other call may change [terminal] during the format.
   * Returns null when the last write left an unfinished input that [terminal] does not keep.
   *
   * @throws IllegalStateException if the library rejects a formatter call.
   * @throws RuntimeException if a native call fails.
   */
  fun format(terminal: MemorySegment): ByteArray? {
    try {
      val continuation = continuation(terminal)
      val exit = alternateScreenExit(terminal)
      val primary = if (exit == null) ByteArray(0) else formatPrimaryScreen(terminal, exit) ?: return null
      // Without a continuation, only the snapshot encode tells the ground state from an unfinished input that is not kept.
      if (continuation == null && exit == null && GhosttySnapshot.encode(terminal) == null) return null
      return concat(primary, formatActiveScreen(terminal), continuation ?: ByteArray(0))
    }
    catch (t: Throwable) {
      rethrowControlFlowException(t)
      if (t is IllegalStateException) throw t
      throw RuntimeException("ghostty VT formatting failed", t)
    }
  }

  private fun formatActiveScreen(terminal: MemorySegment, extras: Int = EXTRAS): ByteArray {
    return Arena.ofConfined().use { arena ->
      val outFormatter = arena.allocate(C_PTR)
      formatterTerminalNew(outFormatter, terminal).requireSuccess("ghostty_formatter_terminal_new")
      val formatter = outFormatter.get(C_PTR, 0L)
      try {
        configure(formatter, arena, extras)
        formatToBytes(formatter, arena)
      }
      finally {
        formatterFree(formatter)
      }
    }
  }

  /**
   * The sequence that leaves the alternate screen the way the program entered it, so a 1049 exit restores the saved
   * cursor. Null on the primary screen.
   */
  private fun alternateScreenExit(terminal: MemorySegment): String? {
    Arena.ofConfined().use { arena ->
      val screen = arena.allocate(C_INT)
      LibGhosttyVt.terminalGet(terminal, GhosttyTerminalData.ACTIVE_SCREEN.code, screen).requireSuccess("ghostty_terminal_get(ACTIVE_SCREEN)")
      if (screen.get(C_INT, 0L) != ALTERNATE_SCREEN) return null
      val mode = listOf(ALT_SCREEN_SAVE_CURSOR_MODE, ALT_SCREEN_MODE).firstOrNull { modeEnabled(terminal, it, arena) }
                 ?: ALT_SCREEN_LEGACY_MODE
      return "\u001b[?${mode}l"
    }
  }

  private fun modeEnabled(terminal: MemorySegment, mode: Int, arena: Arena): Boolean {
    val config = arena.allocate(C_INT) // GhosttyTerminalModeConfig: a uint16_t mode and a bool value
    config.set(C_SHORT, 0L, mode.toShort())
    config.set(C_BYTE, MODE_CONFIG_OFF_VALUE, 0.toByte())
    return LibGhosttyVt.terminalGet(terminal, GhosttyTerminalData.MODE.code, config) == GhosttyResult.SUCCESS &&
           config.get(C_BYTE, MODE_CONFIG_OFF_VALUE).toInt() != 0
  }

  /**
   * Formats the primary screen of [terminal] from a snapshot copy that leaves the alternate screen with [exit].
   * Null when the last write left an unfinished input that [terminal] does not keep, because the snapshot fails then.
   */
  private fun formatPrimaryScreen(terminal: MemorySegment, exit: String): ByteArray? {
    val snapshot = GhosttySnapshot.encode(terminal) ?: return null
    val copy = GhosttySnapshot.decode(snapshot)
    try {
      Arena.ofConfined().use { arena ->
        // The copy can continue an unfinished escape sequence of the terminal. CAN ends it, so the copy reads the exit.
        val bytes = (CANCEL + exit).toByteArray(StandardCharsets.US_ASCII)
        val data = arena.allocate(bytes.size.toLong())
        MemorySegment.copy(bytes, 0, data, C_BYTE, 0L, bytes.size)
        LibGhosttyVt.terminalVtWrite(copy, data, bytes.size.toLong())
      }
      return formatActiveScreen(copy, PRIMARY_EXTRAS)
    }
    finally {
      LibGhosttyVt.terminalFree(copy)
    }
  }

  /**
   * The bytes of the escape sequence or the UTF-8 character that the last write to [terminal] left unfinished, and empty
   * at the ground state. Null when the terminal cannot tell: its continuation tracking is off, or the unfinished input is
   * longer than the limit of the tracking. The library answers the same at the ground state then.
   */
  private fun continuation(terminal: MemorySegment): ByteArray? {
    Arena.ofConfined().use { arena ->
      val size = continuationSize(terminal, arena) ?: return null
      if (size == 0L) return ByteArray(0)
      val buffer = arena.allocate(size)
      val written = arena.allocate(C_LONG)
      continuationBuf(terminal, buffer, size, written).requireSuccess("ghostty_terminal_continuation_buf")
      return buffer.asSlice(0L, written.get(C_LONG, 0L)).toArray(C_BYTE)
    }
  }

  /**
   * Returns the size in bytes of the input that the last write to [terminal] left unfinished.
   * Zero means that the write left nothing unfinished.
   * Null means that the terminal does not keep that input: its continuation tracking is off,
   * or the input is longer than the limit of the tracking.
   */
  private fun continuationSize(terminal: MemorySegment, arena: Arena): Long? {
    val size = arena.allocate(C_LONG)
    size.set(C_LONG, 0L, 0L)
    // A size query: the NULL buffer has no space, so the result tells the parser state.
    val query = continuationBuf(terminal, MemorySegment.NULL, 0L, size)
    if (query == GhosttyResult.SUCCESS) {
      // No unfinished input. The continuation is empty.
      return 0L
    }
    if (query == GhosttyResult.OUT_OF_SPACE) {
      // Unfinished input that the terminal keeps. `size` holds its size.
      return size.get(C_LONG, 0L)
    }
    if (query == GhosttyResult.INVALID_VALUE) {
      // The tracking is off, or the unfinished input is over its limit.
      return null
    }
    throw IllegalStateException("ghostty_terminal_continuation_buf(NULL) returned $query")
  }

  /** Joins [parts] into one array of their total size, so no intermediate array of several megabytes exists. */
  private fun concat(vararg parts: ByteArray): ByteArray {
    val result = ByteArray(parts.sumOf { it.size })
    var offset = 0
    for (part in parts) {
      part.copyInto(result, offset)
      offset += part.size
    }
    return result
  }

  private fun configure(formatter: MemorySegment, arena: Arena, extrasValue: Int) {
    val emit = arena.allocate(C_INT)
    emit.set(C_INT, 0L, GhosttyFormatterFormat.VT.code)
    formatterSet(formatter, GhosttyFormatterOption.EMIT.code, emit).requireSuccess("ghostty_formatter_set(EMIT)")

    val unwrap = arena.allocate(C_BOOL)
    unwrap.set(C_BOOL, 0L, true)
    formatterSet(formatter, GhosttyFormatterOption.UNWRAP.code, unwrap).requireSuccess("ghostty_formatter_set(UNWRAP)")

    // Trailing spaces can carry a background color, and blank rows keep the screen height.
    val trim = arena.allocate(C_BOOL)
    trim.set(C_BOOL, 0L, false)
    formatterSet(formatter, GhosttyFormatterOption.TRIM.code, trim).requireSuccess("ghostty_formatter_set(TRIM)")

    val extras = arena.allocate(C_INT) // GhosttyFormatterExtras is a uint32_t
    extras.set(C_INT, 0L, extrasValue)
    formatterSet(formatter, GhosttyFormatterOption.EXTRAS.code, extras).requireSuccess("ghostty_formatter_set(EXTRAS)")
  }

  /** Queries the size of the output first, because the library formats into a caller buffer. */
  private fun formatToBytes(formatter: MemorySegment, arena: Arena): ByteArray {
    val written = arena.allocate(C_LONG)
    written.set(C_LONG, 0L, 0L)
    // A size query: the NULL buffer has no space, so OUT_OF_SPACE gives the size of a non-empty output.
    val query = formatterFormatBuf(formatter, MemorySegment.NULL, 0L, written)
    if (query == GhosttyResult.SUCCESS) {
      // An empty output.
      return ByteArray(0)
    }
    if (query != GhosttyResult.OUT_OF_SPACE) {
      throw IllegalStateException("ghostty_formatter_format_buf(NULL) returned $query")
    }
    val size = written.get(C_LONG, 0L)
    val buffer = arena.allocate(size)
    formatterFormatBuf(formatter, buffer, size, written).requireSuccess("ghostty_formatter_format_buf")
    return buffer.asSlice(0L, written.get(C_LONG, 0L)).toArray(C_BYTE)
  }

  private fun GhosttyResult.requireSuccess(call: String) {
    if (this != GhosttyResult.SUCCESS) {
      throw IllegalStateException("$call returned $this")
    }
  }

  /**
   * `ghostty_formatter_terminal_new` with the default allocator: creates a formatter of the active screen of [terminal].
   * [outFormatter] receives the `GhosttyFormatter` handle. The terminal must outlive the formatter.
   */
  private fun formatterTerminalNew(outFormatter: MemorySegment, terminal: MemorySegment): GhosttyResult =
    GhosttyResult.of(FORMATTER_TERMINAL_NEW.invokeExact(MemorySegment.NULL, outFormatter, terminal) as Int)

  /**
   * `ghostty_formatter_set`: sets one [GhosttyFormatterOption]. [value] points at the value of the C type of the option.
   * The formatter copies the value.
   */
  private fun formatterSet(formatter: MemorySegment, option: Int, value: MemorySegment): GhosttyResult =
    GhosttyResult.of(FORMATTER_SET.invokeExact(formatter, option, value) as Int)

  /**
   * `ghostty_formatter_format_buf`: formats the terminal into [buf] of [bufLen] bytes. [outWritten] receives the byte
   * count, or the required size on `OUT_OF_SPACE`. A [MemorySegment.NULL] [buf] queries the size.
   */
  private fun formatterFormatBuf(formatter: MemorySegment, buf: MemorySegment, bufLen: Long, outWritten: MemorySegment): GhosttyResult =
    GhosttyResult.of(FORMATTER_FORMAT_BUF.invokeExact(formatter, buf, bufLen, outWritten) as Int)

  private fun formatterFree(formatter: MemorySegment) {
    FORMATTER_FREE.invokeExact(formatter)
  }

  /**
   * `ghostty_terminal_continuation_buf`: copies into [buf] of [bufLen] bytes the escape sequence or the UTF-8 character
   * that the last write left unfinished. [outWritten] receives the byte count, or the required size on `OUT_OF_SPACE`.
   * A [MemorySegment.NULL] [buf] queries the size. `INVALID_VALUE` when the continuation tracking is off
   * (`CONTINUATION_MAX_BYTES`), or the unfinished input is longer than its limit.
   */
  private fun continuationBuf(terminal: MemorySegment, buf: MemorySegment, bufLen: Long, outWritten: MemorySegment): GhosttyResult =
    GhosttyResult.of(TERMINAL_CONTINUATION_BUF.invokeExact(terminal, buf, bufLen, outWritten) as Int)

  // `GhosttyResult ghostty_formatter_terminal_new(const GhosttyAllocator*, GhosttyFormatter*, GhosttyTerminal)`
  private val FORMATTER_TERMINAL_NEW: MethodHandle by lazy {
    LibGhosttyVt.downcall("ghostty_formatter_terminal_new", FunctionDescriptor.of(C_INT, C_PTR, C_PTR, C_PTR))
  }

  // `GhosttyResult ghostty_formatter_set(GhosttyFormatter, GhosttyFormatterOption, const void* value)`
  private val FORMATTER_SET: MethodHandle by lazy {
    LibGhosttyVt.downcall("ghostty_formatter_set", FunctionDescriptor.of(C_INT, C_PTR, C_INT, C_PTR))
  }

  // `GhosttyResult ghostty_formatter_format_buf(GhosttyFormatter, uint8_t* buf, size_t buf_len, size_t* out_written)`
  private val FORMATTER_FORMAT_BUF: MethodHandle by lazy {
    LibGhosttyVt.downcall("ghostty_formatter_format_buf", FunctionDescriptor.of(C_INT, C_PTR, C_PTR, C_LONG, C_PTR))
  }

  // `void ghostty_formatter_free(GhosttyFormatter)`
  private val FORMATTER_FREE: MethodHandle by lazy {
    LibGhosttyVt.downcall("ghostty_formatter_free", FunctionDescriptor.ofVoid(C_PTR))
  }

  // `GhosttyResult ghostty_terminal_continuation_buf(GhosttyTerminal, uint8_t* buf, size_t buf_len, size_t* out_written)`
  private val TERMINAL_CONTINUATION_BUF: MethodHandle by lazy {
    LibGhosttyVt.downcall("ghostty_terminal_continuation_buf", FunctionDescriptor.of(C_INT, C_PTR, C_PTR, C_LONG, C_PTR))
  }
}

/** `GhosttyFormatterFormat` (types.h) — the output format of a formatter. */
@Suppress("unused") // the complete format set is the API, referenced or not
internal enum class GhosttyFormatterFormat(val code: Int) {
  PLAIN(0),
  VT(1),
  HTML(2),
}

/** `GhosttyFormatterOption` (formatter.h) — key for `ghostty_formatter_set`. */
@Suppress("unused") // the complete option set is the API, referenced or not
internal enum class GhosttyFormatterOption(val code: Int) {
  /** Not a real option: `ghostty_formatter_set` rejects it. */
  INVALID(0),
  EMIT(1),
  UNWRAP(2),
  TRIM(3),
  SELECTION(4),
  EXTRAS(5),
}

/**
 * `GhosttyFormatterExtras` (formatter.h) bit values — the terminal state that a VT format adds to the text and its styles.
 * Only the extras that the bridge sets are listed.
 */
internal object GhosttyFormatterExtras {
  const val PALETTE: Int = 1 shl 0
  const val MODES: Int = 1 shl 1
  const val SCROLLING_REGION: Int = 1 shl 2

  /** `GHOSTTY_FORMATTER_EXTRAS_ALL`: every extra. */
  const val ALL: Int = 0xFFF
}
