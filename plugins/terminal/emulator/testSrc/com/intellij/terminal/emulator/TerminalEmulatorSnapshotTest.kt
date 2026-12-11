// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.emulator

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * [TerminalEmulator.encodeSnapshot] and [restoreTerminalEmulator]. Each test writes VT bytes into an emulator,
 * restores its snapshot into a new emulator, and checks the state of the new emulator.
 */
class TerminalEmulatorSnapshotTest {

  @Test
  fun restoresProgressFromEnvelopeAndAcceptsLaterReports() {
    createTerminalEmulator(TerminalGridGeometry(TerminalSize(10, 3))).use { source ->
      val bytes = checkNotNull(source.encodeSnapshot())
      for (state in TerminalProgressState.entries) {
        val progress = TerminalProgress(state, null)
        restoreTerminalEmulator(bytes, CellPixelSize.UNKNOWN, progress).use { restored ->
          assertThat(restored.progress).isEqualTo(progress)
          restored.write(osc("9;4;1;73"))
          assertThat(restored.progress).isEqualTo(TerminalProgress(TerminalProgressState.NORMAL, 73))
          restored.write(osc("9;4;0"))
          assertThat(restored.progress).isNull()
        }
      }
    }
  }

  // ---- what a restore keeps ----

  @Test
  fun keepsScreenAndHistory() = session(10, 3) { session ->
    session.writeLinesWithCrlf((1..8).map { "line$it" })

    session.restore().use { restored ->
      restored.assertScrollbackLines("line1", "line2", "line3", "line4", "line5")
      restored.assertScreenLines("line6", "line7", "line8")

      restored.crlf().write("line9")
      restored.expectFullRebuild() // a scroll repaints the whole screen
      restored.assertScrollbackLines("line1", "line2", "line3", "line4", "line5", "line6")
      restored.assertScreenLines("line7", "line8", "line9")
    }
  }

  @Test
  fun keepsSoftWrapWideCharAndCellStyle() = session(5, 3) { session ->
    session.write("abcdefg").crlf()
    session.write(csi("1;31;48;2;1;2;3m") + "X" + csi("0m") + "生")

    session.restore().use { restored ->
      restored.assertScreenLines("abcde", "fg", "X生")
      assertThat(restored.screenLine(0).wrapped).isTrue()
      assertThat(restored.screenLine(1).wrapped).isFalse()
      val cells = restored.screenLine(2).cells
      assertThat(cells[0]).isEqualTo(
        Cell('X'.code, style = CellStyle(foreground = TerminalColor.IndexedAnsi(1), background = TerminalColor.Rgb(1, 2, 3), bold = true)))
      assertThat(cells[1]).isEqualTo(Cell('生'.code, CellWidth.WIDE))
      assertThat(cells[2].width).isEqualTo(CellWidth.SPACER)
    }
  }

  @Test
  fun keepsCursorPositionAndStyle() = session(10, 5) { session ->
    session.setDefaultCursorShape(CursorShape.UNDERLINE)
    session.cursorPosition(4, 3)
    session.write(csi("5 q")) // DECSCUSR: a blinking bar

    session.restore().use { restored ->
      restored.assertCursorPosition(4, 3)
      restored.assertCursorStyle(CursorShape.BAR, blinking = true)
      restored.write(csi("0 q")) // back to the embedder default
      restored.assertCursorStyle(CursorShape.UNDERLINE, blinking = false)
    }
  }

  @Test
  fun keepsAlternateScreenAndPrimaryScreenBehindIt() = session(10, 3) { session ->
    session.writeLinesWithCrlf(listOf("p1", "p2", "p3", "p4"))
    session.useAlternateBuffer(true)
    session.cursorPosition(1, 1)
    session.write("alt")

    session.restore().use { restored ->
      assertThat(restored.usingAlternateScreen).isTrue()
      restored.assertScreenLines("alt")

      restored.useAlternateBuffer(false)
      restored.expectFullRebuild()
      assertThat(restored.usingAlternateScreen).isFalse()
      restored.assertScrollbackLines("p1")
      restored.assertScreenLines("p2", "p3", "p4")
      restored.assertCursorPosition(3, 3) // mode 1049 saved the cursor after "p4"
    }
  }

  @Test
  fun keepsSavedCursor() = session(10, 5) { session ->
    session.cursorPosition(3, 2)
    session.saveCursor()
    session.cursorPosition(7, 4)

    session.restore().use { restored ->
      restored.restoreCursor()
      restored.assertCursorPosition(3, 2)
    }
  }

  @Test
  fun keepsModes() = session(10, 3) { session ->
    session.write(csi("?2004h") + csi("?1002h") + csi("?1006h") + csi("?2026h") + csi("?2031h"))

    session.restore().use { restored ->
      assertThat(restored.bracketedPaste).isTrue()
      assertThat(restored.mouseProtocol).isEqualTo(MouseProtocol.BUTTON)
      assertThat(restored.mouseEncoding).isEqualTo(MouseEncoding.SGR)
      val press = TerminalMouseEvent(TerminalMouseAction.PRESS, TerminalMouseButton.LEFT, column = 4, row = 2)
      assertThat(restored.emulator.encodeMouseEvent(press).toString(Charsets.UTF_8).escaped()).isEqualTo(csi("<0;5;3M").escaped())
      assertThat(restored.synchronizedOutput).isTrue()
      restored.setColorScheme(ColorScheme.LIGHT) // mode 2031 sends the report
      restored.assertResponses(csi("?997;2n"))
    }
  }

  @Test
  fun keepsApplicationCursorKeysAndKittyKeyboardFlags() = session(10, 3) { session ->
    session.write(csi("?1h") + csi(">1u"))

    session.restore().use { restored ->
      assertThat(restored.emulator.kittyKeyboardFlags).containsExactly(KittyKeyboardFlag.DISAMBIGUATE_ESCAPE_CODES)
      assertThat(restored.encode(TerminalKey.ESCAPE)).isEqualTo(csi("27u").escaped())

      restored.write(csi("<u")) // pop the Kitty flags
      assertThat(restored.emulator.kittyKeyboardFlags).isEmpty()
      assertThat(restored.encode(TerminalKey.ARROW_UP)).isEqualTo(esc("OA").escaped())
    }
  }

  @Test
  fun keepsTitle() = session(10, 3) { session ->
    session.write(osc("2;the title"))

    session.restore().use { restored ->
      assertThat(restored.title).isEqualTo("the title")
    }
  }

  @Test
  fun keepsColorsWithProgramOverrides() = session(4, 1) { session ->
    session.setDefaultForegroundColor(TerminalColor.Rgb(1, 2, 3))
    session.setDefaultAnsiColors(ansiColors(0x10))
    session.write(osc("11;#405060") + osc("4;1;#aabbcc"))

    session.restore().use { restored ->
      assertThat(restored.foregroundColor).isEqualTo(TerminalColor.Rgb(1, 2, 3))
      assertThat(restored.backgroundColor).isEqualTo(TerminalColor.Rgb(0x40, 0x50, 0x60))
      assertThat(restored.paletteColor(1)).isEqualTo(TerminalColor.Rgb(0xAA, 0xBB, 0xCC))
      assertThat(restored.paletteColor(2)).isEqualTo(TerminalColor.Rgb(0x12, 0x22, 0x32))

      // New embedder defaults change only the slots that the program did not override.
      restored.setDefaultAnsiColors(ansiColors(0x40))
      assertThat(restored.paletteColor(1)).isEqualTo(TerminalColor.Rgb(0xAA, 0xBB, 0xCC))
      assertThat(restored.paletteColor(2)).isEqualTo(TerminalColor.Rgb(0x42, 0x52, 0x62))
    }
  }

  @Test
  fun keepsHyperlink() = session(20, 3) { session ->
    session.write(osc("8;;https://example.com") + "link" + osc("8;;") + " text")

    session.restore().use { restored ->
      val text = restored.screenLine(0).toStyledText()
      assertThat(text.text).isEqualTo("link text")
      assertThat(text.hyperlinks).containsExactly(HyperlinkRange(0, 4, "https://example.com"))
    }
  }

  @Test
  fun keepsScrollbackLimit() = session(80, 24, maxScrollbackBytes = 10 * 1024 * 1024) { session ->
    session.restore().use { restored ->
      // The library default keeps fewer than 1200 rows of 80 columns. The 10 MB limit keeps all of them.
      restored.write((1..2000).joinToString("") { "$it\r\n" })
      assertThat(restored.scrollbackRowCount()).isEqualTo(2001 - 24)
    }
  }

  // ---- the continuation ----

  @Test
  fun keepsUnfinishedEscapeSequence() = continuationSession(maxContinuationBytes = 64) { session ->
    session.write("a" + csi("3"))

    session.restore().use { restored ->
      restored.write("1mX")
      restored.assertScreenLines("aX")
      assertThat(restored.screenLine(0).cells[1].style).isEqualTo(CellStyle(foreground = TerminalColor.IndexedAnsi(1)))
    }
  }

  @Test
  fun keepsUnfinishedClipboardWrite() = continuationSession(maxContinuationBytes = 64) { session ->
    val payload = base64("hello")
    session.write("$ESC_STR]52;c;${payload.take(4)}") // an OSC 52 that stops inside its payload

    session.restore().use { restored ->
      restored.write("${payload.drop(4)}$BELL_CHAR")
      restored.assertClipboardWrites(TerminalClipboardWrite(TerminalClipboardLocation.STANDARD, "hello"))
    }
    session.assertClipboardWrites()
  }

  @Test
  fun noSnapshotInsideEscapeSequenceWithoutContinuationLimit() = session(10, 3) { session ->
    session.write(csi("3"))
    assertThat(session.emulator.encodeSnapshot()).isNull()
  }

  @Test
  fun noSnapshotInsideEscapeSequenceLongerThanContinuationLimit() = continuationSession(maxContinuationBytes = 4) { session ->
    session.write(ESC_STR + "]2;a long title")
    assertThat(session.emulator.encodeSnapshot()).isNull()
  }

  @Test
  fun noSnapshotInsideCustomCommandUntilItsEnd() = continuationSession(maxContinuationBytes = 64) { session ->
    session.customCommandListener = TerminalCustomCommandListener { }
    session.write(ESC_STR + "]1341;prompt_sta")
    assertThat(session.emulator.encodeSnapshot()).isNull()

    session.write("rted$BELL_CHAR")
    session.restore().close()
  }

  @Test
  fun noSnapshotAfterTrailingEscapeWithCustomCommandListener() = continuationSession(maxContinuationBytes = 64) { session ->
    session.customCommandListener = TerminalCustomCommandListener { }
    // The ESC can open a custom command.
    session.write("a$ESC_STR")
    assertThat(session.emulator.encodeSnapshot()).isNull()

    session.write("[1mX")
    session.restore().use { it.assertScreenLines("aX") }
  }

  // ---- what a restore does not keep ----

  @Test
  fun dropsListeners() = session(10, 3) { session ->
    session.customCommandListener = TerminalCustomCommandListener { }

    restoreTerminalEmulator(checkNotNull(session.emulator.encodeSnapshot()), CellPixelSize.UNKNOWN).use { restored ->
      assertThat(restored.listener).isNull()
      assertThat(restored.customCommandListener).isNull()
      restored.write(csi("6n")) // DSR
      session.assertResponses()
    }
  }

  @Test
  fun dropsColorScheme() = session(10, 3) { session ->
    session.setColorScheme(ColorScheme.DARK)
    session.write(csi("?2031h") + csi("?996n"))
    session.assertResponses(csi("?997;1n"))

    session.restore().use { restored ->
      restored.write(csi("?996n"))
      restored.assertResponses()
    }
  }

  @Test
  fun dropsProgress() = session(10, 3) { session ->
    session.write(osc("9;4;1;42"))
    assertThat(session.progress).isEqualTo(TerminalProgress(TerminalProgressState.NORMAL, 42))

    session.restore().use { restored ->
      assertThat(restored.progress).isNull()
    }
  }

  @Test
  fun takesCellPixelSizeFromRestore() = session(10, 3, initialCellPixelSize = CellPixelSize(8, 16)) { session ->
    session.write(csi("16t"))
    session.assertResponses(csi("6;16;8t"))

    session.restore(CellPixelSize(9, 18)).use { restored ->
      restored.write(csi("16t"))
      restored.assertResponses(csi("6;18;9t"))
    }
  }

  @Test
  fun dropsResizePullScrollback() = session(5, 2) { session ->
    session.setResizePullScrollback(false)
    session.write("line").crlf().write("line2").crlf().write("line3").crlf().write("li")

    session.restore().use { restored ->
      restored.resize(10, 5)
      // The default pulls the history back onto the screen.
      restored.assertScrollbackLines()
      restored.assertScreenLines("line", "line2", "line3", "li")
    }
  }

  @Test
  fun dropsTerminfoName() = session(10, 3) { session ->
    session.setTerminfoName("xterm-256color")
    session.write(dcs("+q544E"))
    session.assertResponses(dcs("1+r544E=787465726D2D323536636F6C6F72"))

    session.restore().use { restored ->
      restored.write(dcs("+q544E"))
      restored.assertResponses()
    }
  }

  @Test
  fun restoredEmulatorIgnoresKittyGraphics() = session(10, 3) { session ->
    session.restore().use { restored ->
      restored.write(apc("Gi=31,s=1,v=1,a=q,t=d,f=24;AAAA"))
      restored.write(csi("c"))
      restored.assertResponses(csi("?62;22c")) // DA1 only
    }
  }

  private fun continuationSession(maxContinuationBytes: Int, block: (EmulatorTestSession) -> Unit) {
    val geometry = TerminalGridGeometry(TerminalSize(10, 3))
    EmulatorTestSession(createTerminalEmulator(geometry, maxContinuationBytes = maxContinuationBytes)).use(block)
  }

  private fun EmulatorTestSession.encode(key: TerminalKey): String =
    emulator.encodeKeyEvent(TerminalKeyEvent(key)).toString(Charsets.UTF_8).escaped()

  /** 16 ANSI colors; slot `n` is `(base + n, base + 0x10 + n, base + 0x20 + n)`. */
  private fun ansiColors(base: Int): List<TerminalColor.Rgb> =
    (0 until 16).map { TerminalColor.Rgb(base + it, base + 0x10 + it, base + 0x20 + it) }
}
