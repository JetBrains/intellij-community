// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.jewel.foundation.shortcut

import androidx.compose.ui.awt.awtEventOrNull
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.nativeKeyCode
import androidx.compose.ui.input.key.nativeKeyLocation
import androidx.compose.ui.input.key.utf16CodePoint
import java.awt.event.KeyEvent as AwtKeyEvent
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.GenerateDataFunctions
import org.jetbrains.skiko.OS
import org.jetbrains.skiko.hostOs

/**
 * A host-neutral keyboard stroke based on Compose [Key] and modifier flags — deliberately not `javax.swing.KeyStroke`.
 */
@ApiStatus.Experimental
@ExperimentalJewelApi
@GenerateDataFunctions
public class JewelKeyStroke(
    /** Primary Compose key for this stroke. */
    public val key: Key,
    /** Whether Control must be held. */
    public val ctrl: Boolean = false,
    /** Whether Shift must be held. */
    public val shift: Boolean = false,
    /** Whether Alt or Option must be held. */
    public val alt: Boolean = false,
    /** Whether Meta or Command must be held. */
    public val meta: Boolean = false,
) {
    /** Returns `true` when [event] matches this key and all modifier flags. */
    public fun matches(event: KeyEvent): Boolean =
        event.key.canonicalShortcutKey() == key.canonicalShortcutKey() &&
            event.isCtrlPressed == ctrl &&
            event.isShiftPressed == shift &&
            event.isAltPressed == alt &&
            event.isMetaPressed == meta

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is JewelKeyStroke) return false
        return key.canonicalShortcutKey() == other.key.canonicalShortcutKey() &&
            ctrl == other.ctrl &&
            shift == other.shift &&
            alt == other.alt &&
            meta == other.meta
    }

    override fun hashCode(): Int {
        var result = key.canonicalShortcutKey().hashCode()
        result = 31 * result + ctrl.hashCode()
        result = 31 * result + shift.hashCode()
        result = 31 * result + alt.hashCode()
        result = 31 * result + meta.hashCode()
        return result
    }

    override fun toString(): String = "JewelKeyStroke(key=$key, ctrl=$ctrl, shift=$shift, alt=$alt, meta=$meta)"

    /**
     * A human-readable label for the stroke matching IntelliJ Platform (`KeymapTextContext` / `MacKeymapUtil`) and
     * Swing conventions without depending on whether the AWT toolkit has loaded:
     * - macOS uses modifier glyphs `⌃⌥⇧⌘` (in that order, no separators), key glyphs like `⌫ ⌦ ⏎ ⇞ ⇟ ↖ ↘`, `"Space"`
     *   for the spacebar, and punctuation symbols (`/`, `\`, `=`, `-`, `+`, `,`, `.`, `;`, `'`, `` ` ``, `[`, `]`, `{`,
     *   `}`, `#`, …).
     * - Other OSes use `Meta+Ctrl+Alt+Shift+` prefixes (matching `KeyEvent.getKeyModifiersText`), symbols for `` ` / \
     *   . ; [ ] = ``, `"Break"` for `VK_CANCEL`, and fixed English AWT key names (`Minus`, `Plus`, `Comma`, `Quote`,
     *   `Enter`, `Escape`, `Space`, `Page Down`, …).
     *
     * Display only — never parse it back.
     */
    public fun displayText(): String = displayText(isMac = hostOs.isMacOS)

    internal fun displayText(isMac: Boolean): String =
        if (isMac) {
            buildString {
                if (ctrl) append("⌃")
                if (alt) append("⌥")
                if (shift) append("⇧")
                if (meta) append("⌘")
                append(shortcutKeyLabel(key.canonicalShortcutKey(), isMac = true))
            }
        } else {
            buildString {
                if (meta) append("Meta+")
                if (ctrl) append("Ctrl+")
                if (alt) append("Alt+")
                if (shift) append("Shift+")
                append(shortcutKeyLabel(key.canonicalShortcutKey(), isMac = false))
            }
        }

    /** Factory and event-conversion helpers for [JewelKeyStroke]. */
    public companion object {
        private val modifierKeyCodes =
            setOf(
                java.awt.event.KeyEvent.VK_CONTROL,
                java.awt.event.KeyEvent.VK_SHIFT,
                java.awt.event.KeyEvent.VK_ALT,
                java.awt.event.KeyEvent.VK_ALT_GRAPH,
                java.awt.event.KeyEvent.VK_META,
                java.awt.event.KeyEvent.VK_WINDOWS,
            )

        /**
         * The stroke represented by a key-down event, or `null` when it must not participate in shortcut matching:
         * - Modifier-only key-downs (for example, Ctrl arriving ahead of a chord's second stroke).
         * - Unmappable key-downs (for example, macOS `fn`, which arrives as [Key.Unknown] / `VK_UNDEFINED`).
         * - AltGr / level-three typing key-downs: returning `null` prevents stroke-based claims, open menu scopes, and
         *   keymap bindings from matching either `Ctrl+Alt+<key>` or a bare `<key>` and stealing the typed character.
         *     - On Windows, both an explicit `isAltGraphDown` flag on the underlying AWT event and the `Ctrl+Alt` +
         *       printable-character heuristic (non-zero, non-`CHAR_UNDEFINED`, non-ISO-control) count as AltGr typing,
         *       because Windows JBR reports physical AltGr `KEY_PRESSED` as `Ctrl+Alt` + printable char without setting
         *       the AltGraph bit.
         *     - On Linux, only an explicit `isAltGraphDown` (`ISO_Level3_Shift`) on the underlying AWT event is treated
         *       as AltGr; plain `Ctrl+Alt` is preserved.
         *     - On macOS, Option and `Ctrl+Option` (even with a spurious AltGraph bit) are never treated as AltGr;
         *       original modifiers are preserved.
         *
         * Numpad keys that share a virtual key code with a main-keyboard key (such as [Key.NumPadEnter], numpad arrows,
         * Home/End, Page Up/Down, Insert, Delete) are normalized to standard key location so they match main-keyboard
         * bindings consistently with Swing `KeyStroke`.
         */
        public fun fromKeyDownOrNull(event: KeyEvent): JewelKeyStroke? = fromKeyDownOrNull(event, hostOs)

        internal fun fromKeyDownOrNull(event: KeyEvent, os: OS): JewelKeyStroke? {
            if (isModifierOrUnmappable(event) || isAltGrKeyDown(event, os)) {
                return null
            }
            return JewelKeyStroke(
                key = event.key.canonicalShortcutKey(),
                ctrl = event.isCtrlPressed,
                shift = event.isShiftPressed,
                alt = event.isAltPressed,
                meta = event.isMetaPressed,
            )
        }

        internal fun isModifierKeyDown(event: KeyEvent): Boolean = event.key.nativeKeyCode in modifierKeyCodes

        internal fun isModifierOrUnmappable(event: KeyEvent): Boolean =
            isModifierKeyDown(event) || event.key == Key.Unknown

        internal fun isAltGrKeyDown(event: KeyEvent, os: OS = hostOs): Boolean {
            if (isModifierOrUnmappable(event)) return false
            val awtEvent = event.awtEventOrNull
            return when (os) {
                OS.Linux -> awtEvent?.isAltGraphDown == true
                OS.Windows -> isWindowsAltGrKeyDown(event, awtEvent)
                else -> false
            }
        }

        private fun isWindowsAltGrKeyDown(event: KeyEvent, awtEvent: java.awt.event.KeyEvent?): Boolean {
            if (awtEvent?.isAltGraphDown == true) return true
            val ctrl = awtEvent?.isControlDown ?: event.isCtrlPressed
            val alt = awtEvent?.isAltDown ?: event.isAltPressed
            val codePoint = awtEvent?.keyChar?.code ?: event.utf16CodePoint
            return ctrl &&
                alt &&
                codePoint != 0 &&
                codePoint != java.awt.event.KeyEvent.CHAR_UNDEFINED.code &&
                !Character.isISOControl(codePoint)
        }
    }
}

/** A one- or two-stroke shortcut, deliberately matching IJPL `KeyboardShortcut`'s arity. */
@ApiStatus.Experimental
@ExperimentalJewelApi
@GenerateDataFunctions
public class JewelKeySequence(
    /** First (or sole) stroke in the sequence. */
    public val first: JewelKeyStroke,
    /** Optional second stroke for a chord shortcut. */
    public val second: JewelKeyStroke? = null,
) {
    /** Formats this sequence for user display using the host OS conventions. */
    public fun displayText(): String = displayText(isMac = hostOs.isMacOS)

    internal fun displayText(isMac: Boolean): String =
        if (second == null) first.displayText(isMac) else "${first.displayText(isMac)}, ${second.displayText(isMac)}"

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (javaClass != other?.javaClass) return false

        other as JewelKeySequence

        if (first != other.first) return false
        if (second != other.second) return false

        return true
    }

    override fun hashCode(): Int {
        var result = first.hashCode()
        result = 31 * result + (second?.hashCode() ?: 0)
        return result
    }

    override fun toString(): String = "JewelKeySequence(first=$first, second=$second)"
}

// Cross-platform punctuation symbols matching `com.intellij.openapi.keymap.KeymapTextContext.getKeyText`.
private val commonKeyLabels: Map<Key, String> =
    mapOf(
        Key.Grave to "`",
        Key(java.awt.event.KeyEvent.VK_SEPARATOR, java.awt.event.KeyEvent.KEY_LOCATION_NUMPAD) to ",",
        Key.NumPadDot to ".",
        Key.Slash to "/",
        Key.Backslash to "\\",
        Key.Period to ".",
        Key.Semicolon to ";",
        Key.LeftBracket to "[",
        Key.RightBracket to "]",
        Key.Equals to "=",
    )

// macOS labels matching `com.intellij.openapi.keymap.MacKeymapUtil.getKeyText` and post-init macOS AWT punctuation,
// independent of whether `Toolkit.getDefaultToolkit()` has initialized. Intentionally uses `#` for `Key.Pound`
// (`VK_NUMBER_SIGN`, rather than `MacKeymapUtil`'s `⌨` quirk) and `{`/`}` for `VK_BRACELEFT`/`VK_BRACERIGHT` (rather
// than OpenJDK `awtosx`'s `[`/`]` bug).
private val macKeyLabels: Map<Key, String> =
    mapOf(
        Key.Backspace to "⌫",
        Key.Delete to "⌦",
        Key.Enter to "⏎",
        Key.Escape to "⎋",
        Key(AwtKeyEvent.VK_CANCEL) to "⎋",
        Key(AwtKeyEvent.VK_CLEAR) to "⌧",
        Key.PrintScreen to "⎙",
        Key.Tab to "⇥",
        Key.Spacebar to "Space",
        Key.DirectionUp to "↑",
        Key.DirectionDown to "↓",
        Key.DirectionLeft to "←",
        Key.DirectionRight to "→",
        Key(AwtKeyEvent.VK_KP_UP, AwtKeyEvent.KEY_LOCATION_NUMPAD) to "↑",
        Key(AwtKeyEvent.VK_KP_DOWN, AwtKeyEvent.KEY_LOCATION_NUMPAD) to "↓",
        Key(AwtKeyEvent.VK_KP_LEFT, AwtKeyEvent.KEY_LOCATION_NUMPAD) to "←",
        Key(AwtKeyEvent.VK_KP_RIGHT, AwtKeyEvent.KEY_LOCATION_NUMPAD) to "→",
        Key.PageUp to "⇞",
        Key.PageDown to "⇟",
        Key.MoveHome to "↖",
        Key.MoveEnd to "↘",
        Key.CapsLock to "⇪",
        Key.NumLock to "⇭",
        Key.Insert to "Insert",
        Key.Minus to "-",
        Key.NumPadSubtract to "-",
        Key.Plus to "+",
        Key.NumPadAdd to "+",
        Key.NumPadMultiply to "⌨ *",
        Key.NumPadDivide to "⌨/",
        Key.Comma to ",",
        Key.Apostrophe to "'",
        Key(AwtKeyEvent.VK_QUOTEDBL) to "\"",
        Key(AwtKeyEvent.VK_AMPERSAND) to "&",
        Key(AwtKeyEvent.VK_ASTERISK) to "*",
        Key.At to "@",
        Key(AwtKeyEvent.VK_BRACELEFT) to "{",
        Key(AwtKeyEvent.VK_BRACERIGHT) to "}",
        Key(AwtKeyEvent.VK_CIRCUMFLEX) to "^",
        Key(AwtKeyEvent.VK_COLON) to ":",
        Key(AwtKeyEvent.VK_DOLLAR) to "$",
        Key(AwtKeyEvent.VK_EURO_SIGN) to "€",
        Key(AwtKeyEvent.VK_EXCLAMATION_MARK) to "!",
        Key(AwtKeyEvent.VK_INVERTED_EXCLAMATION_MARK) to "¡",
        Key(AwtKeyEvent.VK_LESS) to "<",
        Key(AwtKeyEvent.VK_GREATER) to ">",
        Key(AwtKeyEvent.VK_LEFT_PARENTHESIS) to "(",
        Key(AwtKeyEvent.VK_RIGHT_PARENTHESIS) to ")",
        Key.Pound to "#",
        Key(AwtKeyEvent.VK_UNDERSCORE) to "_",
    )

// Fixed English names matching Swing's default `KeyEvent.getKeyText` and `KeymapTextContext.getKeyText` off macOS
// (including `VK_CANCEL` -> `Break`) so AWT's post-init macOS glyphs never leak into Windows/Linux notation rendered
// on a Mac.
private val nonMacKeyLabels: Map<Key, String> =
    mapOf(
        Key.Minus to "Minus",
        Key.Plus to "Plus",
        Key.Comma to "Comma",
        Key.Apostrophe to "Quote",
        Key(AwtKeyEvent.VK_QUOTEDBL) to "Double Quote",
        Key(AwtKeyEvent.VK_AMPERSAND) to "Ampersand",
        Key(AwtKeyEvent.VK_ASTERISK) to "Asterisk",
        Key.At to "At",
        Key(AwtKeyEvent.VK_BRACELEFT) to "Left Brace",
        Key(AwtKeyEvent.VK_BRACERIGHT) to "Right Brace",
        Key(AwtKeyEvent.VK_CIRCUMFLEX) to "Circumflex",
        Key(AwtKeyEvent.VK_COLON) to "Colon",
        Key(AwtKeyEvent.VK_DOLLAR) to "Dollar",
        Key(AwtKeyEvent.VK_EURO_SIGN) to "Euro",
        Key(AwtKeyEvent.VK_EXCLAMATION_MARK) to "Exclamation Mark",
        Key(AwtKeyEvent.VK_INVERTED_EXCLAMATION_MARK) to "Inverted Exclamation Mark",
        Key(AwtKeyEvent.VK_LESS) to "Less",
        Key(AwtKeyEvent.VK_GREATER) to "Greater",
        Key(AwtKeyEvent.VK_LEFT_PARENTHESIS) to "Left Parenthesis",
        Key(AwtKeyEvent.VK_RIGHT_PARENTHESIS) to "Right Parenthesis",
        Key.Pound to "Number Sign",
        Key(AwtKeyEvent.VK_UNDERSCORE) to "Underscore",
        Key.Enter to "Enter",
        Key.Escape to "Escape",
        Key(AwtKeyEvent.VK_CANCEL) to "Break",
        Key(AwtKeyEvent.VK_CLEAR) to "Clear",
        Key.PrintScreen to "Print Screen",
        Key.Spacebar to "Space",
        Key.Tab to "Tab",
        Key.Backspace to "Backspace",
        Key.Delete to "Delete",
        Key.Insert to "Insert",
        Key.DirectionUp to "Up",
        Key.DirectionDown to "Down",
        Key.DirectionLeft to "Left",
        Key.DirectionRight to "Right",
        Key(AwtKeyEvent.VK_KP_UP, AwtKeyEvent.KEY_LOCATION_NUMPAD) to "Up",
        Key(AwtKeyEvent.VK_KP_DOWN, AwtKeyEvent.KEY_LOCATION_NUMPAD) to "Down",
        Key(AwtKeyEvent.VK_KP_LEFT, AwtKeyEvent.KEY_LOCATION_NUMPAD) to "Left",
        Key(AwtKeyEvent.VK_KP_RIGHT, AwtKeyEvent.KEY_LOCATION_NUMPAD) to "Right",
        Key.PageUp to "Page Up",
        Key.PageDown to "Page Down",
        Key.MoveHome to "Home",
        Key.MoveEnd to "End",
        Key.CapsLock to "Caps Lock",
        Key.NumLock to "Num Lock",
        Key.NumPadAdd to "NumPad +",
        Key.NumPadSubtract to "NumPad -",
        Key.NumPadMultiply to "NumPad *",
        Key.NumPadDivide to "NumPad /",
    )

private fun shortcutKeyLabel(canonicalKey: Key, isMac: Boolean): String {
    val platformLabels = if (isMac) macKeyLabels else nonMacKeyLabels
    return commonKeyLabels[canonicalKey]
        ?: platformLabels[canonicalKey]
        ?: numpadDigitLabel(canonicalKey, isMac)
        ?: canonicalKey.toString().removePrefix("Key: ")
}

private fun numpadDigitLabel(canonicalKey: Key, isMac: Boolean): String? {
    val code = canonicalKey.nativeKeyCode
    if (code !in java.awt.event.KeyEvent.VK_NUMPAD0..java.awt.event.KeyEvent.VK_NUMPAD9) return null
    val digit = code - java.awt.event.KeyEvent.VK_NUMPAD0
    return if (isMac) "⌨$digit" else "NumPad-$digit"
}

private val keyCodesSharedWithNumpad =
    setOf(
        java.awt.event.KeyEvent.VK_ENTER,
        java.awt.event.KeyEvent.VK_UP,
        java.awt.event.KeyEvent.VK_DOWN,
        java.awt.event.KeyEvent.VK_LEFT,
        java.awt.event.KeyEvent.VK_RIGHT,
        java.awt.event.KeyEvent.VK_HOME,
        java.awt.event.KeyEvent.VK_END,
        java.awt.event.KeyEvent.VK_PAGE_UP,
        java.awt.event.KeyEvent.VK_PAGE_DOWN,
        java.awt.event.KeyEvent.VK_INSERT,
        java.awt.event.KeyEvent.VK_DELETE,
        java.awt.event.KeyEvent.VK_COMMA,
        java.awt.event.KeyEvent.VK_EQUALS,
        java.awt.event.KeyEvent.VK_LEFT_PARENTHESIS,
        java.awt.event.KeyEvent.VK_RIGHT_PARENTHESIS,
    )

private val dedicatedNumpadKeyCodes =
    setOf(
        java.awt.event.KeyEvent.VK_NUMPAD0,
        java.awt.event.KeyEvent.VK_NUMPAD1,
        java.awt.event.KeyEvent.VK_NUMPAD2,
        java.awt.event.KeyEvent.VK_NUMPAD3,
        java.awt.event.KeyEvent.VK_NUMPAD4,
        java.awt.event.KeyEvent.VK_NUMPAD5,
        java.awt.event.KeyEvent.VK_NUMPAD6,
        java.awt.event.KeyEvent.VK_NUMPAD7,
        java.awt.event.KeyEvent.VK_NUMPAD8,
        java.awt.event.KeyEvent.VK_NUMPAD9,
        java.awt.event.KeyEvent.VK_DIVIDE,
        java.awt.event.KeyEvent.VK_MULTIPLY,
        java.awt.event.KeyEvent.VK_SUBTRACT,
        java.awt.event.KeyEvent.VK_ADD,
        java.awt.event.KeyEvent.VK_DECIMAL,
        java.awt.event.KeyEvent.VK_NUM_LOCK,
        java.awt.event.KeyEvent.VK_SEPARATOR,
        java.awt.event.KeyEvent.VK_KP_UP,
        java.awt.event.KeyEvent.VK_KP_DOWN,
        java.awt.event.KeyEvent.VK_KP_LEFT,
        java.awt.event.KeyEvent.VK_KP_RIGHT,
    )

/**
 * Canonicalizes numpad key locations so Compose [Key] equality agrees with Swing `KeyStroke` (which ignores key
 * location) across bindings, claims, key-down dispatch, key-up latch release, and Swing conversions:
 * - Keys whose AWT virtual key code is shared with the main keyboard (e.g. [Key.NumPadEnter], numpad arrows, Home/End,
 *   Page Up/Down, Insert, Delete) canonicalize to `KEY_LOCATION_STANDARD`.
 * - Dedicated numpad virtual key codes (`VK_NUMPAD0..9`, `VK_ADD`, `VK_SUBTRACT`, etc.) canonicalize to
 *   `KEY_LOCATION_NUMPAD` so Swing `KeyStroke` round-trips equal Compose `Key.NumPad*` constants while staying distinct
 *   from main-keyboard digits and operators.
 */
internal fun Key.canonicalShortcutKey(): Key {
    val code = nativeKeyCode
    return when {
        nativeKeyLocation == java.awt.event.KeyEvent.KEY_LOCATION_NUMPAD && code in keyCodesSharedWithNumpad ->
            Key(code, java.awt.event.KeyEvent.KEY_LOCATION_STANDARD)
        nativeKeyLocation != java.awt.event.KeyEvent.KEY_LOCATION_NUMPAD && code in dedicatedNumpadKeyCodes ->
            Key(code, java.awt.event.KeyEvent.KEY_LOCATION_NUMPAD)
        else -> this
    }
}
