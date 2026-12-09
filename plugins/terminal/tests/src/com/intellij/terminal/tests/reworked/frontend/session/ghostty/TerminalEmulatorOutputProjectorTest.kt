// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.tests.reworked.frontend.session.ghostty

import com.intellij.terminal.emulator.ScreenChange
import com.intellij.terminal.emulator.TerminalCustomCommandListener
import com.intellij.terminal.emulator.TerminalEmulator
import com.intellij.terminal.emulator.TerminalGridGeometry
import com.intellij.terminal.emulator.TerminalRow
import com.intellij.terminal.emulator.TerminalSize
import com.intellij.terminal.emulator.createTerminalEmulator
import com.intellij.terminal.emulator.restoreTerminalEmulator
import com.intellij.terminal.frontend.session.ghostty.TerminalEmulatorOutputProjector
import com.intellij.terminal.tests.reworked.util.ESC
import com.intellij.terminal.tests.reworked.util.promptStartedOsc
import com.intellij.terminal.tests.reworked.util.semanticPromptOsc
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.plugins.terminal.session.impl.TerminalContentUpdatedEvent
import org.jetbrains.plugins.terminal.session.impl.dto.CursorShapeDto
import org.jetbrains.plugins.terminal.session.impl.dto.MouseFormatDto
import org.jetbrains.plugins.terminal.session.impl.dto.MouseModeDto
import org.jetbrains.plugins.terminal.session.impl.dto.Osc8HyperlinkDto
import org.jetbrains.plugins.terminal.session.impl.dto.TerminalStateDto
import org.jetbrains.plugins.terminal.session.impl.dto.TextStyleOptionDto
import org.junit.jupiter.api.Disabled
import org.jetbrains.plugins.terminal.session.impl.dto.TerminalProgressStatusDto
import org.junit.jupiter.api.Test

/**
 * Drives [TerminalEmulatorOutputProjector] directly: write VT bytes into an emulator, then call the projector,
 * all on the test thread. No session, no read loop, no polling - so a projection is exactly one call, and every
 * assertion is deterministic, unlike the session-level tests
 * ([com.intellij.terminal.tests.reworked.frontend.session.TerminalTextBufferEventsTest])
 * where the read thread races the poll.
 *
 * Covers what the projector alone decides: text and line separators, soft wrap, the absolute logical index and
 * its advance, the cursor, styles and colors, OSC 8 links, the state snapshot, the reset that ends exact
 * tracking, and the first update over an emulator from a snapshot.
 */
internal class TerminalEmulatorOutputProjectorTest {
  @Test
  fun `progress reports reach state without visible output`(): Unit = withProjector {
    val statuses = listOf(
      1 to TerminalProgressStatusDto.NORMAL,
      2 to TerminalProgressStatusDto.ERROR,
      3 to TerminalProgressStatusDto.INDETERMINATE,
      4 to TerminalProgressStatusDto.WARNING,
    )
    for ((code, status) in statuses) {
      write("\u001B]9;4;$code;42\u0007")
      val progress = projector.buildState(false, null).terminalProgressState
      assertThat(progress.status).isEqualTo(status)
      assertThat(progress.percent).isEqualTo(if (code == 3) 0 else 42)
    }
    write("\u001B]9;4;2\u0007")
    assertThat(projector.buildState(false, null).terminalProgressState.percent).isNull()
    write("\u001B]9;4;0\u0007")
    assertThat(projector.buildState(false, null).terminalProgressState.status).isEqualTo(TerminalProgressStatusDto.NONE)
  }


  // ---------------------------------------------------------------------------
  // Text and line separators
  // ---------------------------------------------------------------------------

  @Test
  fun `plain text is one logical line at index 0`(): Unit = withProjector {
    write("hello")

    val event = collectUpdate()
    assertThat(event.text).isEqualTo("hello")
    assertThat(event.startLineLogicalIndex).isEqualTo(0L)
    assertThat(event.cursorLogicalLineIndex).isEqualTo(0L)
    assertThat(event.cursorColumnIndex).isEqualTo(5)
  }

  @Test
  fun `a hard line end separates logical lines`(): Unit = withProjector {
    write("first\r\nsecond")

    val event = collectUpdate()
    assertThat(event.text).isEqualTo("first\nsecond")
    assertThat(event.cursorLogicalLineIndex).isEqualTo(1L)
    assertThat(event.cursorColumnIndex).isEqualTo(6)
  }

  @Test
  fun `trailing blank rows are trimmed`(): Unit = withProjector(rows = 24) {
    write("only")

    // The other 23 screen rows are blank and must not reach the event text.
    assertThat(collectUpdate().text).isEqualTo("only")
  }

  @Test
  fun `an untouched screen reports empty text`(): Unit = withProjector {
    assertThat(collectUpdate().text).isEmpty()
  }

  // ---------------------------------------------------------------------------
  // Soft wrap
  // ---------------------------------------------------------------------------

  @Test
  fun `a soft-wrapped line stays a single logical line`(): Unit = withProjector(columns = 80) {
    val wide = "W".repeat(200)
    write(wide)

    val event = collectUpdate()
    assertThat(event.text).isEqualTo(wide) // no '\n' at the 80-column row boundaries
    assertThat(event.cursorLogicalLineIndex).isEqualTo(0L)
    assertThat(event.cursorColumnIndex).isEqualTo(200)
  }

  @Test
  fun `a wrapped line straddling the finalize boundary is re-emitted whole`(): Unit = withProjector(columns = 80, rows = 3) {
    // One unbroken line that keeps scrolling its own rows into history, so a later boundary lands mid-line,
    // and the projector has to back up to the line's first row instead of reporting only its tail.
    write("A".repeat(240)) // exactly fills the 3-row screen
    collectUpdate()
    write("A".repeat(80))
    collectUpdate()
    write("A".repeat(80))

    val event = collectUpdate()
    assertThat(event.startLineLogicalIndex).isEqualTo(0L)
    assertThat(event.text).isEqualTo("A".repeat(400))
  }

  // ---------------------------------------------------------------------------
  // The absolute logical index
  // ---------------------------------------------------------------------------

  @Test
  fun `a later update reports only the newly finalized tail`(): Unit = withProjector {
    write((0 until 40).joinToString("\r\n") { "L%02d".format(it) })
    val first = collectUpdate()
    assertThat(first.startLineLogicalIndex).isEqualTo(0L)
    assertThat(first.text).contains("L00", "L39")

    write("\r\n" + (40 until 45).joinToString("\r\n") { "L%02d".format(it) })
    val second = collectUpdate()
    assertThat(second.startLineLogicalIndex).isGreaterThan(0L)
    assertThat(second.text).doesNotContain("L00")
    assertThat(second.cursorLogicalLineIndex).isEqualTo(44L)
  }

  @Test
  fun `the index advances by the logical lines finalized before this update`(): Unit = withProjector(rows = 3) {
    // A 3-row screen: every further line finalizes exactly one logical line. The index lags one update
    // behind, because the line finalized by this write is still re-reported by this update.
    write("a\r\nb\r\nc")
    assertThat(collectUpdate().startLineLogicalIndex).isEqualTo(0L)

    write("\r\nd") // finalizes "a", but this update still re-reports it
    assertThat(collectUpdate().startLineLogicalIndex).isEqualTo(0L)

    write("\r\ne")
    assertThat(collectUpdate().startLineLogicalIndex).isEqualTo(1L)

    write("\r\nf")
    assertThat(collectUpdate().startLineLogicalIndex).isEqualTo(2L)
  }

  @Test
  fun `an update with no new output repeats the screen at the same index`(): Unit = withProjector {
    write("stable")
    val first = collectUpdate()

    val second = collectUpdate()
    assertThat(second.startLineLogicalIndex).isEqualTo(first.startLineLogicalIndex)
    assertThat(second.text).isEqualTo(first.text)
  }

  @Test
  fun `a burst past the retained scrollback resets the index to 0`(): Unit = withProjector(maxScrollbackBytes = 1) {
    // maxScrollbackBytes is floored to two pages, so this burst finalizes far more than is retained.
    write((0 until 40).joinToString("\r\n") { "early-$it" })
    collectUpdate()
    write("\r\n" + (0 until 40).joinToString("\r\n") { "mid-$it" })
    assertThat(collectUpdate().startLineLogicalIndex).isGreaterThan(0L)

    write("\r\n" + (0 until 5_000).joinToString("\r\n") { "burst-$it" })
    val reset = collectUpdate()
    assertThat(reset.startLineLogicalIndex).isEqualTo(0L)
    assertThat(reset.text).contains("burst-4999")
  }

  // ---------------------------------------------------------------------------
  // Coalescing while the output is too fast to track
  // ---------------------------------------------------------------------------

  @Test
  fun `a big window inside a scrollback with room to spare still reports only the screen`(): Unit =
    withProjector(rows = 5, maxScrollbackBytes = 8 * 1024 * 1024) {
      // The scrollback holds far more than these rows, so the count stays trackable - the row count alone is
      // what makes reading it not worth the cost. This is the common case early in a session, and the reason
      // the threshold cannot be expressed against the retained scrollback.
      write((0 until 2_000).joinToString("\r\n") { "line-$it" })

      val event = collectUpdate()
      assertThat(event.startLineLogicalIndex).isEqualTo(0L)
      assertThat(event.text.split('\n'))
        .describedAs("only the screen, even though the history was still trackable")
        .hasSizeLessThanOrEqualTo(5)
      assertThat(event.text).contains("line-1999")
    }

  @Test
  fun `a window below the threshold is still reported in full`(): Unit =
    withProjector(rows = 5, maxScrollbackBytes = 8 * 1024 * 1024) {
      write((0 until 500).joinToString("\r\n") { "line-$it" })

      val event = collectUpdate()
      assertThat(event.startLineLogicalIndex).isEqualTo(0L)
      assertThat(event.text.split('\n')).hasSize(500)
      assertThat(event.text).contains("line-0", "line-499")
    }

  @Test
  fun `a window that outruns a small scrollback reads the retained rows at once`(): Unit =
    withProjector(columns = 215, rows = 5, maxScrollbackBytes = 1) {
      // 215 columns makes a row expensive, so the two-page floor retains only a few hundred rows: these
      // finalized rows outrun it while staying under the row-count threshold. The retained rows cost no
      // more to read than the rows of a normal update, so there is no deferral.
      write((0 until 600).joinToString("\r\n") { "line-$it" })

      val event = collectUpdate()
      assertThat(projector.isHistoryReplaced).isFalse()
      assertThat(event.startLineLogicalIndex).isEqualTo(0L)
      val lines = event.text.split('\n')
      assertThat(lines).describedAs("the whole retained scrollback, not just the screen").hasSizeGreaterThan(100)
      assertThat(lines.last()).isEqualTo("line-599")
    }

  @Test
  fun `a burst past the retained scrollback reports only the screen`(): Unit =
    withProjector(rows = 5, maxScrollbackBytes = DEFERRING_SCROLLBACK_BYTES) {
      write((0 until 5_000).joinToString("\r\n") { "burst-$it" })

      val event = collectUpdate()
      assertThat(event.startLineLogicalIndex).isEqualTo(0L)
      assertThat(event.text.split('\n'))
        .describedAs("only the screen, not the whole retained scrollback")
        .hasSizeLessThanOrEqualTo(5)
      assertThat(event.text).contains("burst-4999")
    }

  @Test
  fun `a wrapped line straddling the screen top is not truncated while only the screen is reported`(): Unit =
    withProjector(columns = 80, rows = 5, maxScrollbackBytes = DEFERRING_SCROLLBACK_BYTES) {
      // The burst ends with a 480-character line: six 80-column rows, so its first row is pushed into
      // history while the remaining five fill the screen.
      val wrapped = "A".repeat(480)
      write((0 until 5_000).joinToString("\r\n") { "burst-$it" } + "\r\n" + wrapped)

      val event = collectUpdate()
      assertThat(event.startLineLogicalIndex).isEqualTo(0L)
      assertThat(event.text)
        .describedAs("the line's first row is backed up out of history, so the line stays whole")
        .contains(wrapped)
    }

  @Test
  fun `further heavy output keeps reporting only the screen`(): Unit = withProjector(rows = 5, maxScrollbackBytes = DEFERRING_SCROLLBACK_BYTES) {
    write((0 until 5_000).joinToString("\r\n") { "b1-$it" })
    collectUpdate() // starts reporting the screen alone

    write("\r\n" + (0 until 500).joinToString("\r\n") { "b2-$it" }) // still far above the settle threshold
    val event = collectUpdate()
    assertThat(event.startLineLogicalIndex).isEqualTo(0L)
    assertThat(event.text.split('\n')).hasSizeLessThanOrEqualTo(5)
    assertThat(event.text).contains("b2-499")
  }

  @Test
  fun `a single finalized row keeps reporting only the screen`(): Unit =
    withProjector(rows = 5, maxScrollbackBytes = DEFERRING_SCROLLBACK_BYTES) {
      write((0 until 5_000).joinToString("\r\n") { "burst-$it" })
      collectUpdate()

      // One row is enough to count as "still running": the expensive read stays out of the burst.
      write("\r\ntrickle")
      val event = collectUpdate()
      assertThat(event.startLineLogicalIndex).isEqualTo(0L)
      assertThat(event.text.split('\n')).hasSizeLessThanOrEqualTo(5)
    }

  @Test
  fun `once the output stops the retained history is reported again`(): Unit =
    withProjector(rows = 5, maxScrollbackBytes = DEFERRING_SCROLLBACK_BYTES) {
      write((0 until 5_000).joinToString("\r\n") { "burst-$it" })
      collectUpdate()

      // Nothing was written since, so this update finalizes nothing and reads the history back.
      val event = collectUpdate()
      assertThat(event.startLineLogicalIndex).isEqualTo(0L)
      assertThat(event.text.split('\n'))
        .describedAs("the whole retained scrollback, not just the screen")
        .hasSizeGreaterThan(100)
    }

  @Test
  fun `exact tracking resumes after the output stops`(): Unit = withProjector(rows = 5, maxScrollbackBytes = DEFERRING_SCROLLBACK_BYTES) {
    write((0 until 5_000).joinToString("\r\n") { "burst-$it" })
    collectUpdate()
    collectUpdate() // stops, so this one re-reads the history

    write("\r\nnext")
    val event = collectUpdate()
    assertThat(event.startLineLogicalIndex)
      .describedAs("the index must grow again, not stay pinned at 0")
      .isGreaterThan(0L)
    assertThat(event.text).contains("next")
  }

  @Test
  fun `steady output keeps reporting only the screen until it pauses`(): Unit =
    withProjector(rows = 5, maxScrollbackBytes = DEFERRING_SCROLLBACK_BYTES) {
      write((0 until 5_000).joinToString("\r\n") { "burst-$it" })
      collectUpdate()

      // A trickle that never stops never settles - the documented cost of waiting for a full stop.
      repeat(5) {
        write("\r\nsteady-$it")
        assertThat(collectUpdate().text.split('\n')).hasSizeLessThanOrEqualTo(5)
      }

      // Only once it pauses does the history come back.
      assertThat(collectUpdate().text.split('\n')).hasSizeGreaterThan(100)
    }

  @Test
  fun `computeCursor stays consistent while only the screen is reported`(): Unit =
    withProjector(rows = 5, maxScrollbackBytes = DEFERRING_SCROLLBACK_BYTES) {
      write((0 until 5_000).joinToString("\r\n") { "burst-$it" })
      val event = collectUpdate()

      val (line, column) = projector.computeCursor()
      assertThat(line).isEqualTo(event.cursorLogicalLineIndex)
      assertThat(column).isEqualTo(event.cursorColumnIndex)
    }

  // ---------------------------------------------------------------------------
  // Cursor
  // ---------------------------------------------------------------------------

  @Test
  fun `computeCursor matches the cursor of the last content update`(): Unit = withProjector {
    write((0 until 40).joinToString("\r\n") { "L%02d".format(it) })
    val event = collectUpdate()

    val (line, column) = projector.computeCursor()
    assertThat(line).isEqualTo(event.cursorLogicalLineIndex)
    assertThat(column).isEqualTo(event.cursorColumnIndex)
  }

  @Test
  fun `computeCursor accumulates the column across a wrapped run`(): Unit = withProjector(columns = 80) {
    write("W".repeat(200))
    collectUpdate()

    val (line, column) = projector.computeCursor()
    assertThat(line).isEqualTo(0L)
    assertThat(column).isEqualTo(200)
  }

  @Test
  fun `cursorColumnIndex compacts a double-width run to its char offset, not its grid column`(): Unit = withProjector {
    // Five double-width CJK characters: ten grid columns (a WIDE cell plus a SPACER each), but five chars.
    write("生活習慣病")

    val event = collectUpdate()
    assertThat(event.text).isEqualTo("生活習慣病")
    assertThat(event.cursorColumnIndex).isEqualTo(5)
  }

  @Test
  fun `cursorColumnIndex compacts double-width characters mixed with narrow ones`(): Unit = withProjector {
    write("a生b活c") // 7 grid columns, 5 chars

    val event = collectUpdate()
    assertThat(event.text).isEqualTo("a生b活c")
    assertThat(event.cursorColumnIndex).isEqualTo(5)
  }

  @Test
  fun `computeCursor compacts a double-width run the same way as cursorColumnIndex`(): Unit = withProjector {
    write("生活習慣病")
    val event = collectUpdate()

    val (line, column) = projector.computeCursor()
    assertThat(line).isEqualTo(event.cursorLogicalLineIndex)
    assertThat(column).isEqualTo(event.cursorColumnIndex)
    assertThat(column).isEqualTo(5)
  }

  // ---------------------------------------------------------------------------
  // Styles and colors
  // ---------------------------------------------------------------------------

  @Test
  fun `an ANSI colored run is reported as a style range carrying the color index`(): Unit = withProjector {
    write(csi("31m") + "RED" + csi("0m") + "plain")

    val event = collectUpdate()
    assertThat(event.text).isEqualTo("REDplain")
    val red = event.styles.first { it.startOffset == 0L }
    assertThat(red.endOffset).isEqualTo(3L)
    assertThat(red.style.foreground?.colorIndex).isEqualTo(1) // SGR 31 = ANSI index 1
  }

  @Test
  fun `adjacent identical styles merge into one range`(): Unit = withProjector {
    write(csi("32m") + "AAA" + "BBB" + csi("0m") + "END")

    val green = collectUpdate().styles.filter { it.style.foreground?.colorIndex == 2 }
    assertThat(green).hasSize(1)
    assertThat(green.single().startOffset).isEqualTo(0L)
    assertThat(green.single().endOffset).isEqualTo(6L)
  }

  @Test
  fun `a style run continues across a soft wrap`(): Unit = withProjector(columns = 80) {
    write(csi("34m") + "B".repeat(100) + csi("0m"))

    val blue = collectUpdate().styles.filter { it.style.foreground?.colorIndex == 4 }
    assertThat(blue).hasSize(1)
    assertThat(blue.single().startOffset).isEqualTo(0L)
    assertThat(blue.single().endOffset).isEqualTo(100L)
  }

  @Test
  fun `an extended 256-color index is resolved against the palette`(): Unit = withProjector {
    write(csi("38;5;196m") + "X" + csi("0m"))

    val foreground = collectUpdate().styles.first { it.startOffset == 0L }.style.foreground
    assertThat(foreground?.colorIndex).describedAs("must be resolved, not shipped as an index").isNull()
    assertThat(foreground?.rgb).isNotNull()
  }

  @Test
  fun `a truecolor value is reported as rgb`(): Unit = withProjector {
    write(csi("38;2;10;20;30m") + "X" + csi("0m"))

    val foreground = collectUpdate().styles.first { it.startOffset == 0L }.style.foreground
    assertThat(foreground?.colorIndex).isNull()
    assertThat(foreground?.rgb).isEqualTo((10 shl 16) or (20 shl 8) or 30)
  }

  @Test
  fun `text attributes map to style options`(): Unit = withProjector {
    write(csi("1m") + csi("3m") + csi("4m") + csi("7m") + "X" + csi("0m"))

    assertThat(collectUpdate().styles.first { it.startOffset == 0L }.style.options).contains(
      TextStyleOptionDto.BOLD,
      TextStyleOptionDto.ITALIC,
      TextStyleOptionDto.UNDERLINED,
      TextStyleOptionDto.INVERSE,
    )
  }

  // ---------------------------------------------------------------------------
  // OSC 8 hyperlinks
  // ---------------------------------------------------------------------------

  @Test
  fun `an OSC8 hyperlink is reported as a link range`(): Unit = withProjector {
    val uri = "https://example.com/x"
    write("pre " + osc8(uri, "LINK") + " post")

    val event = collectUpdate()
    val start = event.text.indexOf("LINK").toLong()
    assertThat(event.osc8Hyperlinks).containsExactly(Osc8HyperlinkDto(start, start + "LINK".length, uri))
  }

  @Test
  fun `a link spanning a soft wrap stays one range`(): Unit = withProjector(columns = 80) {
    val uri = "https://example.com/wrapped"
    val linkText = "L".repeat(20)
    // 70 plain characters first, so the linked run crosses the 80-column row boundary.
    write("X".repeat(70) + osc8(uri, linkText) + "END")

    val event = collectUpdate()
    val start = event.text.indexOf(linkText).toLong()
    assertThat(event.osc8Hyperlinks).containsExactly(Osc8HyperlinkDto(start, start + linkText.length, uri))
  }

  @Test
  fun `unlinked text reports no hyperlinks`(): Unit = withProjector {
    write("plain text")

    assertThat(collectUpdate().osc8Hyperlinks).isEmpty()
  }

  // ---------------------------------------------------------------------------
  // The state snapshot
  // ---------------------------------------------------------------------------

  @Test
  fun `buildState reports the cursor, buffer and mouse modes`(): Unit = withProjector {
    val initial = getState()
    assertThat(initial.isCursorVisible).isTrue()
    assertThat(initial.isAlternateScreenBuffer).isFalse()
    assertThat(initial.mouseMode).isEqualTo(MouseModeDto.MOUSE_REPORTING_NONE)

    write(csi("?25l"))   // hide the cursor
    write(csi("?1049h")) // alternate screen
    write(csi("?1000h")) // normal mouse tracking
    write(csi("?1006h")) // SGR mouse encoding

    val changed = getState(isShellIntegrationEnabled = true)
    assertThat(changed.isCursorVisible).isFalse()
    assertThat(changed.isAlternateScreenBuffer).isTrue()
    assertThat(changed.mouseMode).isEqualTo(MouseModeDto.MOUSE_REPORTING_NORMAL)
    assertThat(changed.mouseFormat).isEqualTo(MouseFormatDto.MOUSE_FORMAT_SGR)
    assertThat(changed.isShellIntegrationEnabled).isTrue()
  }

  @Test
  fun `buildState folds the cursor shape and the blink flag together`(): Unit = withProjector {
    write(csi("4 q")) // DECSCUSR 4 = steady underline
    assertThat(getState().cursorShape).isEqualTo(CursorShapeDto.STEADY_UNDERLINE)

    write(csi("3 q")) // DECSCUSR 3 = blinking underline
    assertThat(getState().cursorShape).isEqualTo(CursorShapeDto.BLINK_UNDERLINE)
  }

  @Test
  fun `buildState reports the window title`(): Unit = withProjector {
    write(Char(27) + "]0;My Title" + Char(7))

    assertThat(getState().windowTitle).isEqualTo("My Title")
  }

  // ---------------------------------------------------------------------------
  // Resize
  // ---------------------------------------------------------------------------

  @Test
  fun `a resize that shrinks the screen finalizes rows without a write`(): Unit = withProjector(rows = 24) {
    write((0 until 15).joinToString("\r\n") { "R%02d".format(it) })
    collectUpdate()

    emulator.resize(TerminalSize(80, 5))

    assertThat(collectUpdate().text).contains("R14")
  }

  @Test
  fun `a narrowing resize reflows a long line without losing characters`(): Unit = withProjector(columns = 80) {
    write("A".repeat(100))
    collectUpdate()

    emulator.resize(TerminalSize(40, 24))

    assertThat(collectUpdate().text.count { it == 'A' }).isEqualTo(100)
  }

  @Test
  fun `a same-column height growth that recovers scrollback keeps exact tracking`(): Unit =
    withProjector(columns = 80, rows = 5) {
      // 20 lines into a 5-row screen: 15 scroll off into scrollback.
      write((0 until 20).joinToString("\r\n") { "R%02d".format(it) })
      collectUpdate()

      // Growing to 20 rows recovers all 15 of them back onto the screen (scrollbackRows drops to 0),
      // which must not be mistaken for a burst that overran the retained scrollback.
      emulator.resize(TerminalSize(80, 20))
      val event = collectUpdate()

      assertThat(projector.isHistoryReplaced).isFalse()
      assertThat(event.startLineLogicalIndex).isEqualTo(0L)
      assertThat(event.text.split('\n')).isEqualTo((0 until 20).map { "R%02d".format(it) })
    }

  @Test
  fun `a partial scrollback recovery on growth keeps the earlier anchor`(): Unit = withProjector(columns = 80, rows = 5) {
    write((0 until 30).joinToString("\r\n") { "R%02d".format(it) })
    val first = collectUpdate()
    assertThat(first.startLineLogicalIndex).isEqualTo(0L)

    // Growing to 15 rows recovers only some of the 25 scrolled-off lines; whatever remains in scrollback
    // must still be reported as unchanged, not wiped and restarted at index 0.
    emulator.resize(TerminalSize(80, 15))
    val event = collectUpdate()

    assertThat(projector.isHistoryReplaced).isFalse()
    assertThat(event.text.split('\n').last()).isEqualTo("R29")
  }

  @Test
  fun `a growth that recovers exactly one row does not trip the eviction fallback`(): Unit =
    withProjector(columns = 80, rows = 5) {
      // 20 lines into a 5-row screen: 15 scroll off into scrollback.
      write((0 until 20).joinToString("\r\n") { "R%02d".format(it) })
      collectUpdate()

      // Growing by a single row recovers exactly one scrolled-off line ("R14") - the smallest possible
      // resize, and the one case a "negative means evicted" heuristic would misclassify as unrecoverable.
      emulator.resize(TerminalSize(80, 6))
      val event = collectUpdate()

      assertThat(projector.isHistoryReplaced).isFalse()
      assertThat(event.startLineLogicalIndex).isEqualTo(14L)
      assertThat(event.text.split('\n')).isEqualTo((14..19).map { "R%02d".format(it) })
    }

  // --- a width change, which reflows -----------------------------------------

  @Test
  fun `a width growth that joins scrollback rows moves the anchor back`(): Unit = withProjector(columns = 10, rows = 4) {
    // Each 20-character line takes two rows at 10 columns, so 20 rows exist and 16 scroll off. The
    // screen then starts on line 8.
    val lines = numberedLines(count = 10, length = 20)
    write(lines.joinToString("\r\n"))
    assertThat(collectUpdate().startLineLogicalIndex).isEqualTo(0L)

    // At 40 columns each line fits one row, so 10 rows exist, and the screen starts on line 6.
    emulator.resize(TerminalSize(40, 4))
    val event = collectUpdate()

    assertThat(projector.isHistoryReplaced).isFalse()
    assertThat(event.startLineLogicalIndex).isEqualTo(6L)
    assertThat(event.text.split('\n')).isEqualTo(lines.subList(6, 10))
  }

  @Test
  fun `a width shrink that splits scrollback rows keeps the anchor`(): Unit = withProjector(columns = 40, rows = 4) {
    // Each 20-character line fits one row at 40 columns, so 10 rows exist and 6 scroll off.
    val lines = numberedLines(count = 10, length = 20)
    write(lines.joinToString("\r\n"))
    assertThat(collectUpdate().startLineLogicalIndex).isEqualTo(0L)

    // At 10 columns each line takes two rows. The split rows are not new output, so the anchor stays
    // on the line the previous update's screen started on.
    emulator.resize(TerminalSize(10, 4))
    val event = collectUpdate()

    assertThat(projector.isHistoryReplaced).isFalse()
    assertThat(event.startLineLogicalIndex).isEqualTo(6L)
    assertThat(event.text.split('\n')).isEqualTo(lines.subList(6, 10))
  }

  @Disabled(
    "KNOWN GAP: the history mark measures how far the visible screen expanded, so a width " +
    "shrink reports 1200 rows finalized. That is above HISTORY_REPLACE_LINES, so the projector sets " +
    "isHistoryReplaced, anchors at 0 and reports the visible screen alone, which is two logical lines. " +
    "Downstream that deletes every command block."
  )
  @Test
  fun `a width shrink that expands the screen past the replace threshold keeps the history`(): Unit =
    withProjector(columns = 200, rows = 50) {
    // Each 200-character line fits one row, so 80 rows exist, 30 scroll off, and the screen starts on
    // line 30.
    val lines = numberedLines(count = 80, length = 200)
    write(lines.joinToString("\r\n"))
    assertThat(collectUpdate().startLineLogicalIndex).isEqualTo(0L)

    // At 8 columns each line takes 25 rows, so the 50 screen rows become 1250. The mark follows the old
    // screen top, so it reports 1200 rows finalized, which is above HISTORY_REPLACE_LINES.
    emulator.resize(TerminalSize(8, 50))
    val event = collectUpdate()

    // A width shrink adds no output, so the anchor must stay on line 30 and the text must still hold
    // lines 30 to 79. A user reaches this by dragging a wide terminal narrow over a long history.
    assertThat(projector.isHistoryReplaced).isFalse()
    assertThat(event.startLineLogicalIndex).isEqualTo(30L)
    assertThat(event.text.split('\n')).isEqualTo(lines.subList(30, 80))
  }

  @Test
  fun `a narrowing to one column loses no character`(): Unit = withProjector(columns = 20, rows = 4) {
    write("A".repeat(60))
    collectUpdate()

    emulator.resize(TerminalSize(1, 4))
    val event = collectUpdate()

    assertThat(projector.isHistoryReplaced).isFalse()
    assertThat(event.startLineLogicalIndex).isEqualTo(0L)
    assertThat(event.text).isEqualTo("A".repeat(60))
  }

  @Test
  fun `a reflow that joins rows keeps one style run`(): Unit = withProjector(columns = 20, rows = 4) {
    // 30 red characters take two rows at 20 columns and one row at 40.
    write("$ESC[31m" + "R".repeat(30) + "$ESC[0m")
    collectUpdate()

    emulator.resize(TerminalSize(40, 4))
    val event = collectUpdate()

    assertThat(event.text).isEqualTo("R".repeat(30))
    assertThat(event.styles).hasSize(1)
    assertThat(event.styles.single().startOffset).isEqualTo(0L)
    assertThat(event.styles.single().endOffset).isEqualTo(30L)
  }

  // --- both dimensions at once -----------------------------------------------

  @Test
  fun `a growth in both dimensions moves the anchor back`(): Unit = withProjector(columns = 10, rows = 4) {
    val lines = numberedLines(count = 10, length = 20)
    write(lines.joinToString("\r\n"))
    collectUpdate()

    // At 40 columns 10 rows exist, and an 8-row screen starts on line 2.
    emulator.resize(TerminalSize(40, 8))
    val event = collectUpdate()

    assertThat(projector.isHistoryReplaced).isFalse()
    assertThat(event.startLineLogicalIndex).isEqualTo(2L)
    assertThat(event.text.split('\n')).isEqualTo(lines.subList(2, 10))
  }

  @Test
  fun `a shrink in both dimensions keeps the anchor`(): Unit = withProjector(columns = 10, rows = 4) {
    val lines = numberedLines(count = 10, length = 20)
    write(lines.joinToString("\r\n"))
    collectUpdate()

    // At 5 columns each line takes four rows, so 40 rows exist and a 2-row screen starts inside line 9.
    emulator.resize(TerminalSize(5, 2))
    val event = collectUpdate()

    assertThat(projector.isHistoryReplaced).isFalse()
    assertThat(event.startLineLogicalIndex).isEqualTo(8L)
    assertThat(event.text.split('\n')).isEqualTo(lines.subList(8, 10))
  }

  @Test
  fun `a width growth with a height shrink moves the anchor back`(): Unit = withProjector(columns = 10, rows = 4) {
    val lines = numberedLines(count = 10, length = 20)
    write(lines.joinToString("\r\n"))
    collectUpdate()

    // At 40 columns 10 rows exist, and a 3-row screen starts on line 7.
    emulator.resize(TerminalSize(40, 3))
    val event = collectUpdate()

    assertThat(projector.isHistoryReplaced).isFalse()
    assertThat(event.startLineLogicalIndex).isEqualTo(7L)
    assertThat(event.text.split('\n')).isEqualTo(lines.subList(7, 10))
  }

  @Test
  fun `a width shrink with a height growth re-emits the straddled line whole`(): Unit = withProjector(columns = 10, rows = 4) {
    val lines = numberedLines(count = 10, length = 20)
    write(lines.joinToString("\r\n"))
    collectUpdate()

    // At 5 columns each line takes four rows, and the height growth pulls six rows back from the scrollback.
    // So the 10-row screen starts inside line 7, and the window begins on a wrap continuation.
    // The projector must back up to that line's first row and report line 7 whole, not only its tail.
    emulator.resize(TerminalSize(5, 10))
    val event = collectUpdate()

    assertThat(projector.isHistoryReplaced).isFalse()
    assertThat(event.startLineLogicalIndex).isEqualTo(7L)
    assertThat(event.text.split('\n')).isEqualTo(lines.subList(7, 10))
  }

  @Test
  fun `a height shrink onto a wrapped row re-emits that line whole`(): Unit = withProjector(columns = 10, rows = 4) {
    // Each 30-character line takes three rows, so 15 rows exist and the 4-row screen starts on the last
    // row of line 3.
    val lines = numberedLines(count = 5, length = 30)
    write(lines.joinToString("\r\n"))
    collectUpdate()

    emulator.resize(TerminalSize(10, 2))
    val event = collectUpdate()

    assertThat(projector.isHistoryReplaced).isFalse()
    assertThat(event.startLineLogicalIndex).isEqualTo(3L)
    assertThat(event.text.split('\n')).isEqualTo(lines.subList(3, 5))
  }

  // --- the alternate screen --------------------------------------------------

  @Test
  fun `entering the alternate screen over a filled scrollback keeps the anchor at 0`(): Unit =
    withProjector(columns = 80, rows = 5) {
      // 20 lines put 15 into the scrollback, so the primary screen starts on line 15.
      write((0 until 20).joinToString("\r\n") { "R%02d".format(it) })
      assertThat(collectUpdate().startLineLogicalIndex).isEqualTo(0L)

      // The cursor keeps its column across the switch, so "ALT" starts three columns in, under "R19".
      write("$ESC[?1049h" + "ALT")
      val event = collectUpdate()

      // The alternate screen holds no scrollback and its output model starts empty, so this content must
      // be reported at index 0.
      assertThat(projector.isHistoryReplaced).isFalse()
      assertThat(event.startLineLogicalIndex).isEqualTo(0L)
      assertThat(event.text.split('\n')).isEqualTo(listOf("", "", "", "", "   ALT"))
    }

  @Test
  fun `a resize on the alternate screen keeps the anchor at 0`(): Unit = withProjector(columns = 80, rows = 5) {
    write((0 until 20).joinToString("\r\n") { "R%02d".format(it) })
    collectUpdate()
    write("$ESC[?1049h" + "ALT")
    collectUpdate()

    emulator.resize(TerminalSize(40, 10))
    val event = collectUpdate()

    // The alternate screen still holds only its own content, so the anchor must be 0.
    assertThat(projector.isHistoryReplaced).isFalse()
    assertThat(event.startLineLogicalIndex).isEqualTo(0L)
    assertThat(event.text.split('\n')).isEqualTo(listOf("", "", "", "", "   ALT"))
  }

  @Test
  fun `leaving the alternate screen after a resize restores the primary anchor`(): Unit =
    withProjector(columns = 80, rows = 5) {
      write((0 until 20).joinToString("\r\n") { "R%02d".format(it) })
      collectUpdate()
      write("$ESC[?1049h" + "ALT")
      collectUpdate()
      emulator.resize(TerminalSize(80, 10))
      collectUpdate()

      write("$ESC[?1049l")
      val event = collectUpdate()

      // On the primary screen the 20 lines now fit a 10-row screen with 10 in the scrollback, so the
      // anchor must be 10 and the text must hold lines 10 to 19.
      assertThat(projector.isHistoryReplaced).isFalse()
      assertThat(event.startLineLogicalIndex).isEqualTo(10L)
      assertThat(event.text.split('\n')).isEqualTo((10 until 20).map { "R%02d".format(it) })
    }

  @Test
  fun `the anchor stays inside the buffer after the alternate screen is left`(): Unit =
    withProjector(columns = 80, rows = 5) {
      write((0 until 20).joinToString("\r\n") { "R%02d".format(it) })
      collectUpdate()
      write("$ESC[?1049h" + "ALT")
      collectUpdate()
      emulator.resize(TerminalSize(80, 10))
      collectUpdate()
      write("$ESC[?1049l")
      collectUpdate()

      val event = collectUpdate()

      // The buffer holds 20 lines, numbered 0 to 19, so the screen top stays on line 10. A later update
      // with no new output must repeat the screen at that same anchor.
      assertThat(event.startLineLogicalIndex).isEqualTo(10L)
      assertThat(event.text.split('\n')).isEqualTo((10 until 20).map { "R%02d".format(it) })
    }

  @Test
  fun `the anchor never goes negative on the alternate screen`(): Unit = withProjector(columns = 80, rows = 24) {
    // 20 lines of 200 characters take three rows each at 80 columns, so 60 rows exist. The 24-row screen
    // leaves 36 rows in the scrollback, but those hold only 12 logical lines.
    write(numberedLines(count = 20, length = 200).joinToString("\r\n"))
    assertThat(collectUpdate().startLineLogicalIndex).isEqualTo(0L)

    write("$ESC[?1049h")
    val event = collectUpdate()

    // An anchor addresses a logical line of the output, so it can never be negative. The alternate
    // screen starts empty, so this one must be 0.
    assertThat(event.startLineLogicalIndex).isEqualTo(0L)
  }

  @Test
  fun `several resizes on the alternate screen between two updates keep the anchor at 0`(): Unit =
    withProjector(columns = 80, rows = 5) {
      write((0 until 20).joinToString("\r\n") { "R%02d".format(it) })
      collectUpdate()
      write("$ESC[?1049h" + "ALT")
      collectUpdate()

      // The alternate screen has to survive more than one reflow while it is active, the same as the
      // primary screen does in "several resizes between two updates report the final geometry".
      emulator.resize(TerminalSize(40, 10))
      emulator.resize(TerminalSize(100, 30))
      emulator.resize(TerminalSize(60, 12))
      val event = collectUpdate()

      // The anchor must still be 0: it never depends on the primary screenTopLogical, which these
      // resizes never touch either, since it tracks the primary screen alone.
      assertThat(projector.isHistoryReplaced).isFalse()
      assertThat(event.startLineLogicalIndex).isEqualTo(0L)
      assertThat(event.text).contains("ALT")
    }

  @Test
  fun `a large primary burst discovered only after returning from the alternate screen replaces the history`(): Unit =
    withProjector(columns = 80, rows = 5, maxScrollbackBytes = DEFERRING_SCROLLBACK_BYTES) {
      // This burst finalizes far more than is retained - but nothing reads it before the switch below, so
      // historyMark stays unaware of any of it.
      write((0 until 5_000).joinToString("\r\n") { "R%04d".format(it) })

      write("$ESC[?1049h" + "ALT")
      val altEvent = collectUpdate()

      // The alternate screen never touches historyMark or isHistoryReplaced, so it reports its own
      // content alone, with no sign of the huge burst still pending underneath on the primary screen.
      assertThat(projector.isHistoryReplaced).isFalse()
      assertThat(altEvent.startLineLogicalIndex).isEqualTo(0L)
      assertThat(altEvent.text).contains("ALT")

      write("$ESC[?1049l")
      val backEvent = collectUpdate()

      // Only now does the primary screen get its first read since the burst: historyMark reports far
      // more than HISTORY_REPLACE_LINES finalized, so the projector replaces the history exactly as it
      // would with no alternate-screen excursion in between - no exception, no corruption.
      assertThat(projector.isHistoryReplaced).isTrue()
      assertThat(backEvent.startLineLogicalIndex).isEqualTo(0L)
      assertThat(backEvent.text).contains("R4999")
    }

  @Disabled(
    "KNOWN GAP: the same width-shrink defect as `a width shrink that expands the screen past the " +
    "replace threshold keeps the history`, reached through the alternate screen instead. The resize " +
    "happens entirely while the alternate screen is up, so the primary reflow is discovered by the " +
    "first projection after the switch back. Measured: isHistoryReplaced is true and the update is the " +
    "visible screen alone, two logical lines starting at line 78, anchored at 0 - instead of lines 30 " +
    "to 79 anchored at 30. This case also pins the fix's shape: whatever lets the projector tell a " +
    "reflow from a burst has to survive an alternate-screen excursion, not just an in-place resize."
  )
  @Test
  fun `a width shrink performed on the alternate screen keeps the primary anchor on return`(): Unit =
    withProjector(columns = 200, rows = 50) {
      // Each 200-character line fits one row, so 80 rows exist, 30 scroll off, and the screen starts on
      // line 30.
      val lines = numberedLines(count = 80, length = 200)
      write(lines.joinToString("\r\n"))
      assertThat(collectUpdate().startLineLogicalIndex).isEqualTo(0L)

      write("$ESC[?1049h" + "ALT")
      collectUpdate()

      // A full-screen program is up, and the user drags the window narrow. Ghostty reflows the primary
      // screen too, and the projector sees none of it until the program exits.
      emulator.resize(TerminalSize(8, 50))
      collectUpdate()

      write("$ESC[?1049l")
      val event = collectUpdate()

      // Nothing was written to the primary screen, so its anchor must be the line the previous primary
      // update's screen started on, and the text must still hold lines 30 to 79.
      assertThat(projector.isHistoryReplaced).isFalse()
      assertThat(event.startLineLogicalIndex).isEqualTo(30L)
      assertThat(event.text.split('\n')).isEqualTo(lines.subList(30, 80))
    }

  @Test
  fun `a replaced history is restored on the first primary update after the alternate screen`(): Unit =
    withProjector(columns = 80, rows = 5, maxScrollbackBytes = DEFERRING_SCROLLBACK_BYTES) {
      // This burst finalizes far more than is retained.
      write((0 until 5_000).joinToString("\r\n") { "R%04d".format(it) })
      collectUpdate()
      assertThat(projector.isHistoryReplaced).isTrue()

      // The alternate screen neither reads nor clears the flag: it belongs to the primary screen.
      write("$ESC[?1049h" + "ALT")
      val altEvent = collectUpdate()
      assertThat(projector.isHistoryReplaced).isTrue()
      assertThat(altEvent.startLineLogicalIndex).isEqualTo(0L)
      assertThat(altEvent.text).contains("ALT")

      write("$ESC[?1049l")
      val backEvent = collectUpdate()

      // Nothing was written to the primary screen while the program ran, so this update finalizes
      // nothing - the signal the projector waits for to read the retained scrollback back in.
      assertThat(projector.isHistoryReplaced).isFalse()
      assertThat(backEvent.startLineLogicalIndex).isEqualTo(0L)
      assertThat(backEvent.text.split('\n'))
        .describedAs("the whole retained scrollback, not just the screen")
        .hasSizeGreaterThan(100)
      assertThat(backEvent.text).contains("R4999")
    }

  @Test
  fun `a second alternate screen reports its own frame, not the leftovers of the first`(): Unit =
    withProjector(columns = 80, rows = 5) {
      write("$ESC[?1049h$ESC[HA1\r\nA2\r\nA3")
      assertThat(collectUpdate().text).isEqualTo("A1\nA2\nA3")

      write("$ESC[?1049l")
      collectUpdate()

      // Mode 1049 clears the alternate screen on entry, so the second program's shorter frame must be
      // the whole update. The output model replaces from the reported line to its end, so a stale
      // "A2\nA3" tail here would stay in the document.
      write("$ESC[?1049h$ESC[HB1")
      val event = collectUpdate()

      assertThat(event.startLineLogicalIndex).isEqualTo(0L)
      assertThat(event.text).isEqualTo("B1")
    }

  @Test
  fun `a shrink of the alternate screen clips it, because Ghostty does not reflow it`(): Unit =
    withProjector(columns = 20, rows = 5) {
      write("$ESC[?1049h$ESC[H0123456789ABCDEFGHIJ")
      assertThat(collectUpdate().text).isEqualTo("0123456789ABCDEFGHIJ")

      // Ghostty resizes the alternate screen without a reflow, so the row is cut, not wrapped. A real
      // full-screen program redraws on SIGWINCH; this pins what the projector reports until it does.
      emulator.resize(TerminalSize(10, 5))
      val event = collectUpdate()

      assertThat(event.startLineLogicalIndex).isEqualTo(0L)
      assertThat(event.text).isEqualTo("0123456789")
    }

  // --- computeCursor() and the alternate screen ------------------------------

  @Test
  fun `computeCursor agrees with the update while the alternate screen is active`(): Unit =
    withProjector(columns = 80, rows = 5) {
      // 20 lines put 15 into the scrollback, so screenTopLogical sits at 15 - large enough that reusing
      // it by mistake on the alternate screen would be obvious.
      write((0 until 20).joinToString("\r\n") { "R%02d".format(it) })
      collectUpdate()

      write("$ESC[?1049h" + "ALT")
      val event = collectUpdate()

      // The update's own cursor field is computed inline, not through computeCursor() - so this pins the
      // two in agreement, catching computeCursor() falling back to the frozen primary screenTopLogical.
      assertThat(projector.computeCursor()).isEqualTo(event.cursorLogicalLineIndex to event.cursorColumnIndex)
    }

  @Test
  fun `computeCursor agrees with the update after the alternate screen is left`(): Unit =
    withProjector(columns = 80, rows = 5) {
      write((0 until 20).joinToString("\r\n") { "R%02d".format(it) })
      collectUpdate()
      write("$ESC[?1049h" + "ALT")
      collectUpdate()

      write("$ESC[?1049l")
      val event = collectUpdate()

      assertThat(projector.computeCursor()).isEqualTo(event.cursorLogicalLineIndex to event.cursorColumnIndex)
    }

  // --- a resize beside the other projector states ----------------------------

  @Test
  fun `a resize while the history is replaced resumes exact tracking`(): Unit =
    withProjector(columns = 80, rows = 5, maxScrollbackBytes = DEFERRING_SCROLLBACK_BYTES) {
      // This burst finalizes far more than is retained.
      write((0 until 5_000).joinToString("\r\n") { "R%04d".format(it) })
      collectUpdate()
      assertThat(projector.isHistoryReplaced).isTrue()

      // The lines are five characters wide, so this resize reflows nothing and finalizes no row. The
      // next update therefore ends the replacement and reads the retained window again.
      emulator.resize(TerminalSize(40, 5))
      val event = collectUpdate()

      assertThat(projector.isHistoryReplaced).isFalse()
      assertThat(event.startLineLogicalIndex).isEqualTo(0L)
      assertThat(event.text).contains("R4999")
    }

  @Test
  fun `several resizes between two updates report the final geometry`(): Unit = withProjector(columns = 10, rows = 4) {
    val lines = numberedLines(count = 10, length = 20)
    write(lines.joinToString("\r\n"))
    collectUpdate()

    emulator.resize(TerminalSize(20, 6))
    emulator.resize(TerminalSize(40, 8))
    emulator.resize(TerminalSize(40, 4))
    val event = collectUpdate()

    assertThat(projector.isHistoryReplaced).isFalse()
    assertThat(event.startLineLogicalIndex).isEqualTo(6L)
    assertThat(event.text.split('\n')).isEqualTo(lines.subList(6, 10))
  }

  @Test
  fun `a resize to the same size reports the screen at the same anchor`(): Unit = withProjector(columns = 10, rows = 4) {
    val lines = numberedLines(count = 10, length = 20)
    write(lines.joinToString("\r\n"))
    collectUpdate()

    emulator.resize(TerminalSize(10, 4))
    val event = collectUpdate()

    assertThat(projector.isHistoryReplaced).isFalse()
    assertThat(event.startLineLogicalIndex).isEqualTo(8L)
    assertThat(event.text.split('\n')).isEqualTo(lines.subList(8, 10))
  }

  @Test
  fun `the cursor after a resize agrees between the update and computeCursor`(): Unit =
    withProjector(columns = 10, rows = 4) {
      val lines = numberedLines(count = 10, length = 20)
      write(lines.joinToString("\r\n"))
      collectUpdate()

      // Line 9 fills its last row exactly, so the cursor rests on that row's final cell with
      // the wrap pending. The reflow leaves room after that cell, so the engine clears the
      // pending wrap and moves the cursor to the line end, column 20.
      emulator.resize(TerminalSize(40, 4))
      val event = collectUpdate()

      assertThat(event.cursorLogicalLineIndex).isEqualTo(9L)
      assertThat(event.cursorColumnIndex).isEqualTo(20)
      assertThat(projector.computeCursor()).isEqualTo(9L to 20)
    }

  // ---------------------------------------------------------------------------
  // The screen top
  // ---------------------------------------------------------------------------

  @Test
  fun `a screen that never scrolled starts at logical line 0`(): Unit = withProjector {
    write("hello")

    val event = collectUpdate()
    assertThat(event.screenTopLogicalLineIndex).isEqualTo(0L)
    assertThat(event.screenTopColumnIndex).isEqualTo(0)
  }

  @Test
  fun `the screen top advances by the logical lines finalized into history`(): Unit = withProjector(rows = 3) {
    // A 3-row screen: every further line finalizes exactly one logical line. Unlike startLineLogicalIndex,
    // which lags one update behind, the screen top counts every row already finalized.
    write("a\r\nb\r\nc")
    assertThat(collectUpdate().screenTopLogicalLineIndex).isEqualTo(0L)

    write("\r\nd") // finalizes "a"
    assertThat(collectUpdate().screenTopLogicalLineIndex).isEqualTo(1L)

    write("\r\ne")
    assertThat(collectUpdate().screenTopLogicalLineIndex).isEqualTo(2L)

    write("\r\nf")
    assertThat(collectUpdate().screenTopLogicalLineIndex).isEqualTo(3L)
  }

  @Test
  fun `Ctrl+L at a prompt keeps the screen as history and reports the redrawn prompt as the screen top`(): Unit =
    withProjector(rows = 4) {
      writeCommands()

      // Home plus CSI 2J, what a shell sends for Ctrl+L, then the redrawn prompt. At a prompt, libghostty
      // scrolls the screen into the history instead of erasing it.
      write(csi("H") + csi("2J") + PROMPT)
      val event = collectUpdate()

      // libghostty holds "$ echo 0" to the old prompt in its history, and the new prompt alone on the screen.
      // The four screen rows from logical line 3 on are new history rows.
      assertThat(event.startLineLogicalIndex).isEqualTo(3L)
      assertThat(event.text).isEqualTo("out1\n$ echo 2\nout2\n$ \n$ ")
      // The prompt is the screen top: that is what lets the view put it at the top of the viewport.
      assertThat(event.screenTopLogicalLineIndex).isEqualTo(7L)
      assertThat(event.screenTopColumnIndex).isEqualTo(0)
      assertThat(event.cursorLogicalLineIndex).isEqualTo(7L)
      assertThat(event.cursorColumnIndex).isEqualTo(2)
    }

  @Test
  fun `a wrapped line straddling the screen top reports a column`(): Unit = withProjector(columns = 80, rows = 3) {
    // One unbroken line long enough that its own rows scroll off. The screen then begins in the middle of
    // that single logical line, so the screen top keeps line 0 and carries the width of the row above it.
    write("A".repeat(240)) // exactly fills the 3-row screen
    collectUpdate()
    write("A".repeat(80)) // pushes the line's first row into history

    val event = collectUpdate()
    assertThat(event.screenTopLogicalLineIndex).isEqualTo(0L)
    assertThat(event.screenTopColumnIndex).isEqualTo(80)
  }

  @Test
  fun `the alternate screen reports its screen top at 0`(): Unit = withProjector(rows = 3) {
    write("a\r\nb\r\nc\r\nd\r\ne")
    val primary = collectUpdate()
    assertThat(primary.screenTopLogicalLineIndex).isGreaterThan(0L)

    write(csi("?1049h") + "full screen")
    val alternate = collectUpdate()
    assertThat(alternate.screenTopLogicalLineIndex).isEqualTo(0L)
    assertThat(alternate.screenTopColumnIndex).isEqualTo(0)

    // Leaving it restores the primary anchor, so the screen top comes back where it was.
    write(csi("?1049l"))
    assertThat(collectUpdate().screenTopLogicalLineIndex).isEqualTo(primary.screenTopLogicalLineIndex)
  }

  // ---------------------------------------------------------------------------
  // Erasing the scrollback (CSI 3J)
  // ---------------------------------------------------------------------------

  @Test
  fun `an erase of the scrollback resets tracking to index 0 at once`(): Unit = withProjector(rows = 4) {
    // 7 lines on a 4-row screen: three scroll off into scrollback.
    write((0 until 7).joinToString("\r\n") { "L$it" })
    collectUpdate()

    write(csi("2J") + csi("3J") + csi("H"))
    val event = collectUpdate()

    assertThat(projector.isHistoryReplaced).isFalse()
    assertThat(event.startLineLogicalIndex).isEqualTo(0L)
    assertThat(event.text).describedAs("no line from before the erase may survive").doesNotContain("L")
    assertThat(event.screenTopLogicalLineIndex).isEqualTo(0L)
    assertThat(event.screenTopColumnIndex).isEqualTo(0)
  }

  @Test
  fun `exact tracking continues without a pause after an erase`(): Unit = withProjector(rows = 4) {
    write((0 until 7).joinToString("\r\n") { "L$it" })
    collectUpdate()
    write(csi("2J") + csi("3J") + csi("H"))
    collectUpdate()
    assertThat(projector.isHistoryReplaced).isFalse()

    // No idle poll in between to "settle" first - two immediate writes, incrementally tracked exactly,
    // with isHistoryReplaced never becoming true.
    write((0 until 10).joinToString("\r\n") { "after$it" })
    collectUpdate()
    write("\r\nmore")
    val event = collectUpdate()

    assertThat(projector.isHistoryReplaced).isFalse()
    assertThat(event.startLineLogicalIndex).isGreaterThan(0L)
    assertThat(event.text).doesNotContain("L")
    assertThat(event.text).contains("more")
  }

  @Test
  fun `clear that erases the scrollback first keeps previous screen in scrollback`(): Unit = withProjector(rows = 4) {
    writeCommands()
    // The echo of Enter scrolls "out1" into the history, and an update reports it before the command runs.
    write("clear\r\n")
    collectUpdate()

    // The macOS clear: CSI 3J, then CSI 2J. The erase of the screen at a prompt scrolls it into the empty history.
    write(semanticPromptOsc("C") + csi("3J") + csi("H") + csi("2J") + semanticPromptOsc("D;0") + PROMPT)
    val event = collectUpdate()

    // libghostty holds the erased screen as its history, and nothing from before it: the update replaces all.
    assertThat(projector.isHistoryReplaced).isFalse()
    assertThat(event.startLineLogicalIndex).isEqualTo(0L)
    assertThat(event.text).isEqualTo("$ echo 2\nout2\n$ clear\n$ ")
    assertThat(event.screenTopLogicalLineIndex).isEqualTo(3L)
    assertThat(event.screenTopColumnIndex).isEqualTo(0)
    assertThat(event.cursorLogicalLineIndex).isEqualTo(3L)
    assertThat(event.cursorColumnIndex).isEqualTo(2)
  }

  @Test
  fun `clear that erases the scrollback last keeps nothing, with no pause`(): Unit = withProjector(rows = 4) {
    writeCommands()
    write("clear\r\n")
    collectUpdate()

    // The ncurses clear: CSI 2J scrolls the screen into the history, and CSI 3J erases all of it.
    write(semanticPromptOsc("C") + csi("H") + csi("2J") + csi("3J") + semanticPromptOsc("D;0") + PROMPT)
    val event = collectUpdate()

    assertThat(projector.isHistoryReplaced).isFalse()
    assertThat(event.startLineLogicalIndex).isEqualTo(0L)
    assertThat(event.text).isEqualTo("$ ")
    assertThat(event.screenTopLogicalLineIndex).isEqualTo(0L)
    assertThat(event.cursorLogicalLineIndex).isEqualTo(0L)
    assertThat(event.cursorColumnIndex).isEqualTo(2)
  }

  // ---------------------------------------------------------------------------
  // Two updates from one write
  // ---------------------------------------------------------------------------

  @Test
  fun `a custom command inside one write yields two composable updates`(): Unit = withProjector(rows = 3) {
    val insideTheListener = ArrayList<TerminalContentUpdatedEvent>()
    emulator.customCommandListener = TerminalCustomCommandListener { insideTheListener.add(collectUpdate()) }

    write("a\r\nb\r\nc")
    assertThat(collectUpdate().startLineLogicalIndex).isEqualTo(0L)

    write("\r\nd" + promptStartedOsc() + "\r\ne")

    val atTheCommand = insideTheListener.single()
    assertThat(atTheCommand.startLineLogicalIndex).isEqualTo(0L)
    assertThat(atTheCommand.text).isEqualTo("a\nb\nc\nd")

    val afterTheCommand = collectUpdate()
    assertThat(afterTheCommand.startLineLogicalIndex).isEqualTo(1L)
    assertThat(afterTheCommand.text).isEqualTo("b\nc\nd\ne")
  }

  // ---------------------------------------------------------------------------
  // Updates that start at the changed rows
  // ---------------------------------------------------------------------------

  @Test
  fun `typing reports the typed line alone`(): Unit = withProjector {
    write("first\r\nsecond\r\n$ ")
    collectUpdate()

    write("x")
    emulator.rowReads = 0
    val event = collectUpdate()

    assertThat(emulator.rowReads).describedAs("rows read").isEqualTo(1)
    assertThat(event.startLineLogicalIndex).isEqualTo(2L)
    assertThat(event.text).isEqualTo("$ x")
    assertThat(event.cursorLogicalLineIndex).isEqualTo(2L)
    assertThat(event.cursorColumnIndex).isEqualTo(3)
    assertThat(event.screenTopLogicalLineIndex).isEqualTo(0L)
    assertThat(event.screenTopColumnIndex).isEqualTo(0)
  }

  @Test
  fun `a change above the last line reports from that line to the screen bottom`(): Unit = withProjector {
    write("a\r\nb\r\nc")
    collectUpdate()

    write(csi("2;1H") + "B")
    val event = collectUpdate()

    assertThat(event.startLineLogicalIndex).isEqualTo(1L)
    assertThat(event.text).isEqualTo("B\nc")
    assertThat(event.cursorLogicalLineIndex).isEqualTo(1L)
    assertThat(event.cursorColumnIndex).isEqualTo(1)
  }

  @Test
  fun `a change above other text reads down to the last row with text`(): Unit = withProjector {
    write("a\r\nb\r\nc" + csi("1;2H"))
    collectUpdate()

    write("A")
    emulator.rowReads = 0
    val event = collectUpdate()

    // The model replaces the document from the changed line to its end, so the rows with text below it go along.
    // The 21 blank rows below them are not read.
    assertThat(emulator.rowReads).describedAs("rows read").isEqualTo(3)
    assertThat(event.startLineLogicalIndex).isEqualTo(0L)
    assertThat(event.text).isEqualTo("aA\nb\nc")
  }

  @Test
  fun `the update starts at the cursor row when it is above the changed rows`(): Unit = withProjector {
    write("a\r\nb\r\nc")
    collectUpdate()

    // Change the last row, then park the cursor after "a" on the first row. Ghostty also marks the rows that the
    // cursor moves between, so the change names the changed row alone to stand for an engine that does not.
    write(csi("3;2H") + "C" + csi("1;2H"))
    val event = collectUpdate(ScreenChange.Rows(intArrayOf(2)))

    assertThat(event.startLineLogicalIndex).isEqualTo(0L)
    assertThat(event.text).isEqualTo("a\nb\ncC")
    assertThat(event.cursorLogicalLineIndex).isEqualTo(0L)
    assertThat(event.cursorColumnIndex).isEqualTo(1)
  }

  @Test
  fun `a line that soft-wraps after the last update is reported whole`(): Unit = withProjector(columns = 80) {
    // 80 characters fill the first row exactly, so the row soft-wraps only when the next character arrives.
    // Ghostty sets the wrap flag of that row without a change mark on it.
    write("A".repeat(80))
    collectUpdate()

    write("B")
    val event = collectUpdate()

    assertThat(event.startLineLogicalIndex).isEqualTo(0L)
    assertThat(event.text).isEqualTo("A".repeat(80) + "B")
    assertThat(event.cursorLogicalLineIndex).isEqualTo(0L)
    assertThat(event.cursorColumnIndex).isEqualTo(81)
  }

  @Test
  fun `a change on a line that straddles the screen top reports the line from the scrollback`(): Unit =
    withProjector(columns = 80, rows = 3) {
      // 300 characters take four rows, so the first row of the line is in the scrollback.
      write("A".repeat(300))
      collectUpdate()

      write("B")
      val event = collectUpdate()

      assertThat(event.startLineLogicalIndex).isEqualTo(0L)
      assertThat(event.text).isEqualTo("A".repeat(300) + "B")
      assertThat(event.cursorLogicalLineIndex).isEqualTo(0L)
      assertThat(event.cursorColumnIndex).isEqualTo(301)
      assertThat(event.screenTopLogicalLineIndex).isEqualTo(0L)
      assertThat(event.screenTopColumnIndex).isEqualTo(80)
    }

  @Test
  fun `typing on the alternate screen reports from the typed line`(): Unit = withProjector(rows = 5) {
    write(csi("?1049h") + "a\r\nb\r\nc")
    collectUpdate()

    write(csi("2;2H") + "X")
    val event = collectUpdate()

    assertThat(event.startLineLogicalIndex).isEqualTo(1L)
    assertThat(event.text).isEqualTo("bX\nc")
    assertThat(event.cursorLogicalLineIndex).isEqualTo(1L)
    assertThat(event.cursorColumnIndex).isEqualTo(2)
    assertThat(event.screenTopLogicalLineIndex).isEqualTo(0L)
  }

  @Test
  fun `rows that scrolled into the scrollback are reported even when only the bottom row is changed`(): Unit =
    withProjector(rows = 3) {
      write("a\r\nb\r\nc")
      collectUpdate()

      // Change the first row, then scroll it into the scrollback with a new line at the bottom.
      write(csi("1;2H") + "A" + csi("3;2H") + "\r\nd")
      // Ghostty reports the whole screen after a scroll. The update must not depend on that: an engine that
      // reports only the new bottom row says nothing about the changed row that left the screen.
      val event = collectUpdate(ScreenChange.Rows(intArrayOf(2)))

      assertThat(event.startLineLogicalIndex).isEqualTo(0L)
      assertThat(event.text).isEqualTo("aA\nb\nc\nd")
      assertThat(event.cursorLogicalLineIndex).isEqualTo(3L)
      assertThat(event.screenTopLogicalLineIndex).isEqualTo(1L)
    }

  @Test
  fun `a wrap flag that changed without a change mark moves the start up to its row`(): Unit =
    withProjector(columns = 10, rows = 4) {
      // The first two rows are one soft-wrapped line.
      write("0123456789ab\r\nx")
      assertThat(collectUpdate().text).isEqualTo("0123456789ab\nx")

      // Erase the end of the first row, which also ends its soft wrap, then change the third row.
      write(csi("1;10H") + csi("K") + csi("3;1H") + "y")
      // The change names the third row alone, so only the wrap flag tells that the line structure above it changed.
      val event = collectUpdate(ScreenChange.Rows(intArrayOf(2)))

      assertThat(event.startLineLogicalIndex).isEqualTo(0L)
      assertThat(event.text).isEqualTo("012345678\nab\ny")
      assertThat(event.cursorLogicalLineIndex).isEqualTo(2L)
    }

  @Test
  fun `a switch of the active screen reports the whole screen even when only some rows are changed`(): Unit =
    withProjector(rows = 5) {
      write(csi("?1049h") + csi("H") + "A1\r\nA2\r\nA3")
      collectUpdate()
      write(csi("?1049l"))
      collectUpdate()

      // The output model of the alternate screen still holds the first program's frame, so a second program must
      // report its frame from the top, even when the change names only the row it wrote.
      write(csi("?1049h") + csi("3;1H") + "B3")
      val event = collectUpdate(ScreenChange.Rows(intArrayOf(2)))

      assertThat(event.startLineLogicalIndex).isEqualTo(0L)
      assertThat(event.text).isEqualTo("\n\nB3")
    }

  @Test
  fun `computeCursor counts the scrollback part of a line that straddles the screen top`(): Unit =
    withProjector(columns = 80, rows = 3) {
      // 300 characters take four rows, so the first 80 are in the scrollback and the cursor is at column 60
      // of the last screen row.
      write("A".repeat(300))
      collectUpdate()

      assertThat(projector.computeCursor()).isEqualTo(0L to 300)
    }

  // ---------------------------------------------------------------------------
  // An emulator from a snapshot
  // ---------------------------------------------------------------------------

  @Test
  fun `the first update over a restored emulator reads the history from row 0`(): Unit =
    withProjector(rows = 3, restoredFrom = "a\r\nb\r\nc\r\nd\r\ne") {
      // The history mark of the projector counts none of the restored history rows.
      val event = collectUpdate()
      assertThat(event.text).isEqualTo("a\nb\nc\nd\ne")
      assertThat(event.startLineLogicalIndex).isEqualTo(0L)
      assertThat(event.screenTopLogicalLineIndex).isEqualTo(2L)
      assertThat(event.cursorLogicalLineIndex).isEqualTo(4L)
      assertThat(event.cursorColumnIndex).isEqualTo(1)
    }

  @Test
  fun `the first update over a restored emulator with a long history reports the screen, then the history`() {
    val lines = numberedLines(1500, length = 5)
    withProjector(rows = 5, maxScrollbackBytes = DEFERRING_SCROLLBACK_BYTES, restoredFrom = lines.joinToString("\r\n")) {
      val first = collectUpdate()
      assertThat(projector.isHistoryReplaced).isTrue()
      assertThat(first.startLineLogicalIndex).isEqualTo(0L)
      assertThat(first.text).isEqualTo("L1495\nL1496\nL1497\nL1498\nL1499")

      // Nothing was written since, so this update finalizes nothing and reads the history.
      val second = collectUpdate()
      assertThat(projector.isHistoryReplaced).isFalse()
      assertThat(second.startLineLogicalIndex).isEqualTo(0L)
      assertThat(second.text).isEqualTo(lines.joinToString("\n"))
    }
  }

  @Test
  fun `a restored emulator on the alternate screen reads the history at the first update of the primary screen`(): Unit =
    withProjector(rows = 3, restoredFrom = "p1\r\np2\r\np3\r\np4" + csi("?1049h") + csi("H") + "alt") {
      assertThat(collectUpdate().text).isEqualTo("alt")

      write(csi("?1049l"))
      val event = collectUpdate()
      assertThat(event.text).isEqualTo("p1\np2\np3\np4")
      assertThat(event.startLineLogicalIndex).isEqualTo(0L)
      assertThat(event.screenTopLogicalLineIndex).isEqualTo(1L)
    }

  // ---------------------------------------------------------------------------
  // Harness
  // ---------------------------------------------------------------------------

  /** Counts the row reads, which cost one FFI round trip per cell, to check how much of the screen an update reads. */
  private class RowReadCounter(private val emulator: TerminalEmulator) : TerminalEmulator by emulator {
    var rowReads: Int = 0

    override fun screenLine(row: Int): TerminalRow = emulator.screenLine(row).also { rowReads++ }

    override fun scrollbackLine(row: Int): TerminalRow = emulator.scrollbackLine(row).also { rowReads++ }
  }

  private class Fixture(val emulator: RowReadCounter, val projector: TerminalEmulatorOutputProjector) {
    fun write(text: String) = emulator.write(text)

    /** Projects the changes the emulator reports since the last call, the same way the session does. */
    fun collectUpdate(): TerminalContentUpdatedEvent = collectUpdate(emulator.takeChanges())

    /** Projects [change] instead of what the emulator reports, to stand for an engine that reports fewer rows. */
    fun collectUpdate(change: ScreenChange): TerminalContentUpdatedEvent {
      return projector.buildContentUpdate(change).also {
        assertThat(it.startLineLogicalIndex).describedAs("startLineLogicalIndex of $it").isNotNegative()
        // The cursor lives on the screen, so it never precedes the screen top.
        assertThat(it.cursorLogicalLineIndex)
          .describedAs("cursorLogicalLineIndex vs screenTopLogicalLineIndex of $it")
          .isGreaterThanOrEqualTo(it.screenTopLogicalLineIndex)
        assertThat(it.screenTopColumnIndex).describedAs("screenTopColumnIndex of $it").isNotNegative()
      }
    }

    fun getState(isShellIntegrationEnabled: Boolean = false): TerminalStateDto =
      projector.buildState(isShellIntegrationEnabled, currentDirectory = null)
  }

  /** [restoredFrom]: the VT text of a new emulator, whose snapshot gives the emulator of the projector. Null for a new emulator. */
  private fun withProjector(
    columns: Int = 80,
    rows: Int = 24,
    maxScrollbackBytes: Int = 1024 * 1024,
    restoredFrom: String? = null,
    body: Fixture.() -> Unit,
  ) {
    val geometry = TerminalGridGeometry(TerminalSize(columns, rows))
    val emulator = RowReadCounter(
      if (restoredFrom == null)  {
        createTerminalEmulator(geometry, maxScrollbackBytes)
      }
      else createTerminalEmulator(geometry, maxScrollbackBytes).use { source ->
        source.write(restoredFrom)
        restoreTerminalEmulator(checkNotNull(source.encodeSnapshot()), geometry.cellSize)
      }
    )
    val projector = TerminalEmulatorOutputProjector(emulator)
    try {
      Fixture(emulator, projector).body()
    }
    finally {
      runCatching { projector.close() }
      runCatching { emulator.close() }
    }
  }

  /**
   * [count] hard lines of exactly [length] characters. Each one starts with its own index, so a case can
   * name the line an assertion is about, and a fixed length keeps the row count per line exact at a
   * given width.
   */
  private fun numberedLines(count: Int, length: Int): List<String> =
    (0 until count).map { "L$it".padEnd(length, '-') }

  /**
   * Three commands at a prompt, with one output line each, and the next prompt. On a 4-row screen, the history
   * holds "$ echo 0", "out0" and "$ echo 1", and the screen holds "out1" to the prompt.
   */
  private fun Fixture.writeCommands() {
    val commands = (0 until 3).joinToString("") {
      "echo $it\r\n" + semanticPromptOsc("C") + "out$it\r\n" + semanticPromptOsc("D;0") + PROMPT
    }
    write(PROMPT + commands)
    collectUpdate()
  }

  /** `ESC ] 8 ; ; <uri> ST <text> ESC ] 8 ; ; ST` - [text] hyperlinked to [uri]. */
  private fun osc8(uri: String, text: String): String {
    val st = Char(27) + "\\"
    return Char(27) + "]8;;" + uri + st + text + Char(27) + "]8;;" + st
  }
}

/**
 * A scrollback cap that retains more rows than HISTORY_REPLACE_LINES at 80 columns, about 2,600. A 5,000-line burst
 * outruns it, and the projector defers the read of what it retains. The smallest cap retains about 850 rows, and the
 * projector reads them at once.
 */
private const val DEFERRING_SCROLLBACK_BYTES = 2 * 1024 * 1024

/** The prompt as the zsh shell integration prints it, between the marks of the prompt start and end. */
private val PROMPT: String = semanticPromptOsc("A;redraw=1") + "$ " + semanticPromptOsc("B")

/** Resizes with an unknown cell pixel size: these cases check the reflow, not the size reports. */
private fun TerminalEmulator.resize(size: TerminalSize): Unit = resize(TerminalGridGeometry(size))
