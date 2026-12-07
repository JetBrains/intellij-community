// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.emulator

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * [TerminalEmulator.formatVt] round trip: a second emulator of the same size that reads the VT text shows the same
 * scrollback, screen, styles, cursor and modes as the first one, also after the program leaves the alternate screen.
 */
class FormatVtTest {

  @Test
  fun roundTripKeepsScrollbackScreenStylesAndCursor() = roundTrip(columns = 20, rows = 5, fill = { source ->
    for (i in 1..12) {
      source.write("line $i\r\n")
    }
    source.write(csi("1;31m") + "red bold" + csi("0m") + " plain " + csi("44m") + "blue bg" + csi("0m") + "\r\n")
    source.write("a soft-wrapped line that is longer than twenty columns")
    source.write(csi("2;4H"))
  }, check = { target ->
    assertThat(target.scrollbackRows).isPositive()
    assertThat((0 until target.size.rows).count { target.isScreenLineWrapped(it) }).isPositive()
    assertThat(target.cursor).isEqualTo(Cursor(column = 3, row = 1, visible = true))
  })

  @Test
  fun roundTripKeepsInputModes() = roundTrip(
    columns = 10,
    rows = 3,
    fill = { source -> source.write(csi("?2004h") + csi("?1h") + csi("?1049h") + "on alt") },
    check = { target ->
      assertThat(target.bracketedPaste).isTrue()
      assertThat(target.applicationCursorKeys).isTrue()
      assertThat(target.usingAlternateScreen).isTrue()
    },
  )

  @Test
  fun alternateScreenSnapshotKeepsThePrimaryScreenForTheExit() {
    for (mode in listOf("1049", "1047", "47")) {
      emulator(10, 3).use { source ->
        emulator(10, 3).use { target ->
          for (i in 1..5) {
            source.write("line $i\r\n")
          }
          source.write("$ ")
          source.write(csi("?${mode}h") + csi("2;3H") + "alt" + csi("3;1H") + "status")
          target.write(vtOf(source))
          assertThat(target.usingAlternateScreen).describedAs(mode).isTrue()
          assertThat(rowsOf(target)).describedAs(mode).isEqualTo(rowsOf(source))
          assertThat(target.cursor).describedAs(mode).isEqualTo(source.cursor)

          source.write(csi("?${mode}l"))
          target.write(csi("?${mode}l"))
          assertThat(target.usingAlternateScreen).describedAs(mode).isFalse()
          assertThat(target.scrollbackRows).describedAs(mode).isEqualTo(source.scrollbackRows).isPositive()
          assertThat(rowsOf(target)).describedAs(mode).isEqualTo(rowsOf(source))
          assertThat(target.screenLine(2).toStyledText().text.trimEnd()).describedAs(mode).isEqualTo("$")
          if (mode == "1049") {
            assertThat(target.cursor).describedAs(mode).isEqualTo(source.cursor)
          }
        }
      }
    }
  }

  /** The scrolling region of a program on the alternate screen moves none of the alternate rows on the receiver. */
  @Test
  fun alternateScreenWithAScrollingRegionKeepsItsRows() {
    emulator(10, 5).use { source ->
      source.write("p1\r\np2\r\n$ " + csi("?1049h") + "r1\r\nr2\r\nr3\r\nr4\r\nstatus" + csi("1;4r"))
      emulator(10, 5).use { target ->
        target.write(vtOf(source))
        assertThat(rowsOf(target)).isEqualTo(rowsOf(source))

        source.write(csi("?1049l"))
        target.write(csi("?1049l"))
        assertThat(rowsOf(target)).isEqualTo(rowsOf(source))
      }
    }
  }

  /** A snapshot inside an escape sequence ends with that sequence, so the next output continues it on the receiver. */
  @Test
  fun formatKeepsTheUnfinishedEscapeSequenceForTheNextOutput() {
    emulator(10, 3, maxContinuationBytes = 64).use { source ->
      emulator(10, 3).use { target ->
        source.write("a" + "\u001b[31")
        target.write(vtOf(source))
        source.write("mred")
        target.write("mred")
        assertThat(target.screenLine(0).toStyledText().text.trimEnd()).isEqualTo("ared")
        assertThat(rowsOf(target)).isEqualTo(rowsOf(source))
        assertThat(target.cursor).isEqualTo(source.cursor)
      }
    }
  }

  /** A snapshot inside a UTF-8 character ends with its first bytes, so the next output completes it on the receiver. */
  @Test
  fun formatKeepsTheUnfinishedUtf8CharacterForTheNextOutput() {
    val character = "\u4e2d".encodeToByteArray()
    emulator(10, 3, maxContinuationBytes = 64).use { source ->
      emulator(10, 3).use { target ->
        source.write(byteArrayOf('a'.code.toByte()) + character.copyOfRange(0, 2))
        target.write(vtOf(source))
        source.write(character.copyOfRange(2, 3))
        target.write(character.copyOfRange(2, 3))
        assertThat(target.screenLine(0).toStyledText().text.trimEnd()).isEqualTo("a\u4e2d")
        assertThat(target.cursor).isEqualTo(source.cursor)
      }
    }
  }

  /** On the alternate screen, the primary screen still comes first, and the unfinished sequence comes last. */
  @Test
  fun alternateScreenFormatKeepsTheUnfinishedEscapeSequence() {
    emulator(10, 3, maxContinuationBytes = 64).use { source ->
      emulator(10, 3).use { target ->
        source.write("$ " + csi("?1049h") + "alt" + "\u001b[3")
        target.write(vtOf(source))
        source.write("1mred")
        target.write("1mred")
        assertThat(target.usingAlternateScreen).isTrue()
        assertThat(target.screenLine(0).toStyledText().text.trim()).isEqualTo("altred")
        assertThat(rowsOf(target)).isEqualTo(rowsOf(source))

        source.write(csi("?1049l"))
        target.write(csi("?1049l"))
        assertThat(rowsOf(target)).isEqualTo(rowsOf(source))
        assertThat(target.screenLine(0).toStyledText().text.trimEnd()).isEqualTo("$")
      }
    }
  }

  /** Inside an escape sequence that the terminal does not keep, no VT text recreates it, so the format waits for more output. */
  @Test
  fun formatFailsInsideAnEscapeSequenceThatTheTerminalDoesNotKeep() {
    emulator(10, 3).use { source ->
      source.write("a" + "\u001b[31")
      assertThat(source.formatVt()).isNull()
      source.write("mred")
      emulator(10, 3).use { target ->
        target.write(vtOf(source))
        assertThat(rowsOf(target)).isEqualTo(rowsOf(source))
      }
    }
  }

  /** On the alternate screen too, the primary screen and its scrollback are not lost: the format fails instead. */
  @Test
  fun alternateScreenFormatFailsInsideAnEscapeSequenceThatTheTerminalDoesNotKeep() {
    emulator(10, 3).use { source ->
      source.write("$ " + csi("?1049h") + "alt" + "\u001b[3")
      assertThat(source.formatVt()).isNull()
    }
  }

  /** An unfinished sequence longer than the limit of the continuation tracking fails the format too. */
  @Test
  fun formatFailsInsideAnEscapeSequenceOverTheLimitOfTheTracking() {
    emulator(10, 3, maxContinuationBytes = 64).use { source ->
      source.write("a" + "\u001b]52;c;" + "QUJD".repeat(50))
      assertThat(source.formatVt()).isNull()
      source.write("QUJD" + "\u0007" + "z")
      emulator(10, 3).use { target ->
        target.write(vtOf(source))
        assertThat(target.screenLine(0).toStyledText().text.trimEnd()).isEqualTo("az")
      }
    }
  }

  /** An unfinished UTF-8 character that the terminal does not keep fails the format, until the next write completes it. */
  @Test
  fun formatFailsInsideAUtf8CharacterThatTheTerminalDoesNotKeep() {
    val character = "\u4e2d".encodeToByteArray()
    for (maxContinuationBytes in listOf(0, 1)) {
      emulator(10, 3, maxContinuationBytes = maxContinuationBytes).use { source ->
        source.write(byteArrayOf('a'.code.toByte()) + character.copyOfRange(0, 2))
        assertThat(source.formatVt()).describedAs("limit $maxContinuationBytes").isNull()
        source.write(character.copyOfRange(2, 3))
        emulator(10, 3).use { target ->
          target.write(vtOf(source))
          assertThat(target.screenLine(0).toStyledText().text.trimEnd()).describedAs("limit $maxContinuationBytes").isEqualTo("a\u4e2d")
        }
      }
    }
  }

  @Test
  fun formatLeavesPaletteOut() {
    emulator(10, 3).use { source ->
      source.write(osc("4;5;#0a141e") + "x")
      emulator(10, 3).use { target ->
        val defaultColor = target.paletteColor(5)
        target.write(vtOf(source))
        assertThat(target.paletteColor(5)).isEqualTo(defaultColor)
        assertThat(target.screenLine(0).toStyledText().text).isEqualTo("x")
      }
    }
  }

  @Test
  fun formatHoldsAWideCharacterOnce() {
    emulator(10, 3).use { source ->
      source.write("\u4e2d\u6587!")
      val bytes = vtOf(source)
      assertThat(bytes.decodeToString()).contains("\u4e2d\u6587!")
      emulator(10, 3).use { target ->
        target.write(bytes)
        assertThat(target.cursor).isEqualTo(source.cursor)
        assertThat(target.screenLine(0).toStyledText().text).isEqualTo(source.screenLine(0).toStyledText().text)
      }
    }
  }

  @Test
  fun emptyTerminalFormatsToNoVisibleContent() {
    emulator(10, 3).use { source ->
      emulator(10, 3).use { target ->
        target.write(vtOf(source))
        assertThat(target.scrollbackRows).isZero()
        assertThat((0 until 3).map { target.screenLine(it).toStyledText().text.trimEnd() }).containsOnly("")
        assertThat(target.cursor).isEqualTo(source.cursor)
      }
    }
  }

  /**
   * Fills a source emulator with [fill] and replays its [TerminalEmulator.formatVt] into a target emulator of the same
   * size. Then it checks that both show the same terminal, and runs [check] on the target.
   */
  private fun roundTrip(columns: Int, rows: Int, fill: (TerminalEmulator) -> Unit, check: (TerminalEmulator) -> Unit = {}) {
    emulator(columns, rows).use { source ->
      emulator(columns, rows).use { target ->
        fill(source)
        target.write(vtOf(source))
        assertThat(target.scrollbackRows).isEqualTo(source.scrollbackRows)
        assertThat(target.usingAlternateScreen).isEqualTo(source.usingAlternateScreen)
        assertThat(rowsOf(target)).isEqualTo(rowsOf(source))
        assertThat(target.cursor).isEqualTo(source.cursor)
        check(target)
      }
    }
  }

  private fun vtOf(source: TerminalEmulator): ByteArray = checkNotNull(source.formatVt()) { "The format of the source failed" }

  /** Each row as its text without trailing blanks, its style ranges, and its soft wrap. */
  private fun rowsOf(emulator: TerminalEmulator): List<Triple<String, List<StyleRange>, Boolean>> {
    val scrollback = (0 until emulator.scrollbackRows).map { emulator.scrollbackLine(it) to emulator.isScrollbackLineWrapped(it) }
    val screen = (0 until emulator.size.rows).map { emulator.screenLine(it) to emulator.isScreenLineWrapped(it) }
    return (scrollback + screen).map { (row, wrapped) ->
      val styled = row.toStyledText()
      Triple(styled.text.trimEnd(), styled.styleRanges, wrapped)
    }
  }

  private fun emulator(columns: Int, rows: Int, maxContinuationBytes: Int = 0): TerminalEmulator =
    createTerminalEmulator(
      TerminalGridGeometry(TerminalSize(columns, rows), CellPixelSize.UNKNOWN),
      maxScrollbackBytes = 1024 * 1024,
      maxContinuationBytes = maxContinuationBytes,
    )
}
