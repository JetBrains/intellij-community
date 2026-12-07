// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.emulator

import org.jetbrains.annotations.ApiStatus

// A backend-agnostic terminal emulator API: feed it the bytes a child process writes to its PTY, then
// read back the resulting screen. No assumptions about the implementation (Ghostty, a pure-JVM
// emulator, …). The interface and its value types are self-contained and reference no engine; a
// concrete backend is obtained from the factory (see TerminalEmulatorFactory.kt).
//
// The API is split one file per concept, each named after its primary type, and every file in this
// package is part of that API:
//
//   TerminalEmulator.kt      the interface below — the only entry point
//   TerminalGrid.kt          the grid to read back: TerminalSize, CellPixelSize,
//                            TerminalGridGeometry, Cell (+ CellStyle, CellWidth,
//                            TerminalColor, Underline), TerminalRow and its StyledText
//                            projection (+ StyleRange, HyperlinkRange)
//   TerminalCursor.kt        Cursor, CursorShape
//   TerminalMouseModes.kt    MouseProtocol, MouseEncoding
//   TerminalKeyboardModes.kt KittyKeyboardFlag — the Kitty keyboard protocol flags
//   TerminalKeyEvents.kt     TerminalKeyEvent (+ TerminalKey, TerminalKeyAction) — key events to
//                            encode into PTY bytes
//   TerminalMouseEvents.kt   TerminalMouseEvent (+ TerminalMouseAction, TerminalMouseButton)
//   TerminalInputModifier.kt TerminalInputModifier — modifier state shared by both event types
//   TerminalProgress.kt      TerminalProgress, TerminalProgressState (OSC 9;4)
//   TerminalColorScheme.kt   ColorScheme — dark or light, for the color scheme query (CSI ? 996 n)
//   TerminalChangeTracking.kt ScreenChange, HistoryMark — what to repaint / append
//   TerminalListener.kt      TerminalListener, TerminalCustomCommandListener — the push callbacks
//   TerminalClipboard.kt     TerminalClipboardWrite (+ TerminalClipboardLocation,
//                            TerminalClipboardWriteResult) — a clipboard write of the program
//
// Add a new concept as its own file rather than growing this one; keep this list in sync.

/**
 * A VT terminal emulator. Feed it the bytes a child process writes to its PTY via [write], then read
 * the resulting screen back through [screenLine] / [scrollbackLine] and the state properties.
 *
 * Change tracking is pull-based: after writing, call [takeChanges] to learn what to repaint. There is
 * no push callback for screen damage (protocol responses are delivered via [TerminalListener]).
 *
 * Not thread-safe: serialize all calls (one thread, or an external lock).
 */
@ApiStatus.Internal
interface TerminalEmulator : AutoCloseable {

  // geometry
  val size: TerminalSize

  /**
   * Number of lines currently retained in scrollback of the primary screen.
   * The alternate screen has no scrollback, so this returns 0 while it is up.
   */
  val scrollbackRows: Int

  /** Process bytes emitted by the child process (PTY output). */
  fun write(data: ByteArray)

  fun write(text: String): Unit = write(text.encodeToByteArray())

  /**
   * Changes the grid size. The primary screen and its scrollback reflow if auto-wrap
   * (DECAWM) is on. See also [setResizePullScrollback].
   *
   * If mode 2048 is on, each call sends the in-band size report of [geometry] through
   * [TerminalListener.onRespondToHost], even when the geometry did not change.
   * The replies to the `XTWINOPS` size queries (`CSI 14/16/18/19 t`) use the cell pixel
   * size of the last `resize` call, or of the initial geometry before the first call.
   */
  fun resize(geometry: TerminalGridGeometry)

  /**
   * Sets whether [resize] may pull rows from scrollback back onto the screen. The default is `true`.
   *
   * With `true`, a row growth pulls rows back when the cursor is on the bottom row.
   * A column reflow that needs fewer rows also pulls rows back.
   *
   * With `false`, a row growth adds blank rows at the bottom, and the cursor keeps its row.
   * A column reflow keeps the same content on the top screen row.
   * A soft-wrapped line that still has a row on the screen can still unwrap back into view.
   *
   * Use `false` when the PTY keeps its own screen buffer without scrollback.
   * Windows ConPTY is the motivating case.
   * A full reset (RIS) keeps this setting.
   */
  fun setResizePullScrollback(pull: Boolean)

  // screen state (always current)
  val cursor: Cursor

  /**
   *  Current cursor drawing shape, as selected by the program via DECSCUSR (`CSI Ps SP q`)
   *  or the default value provided by [setDefaultCursorShape].
   */
  val cursorShape: CursorShape

  /**
   * Sets the shape the cursor gets until the program selects one itself via DECSCUSR (`CSI Ps SP q`),
   * or after DECSCUSR `0` or a full reset (RIS) restores the default. Never overrides a shape requested by a program.
   */
  fun setDefaultCursorShape(shape: CursorShape)

  /**
   * Whether the cursor should currently blink. Orthogonal to [cursorShape]: it reflects the effective
   * blink state the program requested, folding in both the DECSCUSR (`CSI Ps SP q`) odd/even parity
   * (`1`/`3`/`5` blink, `2`/`4`/`6` steady) and DEC private mode 12 (`CSI ?12 h` blink / `CSI ?12 l`
   * steady). The embedder decides how (and whether) to actually animate the caret.
   * The value from [setDefaultCursorBlinking] is used as the default.
   */
  val cursorBlinking: Boolean

  /** Same non-clobbering semantics as [setDefaultCursorShape], for the default blink state. */
  fun setDefaultCursorBlinking(blinking: Boolean)

  val title: String

  /**
   * Sets the name of the terminfo entry that the terminal runs as, for example `xterm-256color`.
   * The reply to the `XTGETTCAP` query `TN` reports it. Until the first call, the query gets no reply.
   *
   * @throws IllegalArgumentException if the backend rejects [name], for example a name longer than 128 bytes.
   */
  fun setTerminfoName(name: String)

  /**
   * Progress the running program reports via `OSC 9;4` (`ESC ] 9 ; 4 ; <state> [; <percent>] <terminator>`),
   * or null when none is being reported — nothing was reported yet, or the program removed its previous
   * report with `OSC 9;4;0`.
   *
   * Polled state rather than an event, like [title]: the last report stands until the program replaces or
   * removes it (a terminal reset does not clear it, since the sequence carries no screen state). A program
   * typically emits a long run of `OSC 9;4;1;<percent>` reports as its work advances, so an embedder driving
   * a progress indicator should compare against the value it last rendered.
   */
  val progress: TerminalProgress?

  /** Effective default foreground color (the embedder default, or a program OSC 10 override); null if unset. */
  val foregroundColor: TerminalColor.Rgb?

  /** Effective default background color (the embedder default, or a program OSC 11 override); null if unset. */
  val backgroundColor: TerminalColor.Rgb?

  /**
   * Sets the embedder default foreground color. [foregroundColor] and the reply to `OSC 10 ; ?` report it.
   * A program override (`OSC 10`) has priority until the program resets it (`OSC 110`).
   */
  fun setDefaultForegroundColor(color: TerminalColor.Rgb)

  /** Same semantics as [setDefaultForegroundColor], for [backgroundColor] and `OSC 11`. */
  fun setDefaultBackgroundColor(color: TerminalColor.Rgb)

  /**
   * Sets whether the embedder colors are dark or light. The reply to the color scheme query (`CSI ? 996 n`) reports it.
   * Until the first call, the query gets no reply.
   *
   * While the program enables the color scheme reports (mode 2031), each call with [sendReport] also sends a report (`CSI ? 997 ; Ps n`)
   * through [TerminalListener.onRespondToHost]. The report tells the program to query the embedder colors again.
   * So call this function for each change of the embedder colors, after the calls that set them.
   * Set [sendReport] to false when the colors do not change, for example for an emulator from [restoreTerminalEmulator].
   */
  fun setColorScheme(scheme: ColorScheme, sendReport: Boolean = true)

  /**
   * The current RGB of palette slot [index] (`0..255`), reflecting any program `OSC 4` overrides (and
   * `OSC 104` resets). Slots `0..15` are the ANSI colors; `16..255` the xterm cube + grayscale ramp.
   *
   * This is the palette against which [TerminalColor.IndexedExtended] colors resolve to
   * [TerminalColor.Rgb]; it also lets an embedder observe program-driven recoloring of the ANSI
   * `0..15` slots (which are surfaced as [TerminalColor.IndexedAnsi] rather than resolved). Cheap and
   * safe to call per frame.
   *
   * @throws IllegalArgumentException if [index] is outside `0..255`.
   */
  fun paletteColor(index: Int): TerminalColor.Rgb

  /**
   * Sets the embedder default colors of the ANSI palette slots `0..15`, in slot order. Slots `16..255` keep their defaults.
   * [paletteColor] and the reply to `OSC 4 ; n ; ?` report them.
   * A program override (`OSC 4`) has priority until the program resets it (`OSC 104`).
   *
   * @throws IllegalArgumentException if [colors] does not have exactly 16 entries.
   */
  fun setDefaultAnsiColors(colors: List<TerminalColor.Rgb>)

  /** True when the alternate screen buffer is active (e.g. a full-screen TUI). */
  val usingAlternateScreen: Boolean

  // input-relevant modes the UI must honor when encoding keys / mouse / paste
  val applicationCursorKeys: Boolean
  val applicationKeypad: Boolean
  val bracketedPaste: Boolean
  val mouseProtocol: MouseProtocol
  val mouseEncoding: MouseEncoding

  /**
   * The flags of the Kitty keyboard protocol the program has enabled; empty while the
   * protocol is off. While any flag is set, [encodeKeyEvent] encodes every key as the
   * protocol prescribes.
   */
  val kittyKeyboardFlags: Set<KittyKeyboardFlag>

  // encoding input into PTY bytes
  /**
   * Encodes [event] into the bytes the embedder should write to the PTY, honoring the terminal's
   * current input modes (application cursor keys / keypad, modifyOtherKeys, the Kitty keyboard
   * protocol, …). Empty when the event produces nothing — an unmodified modifier key, a release
   * outside the Kitty protocol, an event mid-IME-composition.
   */
  fun encodeKeyEvent(event: TerminalKeyEvent): ByteArray

  /**
   * Sets whether the macOS Option key acts as Alt in [encodeKeyEvent]. With `false`, the
   * default, Option composes text ("ƒ" for Option+F) and the text is sent. With `true`,
   * Option is the Alt modifier: an ESC prefix in legacy mode, and the Alt bit in the
   * `modifyOtherKeys` and Kitty encodings, which then carry no text. Has no effect on the
   * other platforms, where Alt is a modifier in any case.
   */
  fun setOptionAsAlt(enabled: Boolean)

  /**
   * Encodes [event] into the bytes the embedder should write to the PTY, honoring the terminal's
   * current mouse tracking mode and report format ([mouseProtocol] / [mouseEncoding]). Empty when the
   * event is not reported — mouse tracking off, or motion the active mode does not track.
   */
  fun encodeMouseEvent(event: TerminalMouseEvent): ByteArray

  /**
   * True while the program is inside a synchronized-output block (DEC mode 2026). Callers should
   * defer presenting frames until this is false, to avoid showing partial updates.
   *
   * Deferring is the caller's job alone: the mode gates *presentation* only, so the grid, the cursor and
   * [takeChanges] all keep advancing inside the block. Bound the wait with a timeout as well — nothing forces
   * a program to close its block, and once it stops writing there is no further input to re-check this flag
   * on, so an unbounded wait freezes the view for good.
   */
  val synchronizedOutput: Boolean

  // reading the grid
  /**
   * Row [row] of the active screen, 0-based from the top (valid range: `0 until size.rows`).
   * Out-of-range indices yield a row of empty cells rather than throwing.
   */
  fun screenLine(row: Int): TerminalRow

  /**
   * Whether row [row] of the active screen soft-wraps into the next one: the [TerminalRow.wrapped] of
   * [screenLine], but without reading the cells. Out-of-range indices yield `false`.
   */
  fun isScreenLineWrapped(row: Int): Boolean

  /**
   * Row [row] of scrollback, 0-based from the oldest retained line (valid range:
   * `0 until scrollbackRows`). Out-of-range indices yield a row of empty cells rather than throwing.
   */
  fun scrollbackLine(row: Int): TerminalRow

  /** The same as [isScreenLineWrapped], for row [row] of [scrollbackLine]. */
  fun isScrollbackLineWrapped(row: Int): Boolean

  /**
   * The VT bytes, UTF-8, that recreate this terminal in another terminal of the same [size]: the scrollback and the active
   * screen with their styles, then the modes, the cursor and the other terminal state. On the alternate screen, the text
   * first recreates the primary screen with its scrollback and cursor, so the receiver shows them when the program leaves
   * the alternate screen. The text leaves the palette out, so the receiving terminal keeps its own colors. A soft-wrapped
   * line stays one line, so the receiver wraps it again.
   *
   * The bytes end with the escape sequence or the UTF-8 character that the last [write] left unfinished. So the receiver
   * reads the next output from the same parser state. A half-finished UTF-8 character is not text yet, so decode the bytes
   * only when the writes ended at characters.
   *
   * Returns null if the last [write] did not finish an escape sequence or a UTF-8 character, and `maxContinuationBytes`
   * of [createTerminalEmulator] is zero or less than the length of that input. Then format again after the next [write].
   */
  fun formatVt(): ByteArray?

  // change tracking (pull); resets the pending set
  fun takeChanges(): ScreenChange

  /**
   * Creates a [HistoryMark] at the current boundary between finalized scrollback and the live active
   * screen, for incrementally appending scrolled-off lines to a growing document. See [HistoryMark].
   */
  fun markHistoryBoundary(): HistoryMark

  // events
  var listener: TerminalListener?

  /**
   * Listener for custom OSC 1341 commands sniffed out of the [write] stream, or null (the default) to
   * disable sniffing entirely. See [TerminalCustomCommandListener].
   */
  var customCommandListener: TerminalCustomCommandListener?

  /**
   * Encodes the state of the emulator into a snapshot. [restoreTerminalEmulator] decodes it into a new emulator.
   *
   * The snapshot keeps both screens with the history, the cursor and the saved cursor, the modes and the Kitty keyboard flags.
   * It also keeps the title, the colors with the program overrides, the default cursor style and the scrollback limit.
   * Input that the last [write] did not finish goes into the snapshot when `maxContinuationBytes` of [createTerminalEmulator] permits.
   *
   * A snapshot does not keep this state:
   * - [listener] and [customCommandListener];
   * - the color scheme of [setColorScheme];
   * - [progress];
   * - the cell pixel size, which [restoreTerminalEmulator] gets;
   * - the value of [setResizePullScrollback];
   * - the name of [setTerminfoName];
   * - the value of [setOptionAsAlt].
   *
   * The snapshot format belongs to the engine build. So restore a snapshot only with the same build.
   *
   * Returns null if the last [write] did not finish an escape sequence or a UTF-8 character,
   * and `maxContinuationBytes` is zero or less than the length of that input.
   * Also if [customCommandListener] is set and the last [write] can end inside an OSC 1341 custom command.
   * Then encode again after the next [write].
   *
   * @throws IllegalStateException if the engine fails the encode for another reason, for example out of memory.
   */
  fun encodeSnapshot(): ByteArray?

  /**
   * Releases the backend's resources (for the Ghostty backend, the native terminal and its FFM
   * arena). Idempotent: calling it more than once is a no-op. After close, every other member throws
   * [IllegalStateException].
   */
  override fun close()
}
