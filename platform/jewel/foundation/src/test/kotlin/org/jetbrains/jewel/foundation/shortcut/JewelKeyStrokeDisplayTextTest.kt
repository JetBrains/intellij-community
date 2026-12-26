// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.jewel.foundation.shortcut

import androidx.compose.ui.input.key.Key
import java.awt.Toolkit
import java.awt.event.KeyEvent as AwtKeyEvent
import java.lang.reflect.Modifier
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test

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
            Triple(Key(AwtKeyEvent.VK_QUOTEDBL), "Double Quote", "\""),
            Triple(Key(AwtKeyEvent.VK_AMPERSAND), "Ampersand", "&"),
            Triple(Key(AwtKeyEvent.VK_ASTERISK), "Asterisk", "*"),
            Triple(Key.At, "At", "@"),
            Triple(Key(AwtKeyEvent.VK_BRACELEFT), "Left Brace", "{"),
            Triple(Key(AwtKeyEvent.VK_BRACERIGHT), "Right Brace", "}"),
            Triple(Key(AwtKeyEvent.VK_CIRCUMFLEX), "Circumflex", "^"),
            Triple(Key(AwtKeyEvent.VK_COLON), "Colon", ":"),
            Triple(Key(AwtKeyEvent.VK_DOLLAR), "Dollar", "$"),
            Triple(Key(AwtKeyEvent.VK_EURO_SIGN), "Euro", "€"),
            Triple(Key(AwtKeyEvent.VK_EXCLAMATION_MARK), "Exclamation Mark", "!"),
            Triple(Key(AwtKeyEvent.VK_INVERTED_EXCLAMATION_MARK), "Inverted Exclamation Mark", "¡"),
            Triple(Key(AwtKeyEvent.VK_LESS), "Less", "<"),
            Triple(Key(AwtKeyEvent.VK_GREATER), "Greater", ">"),
            Triple(Key(AwtKeyEvent.VK_LEFT_PARENTHESIS), "Left Parenthesis", "("),
            Triple(Key(AwtKeyEvent.VK_RIGHT_PARENTHESIS), "Right Parenthesis", ")"),
            Triple(Key.Pound, "Number Sign", "#"),
            Triple(Key(AwtKeyEvent.VK_UNDERSCORE), "Underscore", "_"),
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
    fun `platform-specific punctuation uses expected macOS and non-macOS labels`() {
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
                Triple(Key(AwtKeyEvent.VK_CANCEL), "Break", "⎋"),
                Triple(Key(AwtKeyEvent.VK_CLEAR), "Clear", "⌧"),
                Triple(Key.PrintScreen, "Print Screen", "⎙"),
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
        assertEquals("Left Parenthesis", JewelKeyStroke(Key.NumPadLeftParenthesis).displayText(isMac = false))
        assertEquals("(", JewelKeyStroke(Key.NumPadLeftParenthesis).displayText(isMac = true))
        assertEquals("Right Parenthesis", JewelKeyStroke(Key.NumPadRightParenthesis).displayText(isMac = false))
        assertEquals(")", JewelKeyStroke(Key.NumPadRightParenthesis).displayText(isMac = true))

        val kpArrows =
            listOf(
                Triple(AwtKeyEvent.VK_KP_UP, "Up", "↑"),
                Triple(AwtKeyEvent.VK_KP_DOWN, "Down", "↓"),
                Triple(AwtKeyEvent.VK_KP_LEFT, "Left", "←"),
                Triple(AwtKeyEvent.VK_KP_RIGHT, "Right", "→"),
            )
        for ((vk, nonMac, mac) in kpArrows) {
            assertEquals(nonMac, JewelKeyStroke(Key(vk)).displayText(isMac = false))
            assertEquals(mac, JewelKeyStroke(Key(vk)).displayText(isMac = true))
            assertEquals(nonMac, JewelKeyStroke(Key(vk, AwtKeyEvent.KEY_LOCATION_NUMPAD)).displayText(isMac = false))
            assertEquals(mac, JewelKeyStroke(Key(vk, AwtKeyEvent.KEY_LOCATION_NUMPAD)).displayText(isMac = true))
        }
    }

    @Test
    fun `modifier order matches KeymapTextContext off macOS and MacKeymapUtil on macOS`() {
        val allModifiers = JewelKeyStroke(Key.K, ctrl = true, shift = true, alt = true, meta = true)
        assertEquals("Meta+Ctrl+Alt+Shift+K", allModifiers.displayText(isMac = false))
        assertEquals("⌃⌥⇧⌘K", allModifiers.displayText(isMac = true))

        assertEquals("Meta+Ctrl+K", JewelKeyStroke(Key.K, ctrl = true, meta = true).displayText(isMac = false))
        assertEquals(
            "Ctrl+Alt+Break",
            JewelKeyStroke(Key(AwtKeyEvent.VK_CANCEL), ctrl = true, alt = true).displayText(isMac = false),
        )
    }

    @Test
    fun `labels remain unchanged after the AWT toolkit loads`() {
        val modifierCodes =
            setOf(
                AwtKeyEvent.VK_CONTROL,
                AwtKeyEvent.VK_SHIFT,
                AwtKeyEvent.VK_ALT,
                AwtKeyEvent.VK_ALT_GRAPH,
                AwtKeyEvent.VK_META,
                AwtKeyEvent.VK_WINDOWS,
            )
        val allNonModifierVks =
            AwtKeyEvent::class
                .java
                .declaredFields
                .filter { field ->
                    Modifier.isPublic(field.modifiers) &&
                        Modifier.isStatic(field.modifiers) &&
                        field.type == Int::class.javaPrimitiveType &&
                        field.name.startsWith("VK_")
                }
                .map { field -> field.name to field.getInt(null) }
                .filter { (_, code) -> code !in modifierCodes }
        assertTrue(allNonModifierVks.size > 100, "Expected AWT VK_* constants to sweep")

        val awtEnterBefore = AwtKeyEvent.getKeyText(AwtKeyEvent.VK_ENTER)
        val beforeLabels =
            allNonModifierVks.map { (name, code) ->
                val stroke = JewelKeyStroke(Key(code))
                Triple(name, stroke.displayText(isMac = false), stroke.displayText(isMac = true))
            }

        Toolkit.getDefaultToolkit()

        val awtEnterAfter = AwtKeyEvent.getKeyText(AwtKeyEvent.VK_ENTER)
        assumeTrue(
            awtEnterBefore != awtEnterAfter,
            "AWT toolkit was already loaded (or does not change key labels on this OS): VK_ENTER stayed " +
                "'$awtEnterBefore'",
        )

        val drifted = mutableListOf<String>()
        for ((index, entry) in allNonModifierVks.withIndex()) {
            val (name, code) = entry
            val (_, beforeNonMac, beforeMac) = beforeLabels[index]
            val stroke = JewelKeyStroke(Key(code))
            val afterNonMac = stroke.displayText(isMac = false)
            val afterMac = stroke.displayText(isMac = true)
            if (beforeNonMac != afterNonMac) {
                drifted.add("$name (non-mac): [$beforeNonMac] -> [$afterNonMac]")
            }
            if (beforeMac != afterMac) {
                drifted.add("$name (mac): [$beforeMac] -> [$afterMac]")
            }
        }
        assertEquals(
            emptyList<String>(),
            drifted,
            "AWT toolkit initialization must not change any non-modifier key label",
        )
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
