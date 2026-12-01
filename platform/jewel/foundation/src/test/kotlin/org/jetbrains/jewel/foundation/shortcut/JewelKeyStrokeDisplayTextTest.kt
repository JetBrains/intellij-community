// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.jewel.foundation.shortcut

import androidx.compose.ui.input.key.Key
import java.awt.Toolkit
import java.awt.event.KeyEvent as AwtKeyEvent
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Pins deterministic [JewelKeyStroke.displayText] and [JewelKeySequence.displayText] formatting matching IntelliJ
 * Platform (`KeymapTextContext` / `MacKeymapUtil`) and Swing defaults across macOS and Windows/Linux notations,
 * independent of whether the AWT toolkit has already initialized.
 */
internal class JewelKeyStrokeDisplayTextTest {
    private val commonPunctuation =
        listOf(
            Key.Slash to "/",
            Key.Backslash to "\\",
            Key.Equals to "=",
            Key.Period to ".",
            Key.Semicolon to ";",
            Key.Grave to "`",
            Key.LeftBracket to "[",
            Key.RightBracket to "]",
        )

    private val platformSpecificPunctuation =
        listOf(
            Triple(Key.Minus, "Minus", "-"),
            Triple(Key.Plus, "Plus", "+"),
            Triple(Key.Comma, "Comma", ","),
            Triple(Key.Apostrophe, "Quote", "'"),
        )

    @Test
    fun `common punctuation keys print symbols on every OS`() {
        for ((key, symbol) in commonPunctuation) {
            assertEquals("Ctrl+$symbol", JewelKeyStroke(key, ctrl = true).displayText(isMac = false))
            assertEquals(
                "Ctrl+Shift+$symbol",
                JewelKeyStroke(key, ctrl = true, shift = true).displayText(isMac = false),
            )
            assertEquals(symbol, JewelKeyStroke(key).displayText(isMac = false))

            assertEquals("⌘$symbol", JewelKeyStroke(key, meta = true).displayText(isMac = true))
            assertEquals(
                "⌥⇧⌘$symbol",
                JewelKeyStroke(key, alt = true, shift = true, meta = true).displayText(isMac = true),
            )
            assertEquals(symbol, JewelKeyStroke(key).displayText(isMac = true))
        }
    }

    @Test
    fun `platform-specific punctuation matches KeymapTextContext and MacKeymapUtil`() {
        for ((key, nonMac, mac) in platformSpecificPunctuation) {
            assertEquals("Ctrl+$nonMac", JewelKeyStroke(key, ctrl = true).displayText(isMac = false))
            assertEquals(nonMac, JewelKeyStroke(key).displayText(isMac = false))
            assertEquals("⌘$mac", JewelKeyStroke(key, meta = true).displayText(isMac = true))
            assertEquals(mac, JewelKeyStroke(key).displayText(isMac = true))
        }
    }

    @Test
    fun `named keys print fixed English names off macOS and MacKeymapUtil labels on macOS`() {
        val cases =
            listOf(
                Triple(Key.Enter, "Enter", "⏎"),
                Triple(Key.Escape, "Escape", "⎋"),
                Triple(Key.Spacebar, "Space", "Space"),
                Triple(Key.Tab, "Tab", "⇥"),
                Triple(Key.Backspace, "Backspace", "⌫"),
                Triple(Key.Delete, "Delete", "⌦"),
                Triple(Key.Insert, "Insert", "Insert"),
                Triple(Key.DirectionUp, "Up", "↑"),
                Triple(Key.DirectionDown, "Down", "↓"),
                Triple(Key.DirectionLeft, "Left", "←"),
                Triple(Key.DirectionRight, "Right", "→"),
                Triple(Key.PageUp, "Page Up", "⇞"),
                Triple(Key.PageDown, "Page Down", "⇟"),
                Triple(Key.MoveHome, "Home", "↖"),
                Triple(Key.MoveEnd, "End", "↘"),
                Triple(Key.CapsLock, "Caps Lock", "⇪"),
                Triple(Key.NumLock, "Num Lock", "⇭"),
            )
        for ((key, nonMac, mac) in cases) {
            assertEquals("Ctrl+$nonMac", JewelKeyStroke(key, ctrl = true).displayText(isMac = false))
            assertEquals("⌘$mac", JewelKeyStroke(key, meta = true).displayText(isMac = true))
        }
    }

    @Test
    fun `shared-VK and dedicated numpad keys match KeymapTextContext and MacKeymapUtil`() {
        assertEquals("Ctrl+Enter", JewelKeyStroke(Key.NumPadEnter, ctrl = true).displayText(isMac = false))
        assertEquals("⌘⏎", JewelKeyStroke(Key.NumPadEnter, meta = true).displayText(isMac = true))
        assertEquals("Ctrl+=", JewelKeyStroke(Key.NumPadEquals, ctrl = true).displayText(isMac = false))
        assertEquals("Ctrl+Comma", JewelKeyStroke(Key.NumPadComma, ctrl = true).displayText(isMac = false))
        assertEquals("⌘,", JewelKeyStroke(Key.NumPadComma, meta = true).displayText(isMac = true))
        assertEquals("Page Up", JewelKeyStroke(Key.NumPadPageUp).displayText(isMac = false))
        assertEquals("⇞", JewelKeyStroke(Key.NumPadPageUp).displayText(isMac = true))
        assertEquals("Home", JewelKeyStroke(Key.NumPadMoveHome).displayText(isMac = false))
        assertEquals("↖", JewelKeyStroke(Key.NumPadMoveHome).displayText(isMac = true))

        val separator = Key(AwtKeyEvent.VK_SEPARATOR, AwtKeyEvent.KEY_LOCATION_NUMPAD)
        assertEquals(",", JewelKeyStroke(separator).displayText(isMac = false))
        assertEquals(",", JewelKeyStroke(separator).displayText(isMac = true))
        assertEquals(".", JewelKeyStroke(Key.NumPadDot).displayText(isMac = false))
        assertEquals(".", JewelKeyStroke(Key.NumPadDot).displayText(isMac = true))
        assertEquals("NumPad +", JewelKeyStroke(Key.NumPadAdd).displayText(isMac = false))
        assertEquals("+", JewelKeyStroke(Key.NumPadAdd).displayText(isMac = true))
        assertEquals("NumPad -", JewelKeyStroke(Key.NumPadSubtract).displayText(isMac = false))
        assertEquals("-", JewelKeyStroke(Key.NumPadSubtract).displayText(isMac = true))
        assertEquals("NumPad *", JewelKeyStroke(Key.NumPadMultiply).displayText(isMac = false))
        assertEquals("⌨ *", JewelKeyStroke(Key.NumPadMultiply).displayText(isMac = true))
        assertEquals("NumPad /", JewelKeyStroke(Key.NumPadDivide).displayText(isMac = false))
        assertEquals("⌨/", JewelKeyStroke(Key.NumPadDivide).displayText(isMac = true))
        assertEquals("NumPad-0", JewelKeyStroke(Key.NumPad0).displayText(isMac = false))
        assertEquals("⌨0", JewelKeyStroke(Key.NumPad0).displayText(isMac = true))
        assertEquals("NumPad-9", JewelKeyStroke(Key.NumPad9).displayText(isMac = false))
        assertEquals("⌨9", JewelKeyStroke(Key.NumPad9).displayText(isMac = true))
    }

    @Test
    fun `labels remain unchanged after the AWT toolkit loads`() {
        val beforeSlash = JewelKeyStroke(Key.Slash, ctrl = true).displayText(isMac = false)
        val beforeMinus = JewelKeyStroke(Key.Minus, ctrl = true).displayText(isMac = false)
        val beforeEnter = JewelKeyStroke(Key.Enter, ctrl = true).displayText(isMac = false)
        val beforeSpaceMac = JewelKeyStroke(Key.Spacebar, meta = true).displayText(isMac = true)
        val beforeEscape = JewelKeyStroke(Key.Escape).displayText(isMac = false)
        val beforeCaps = JewelKeyStroke(Key.CapsLock).displayText(isMac = false)
        val beforeNumPad0 = JewelKeyStroke(Key.NumPad0).displayText(isMac = false)

        Toolkit.getDefaultToolkit()

        assertEquals("Ctrl+/", beforeSlash)
        assertEquals(beforeSlash, JewelKeyStroke(Key.Slash, ctrl = true).displayText(isMac = false))
        assertEquals("Ctrl+Minus", beforeMinus)
        assertEquals(beforeMinus, JewelKeyStroke(Key.Minus, ctrl = true).displayText(isMac = false))
        assertEquals("Ctrl+Enter", beforeEnter)
        assertEquals(beforeEnter, JewelKeyStroke(Key.Enter, ctrl = true).displayText(isMac = false))
        assertEquals("⌘Space", beforeSpaceMac)
        assertEquals(beforeSpaceMac, JewelKeyStroke(Key.Spacebar, meta = true).displayText(isMac = true))
        assertEquals("Escape", beforeEscape)
        assertEquals(beforeEscape, JewelKeyStroke(Key.Escape).displayText(isMac = false))
        assertEquals("Caps Lock", beforeCaps)
        assertEquals(beforeCaps, JewelKeyStroke(Key.CapsLock).displayText(isMac = false))
        assertEquals("NumPad-0", beforeNumPad0)
        assertEquals(beforeNumPad0, JewelKeyStroke(Key.NumPad0).displayText(isMac = false))
    }

    @Test
    fun `alphanumeric, function keys, and chords format consistently`() {
        assertEquals("Ctrl+F1", JewelKeyStroke(Key.F1, ctrl = true).displayText(isMac = false))
        assertEquals("Ctrl+A", JewelKeyStroke(Key.A, ctrl = true).displayText(isMac = false))
        assertEquals("⌘A", JewelKeyStroke(Key.A, meta = true).displayText(isMac = true))

        val chord = JewelKeySequence(JewelKeyStroke(Key.K, ctrl = true), JewelKeyStroke(Key.Slash, ctrl = true))
        assertEquals("Ctrl+K, Ctrl+/", chord.displayText(isMac = false))

        val macChord = JewelKeySequence(JewelKeyStroke(Key.K, meta = true), JewelKeyStroke(Key.Slash, meta = true))
        assertEquals("⌘K, ⌘/", macChord.displayText(isMac = true))
    }
}
