// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.jewel.ui.component

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import java.awt.Panel
import java.awt.event.InputEvent
import java.awt.event.KeyEvent as AwtKeyEvent
import kotlinx.coroutines.runBlocking
import org.jetbrains.jewel.foundation.InternalJewelApi
import org.jetbrains.jewel.foundation.shortcut.InMemoryJewelKeymap
import org.jetbrains.jewel.foundation.shortcut.JewelAction
import org.jetbrains.jewel.foundation.shortcut.JewelActionId
import org.jetbrains.jewel.foundation.shortcut.JewelKeySequence
import org.jetbrains.jewel.foundation.shortcut.JewelKeyStroke
import org.jetbrains.jewel.foundation.shortcut.JewelShortcutHostState
import org.jetbrains.jewel.foundation.shortcut.ProvideJewelShortcutHost
import org.jetbrains.jewel.foundation.shortcut.shortcut
import org.jetbrains.jewel.foundation.shortcut.toComposeKeyEvent
import org.jetbrains.jewel.intui.standalone.theme.IntUiTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test

/** Verifies two-phase command dispatch for focusable Jewel [Popup] components. */
internal class PopupCommandDispatchTest {
    @JvmField @Rule internal val rule = createComposeRule()

    private val mainAction = JewelAction(JewelActionId("test.popup.mainAction"), "Main Action")

    private val keymap =
        InMemoryJewelKeymap("popup-dispatch").apply {
            bind(mainAction.id, JewelKeySequence(JewelKeyStroke(Key.M, ctrl = true)))
        }

    private val positionProvider =
        object : PopupPositionProvider {
            override fun calculatePosition(
                anchorBounds: IntRect,
                windowSize: IntSize,
                layoutDirection: LayoutDirection,
                popupContentSize: IntSize,
            ): IntOffset = IntOffset.Zero
        }

    private fun focus(requester: FocusRequester) {
        runBlocking {
            rule.runOnIdle { requester.requestFocus() }
            rule.awaitIdle()
        }
    }

    private fun awtKeyDown(keyCode: Int, modifiers: Int = 0, keyChar: Char = AwtKeyEvent.CHAR_UNDEFINED) =
        AwtKeyEvent(Panel(), AwtKeyEvent.KEY_PRESSED, 0L, modifiers, keyCode, keyChar).toComposeKeyEvent()

    @Test
    fun `a command on the surface behind a focused Popup does not take the popup's Enter`() {
        val submit = JewelAction(JewelActionId("test.popup.submit"), "Submit")
        val enterMap =
            InMemoryJewelKeymap("popup-enter").apply { bind(submit.id, JewelKeySequence(JewelKeyStroke(Key.Enter))) }
        val host = JewelShortcutHostState(chordTimeoutMillis = 0L) { enterMap }
        val mainFocus = FocusRequester()
        val popupFocus = FocusRequester()
        var showPopup by mutableStateOf(false)
        var mainCommandHits = 0
        var popupKeyHits = 0

        rule.setContent {
            IntUiTheme {
                ProvideJewelShortcutHost(host) {
                    Box(host.resolverRootModifier) {
                        Box(
                            Modifier.size(64.dp)
                                .testTag("mainSurface")
                                .shortcut(submit) { mainCommandHits++ }
                                .focusRequester(mainFocus)
                                .focusable()
                        )
                        if (showPopup) {
                            Popup(
                                popupPositionProvider = positionProvider,
                                onDismissRequest = { showPopup = false },
                                properties = PopupProperties(focusable = true),
                            ) {
                                Box(
                                    Modifier.size(32.dp)
                                        .testTag("popupSurface")
                                        .onKeyEvent { event ->
                                            if (event.key == Key.Enter && event.type == KeyEventType.KeyDown) {
                                                popupKeyHits++
                                                true
                                            } else {
                                                false
                                            }
                                        }
                                        .focusRequester(popupFocus)
                                        .focusable()
                                )
                            }
                        }
                    }
                }
            }
        }
        focus(mainFocus)
        rule.runOnIdle { showPopup = true }
        rule.waitForIdle()
        focus(popupFocus)

        val enterDown = awtKeyDown(AwtKeyEvent.VK_ENTER, keyChar = '\n')
        rule.runOnIdle {
            assertFalse(
                "window-level preview hook must not preempt a focused same-window popup with an outer command",
                host.onPreviewKeyEvent(enterDown),
            )
        }

        rule.onNodeWithTag("popupSurface").performKeyInput { pressKey(Key.Enter) }
        rule.waitForIdle()

        assertEquals("the command on the surface behind the popup must not fire", 0, mainCommandHits)
        assertEquals("the focused popup must receive its own Enter", 1, popupKeyHits)
    }

    @OptIn(InternalJewelApi::class)
    @Test
    fun `an outer command bound to Escape leaves Escape unconsumed for focusable Popup dismissal`() {
        val cancel = JewelAction(JewelActionId("test.popup.cancel"), "Cancel")
        val hideToolWindow = JewelAction(JewelActionId("test.popup.hideToolWindow"), "Hide Tool Window")
        val escMap =
            InMemoryJewelKeymap("popup-escape").apply {
                bind(cancel.id, JewelKeySequence(JewelKeyStroke(Key.Escape)))
                bind(hideToolWindow.id, JewelKeySequence(JewelKeyStroke(Key.Escape, shift = true)))
            }
        val host = JewelShortcutHostState(chordTimeoutMillis = 0L) { escMap }
        val mainFocus = FocusRequester()
        val popupFocus = FocusRequester()
        var showPopup by mutableStateOf(false)
        var mainCancelHits = 0
        var shiftEscapeHits = 0

        rule.setContent {
            IntUiTheme {
                ProvideJewelShortcutHost(host) {
                    Box(host.resolverRootModifier) {
                        Box(
                            Modifier.size(64.dp)
                                .testTag("mainSurface")
                                .shortcut(cancel) { mainCancelHits++ }
                                .shortcut(hideToolWindow) { shiftEscapeHits++ }
                                .focusRequester(mainFocus)
                                .focusable()
                        )
                        if (showPopup) {
                            Popup(
                                popupPositionProvider = positionProvider,
                                onDismissRequest = { showPopup = false },
                                properties = PopupProperties(focusable = true, dismissOnBackPress = true),
                            ) {
                                Box(Modifier.size(32.dp).testTag("popupSurface").focusRequester(popupFocus).focusable())
                            }
                        }
                    }
                }
            }
        }
        focus(mainFocus)
        rule.runOnIdle { showPopup = true }
        rule.waitForIdle()
        focus(popupFocus)

        val escDown = awtKeyDown(AwtKeyEvent.VK_ESCAPE)
        rule.runOnIdle {
            assertFalse(
                "window preview must leave bare Escape unconsumed while popup is active",
                host.onPreviewKeyEvent(escDown),
            )
            assertFalse("popup preview must leave bare Escape unconsumed", host.onPopupPreviewKeyEvent(escDown))
            assertFalse(
                "popup unhandled fallback must leave bare Escape unconsumed for popup dismissal",
                host.onPopupUnhandledKeyEvent(escDown),
            )
        }

        rule.onNodeWithTag("popupSurface").performKeyInput { pressKey(Key.Escape) }
        rule.waitForIdle()
        assertEquals("outer bare Escape command must not fire behind a focusable popup", 0, mainCancelHits)

        rule.onNodeWithTag("popupSurface").performKeyInput { withKeyDown(Key.ShiftLeft) { pressKey(Key.Escape) } }
        rule.waitForIdle()
        assertEquals("modified Shift+Escape is not a dismiss request and must still fall through", 1, shiftEscapeHits)
    }

    @OptIn(InternalJewelApi::class)
    @Test
    fun `unhandled non-menu popup commands fall through unless blocked or a menu scope is open`() {
        val host = JewelShortcutHostState(chordTimeoutMillis = 0L) { keymap }
        val mainFocus = FocusRequester()
        val popupFocus = FocusRequester()
        var showPopup by mutableStateOf(false)
        var blockMainInPopup by mutableStateOf(false)
        var showMenu by mutableStateOf(false)
        var mainHits = 0

        rule.setContent {
            IntUiTheme {
                ProvideJewelShortcutHost(host) {
                    Box(host.resolverRootModifier) {
                        Box(
                            Modifier.size(64.dp)
                                .testTag("mainSurface")
                                .shortcut(mainAction) { mainHits++ }
                                .focusRequester(mainFocus)
                                .focusable()
                        )
                        if (showPopup) {
                            Popup(
                                popupPositionProvider = positionProvider,
                                onDismissRequest = { showPopup = false },
                                properties = PopupProperties(focusable = true),
                            ) {
                                val blocker =
                                    if (blockMainInPopup) {
                                        Modifier.shortcut(mainAction, enabled = false, blocksOuterBindings = true) {}
                                    } else {
                                        Modifier
                                    }
                                Box(
                                    Modifier.size(32.dp)
                                        .testTag("popupSurface")
                                        .then(blocker)
                                        .focusRequester(popupFocus)
                                        .focusable()
                                )
                            }
                        }
                        if (showMenu) {
                            PopupMenu(
                                onDismissRequest = {
                                    showMenu = false
                                    true
                                },
                                horizontalAlignment = Alignment.Start,
                            ) {
                                passiveItem { Text("Item") }
                            }
                        }
                    }
                }
            }
        }
        focus(mainFocus)

        // 1) Plain focusable popup: unhandled Ctrl+M falls through to mainSurface on the bubble pass.
        rule.runOnIdle { showPopup = true }
        rule.waitForIdle()
        focus(popupFocus)
        rule.onNodeWithTag("popupSurface").performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.M) } }
        rule.waitForIdle()
        assertEquals("unhandled Ctrl+M in a non-menu popup must fall through", 1, mainHits)

        // 2) Disabled blocking binding inside the popup suppresses the matching outer action on fallback.
        rule.runOnIdle { blockMainInPopup = true }
        rule.waitForIdle()
        rule.onNodeWithTag("popupSurface").performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.M) } }
        rule.waitForIdle()
        assertEquals("blocksOuterBindings inside the popup must block outer fallback", 1, mainHits)

        // 3) An open focusable PopupMenu blocks outer command fallback altogether.
        rule.runOnIdle {
            showPopup = false
            showMenu = true
        }
        rule.waitForIdle()
        val ctrlMDown = awtKeyDown(AwtKeyEvent.VK_M, InputEvent.CTRL_DOWN_MASK)
        rule.runOnIdle {
            assertFalse("open menu scope must not fall through to outer commands", host.onPreviewKeyEvent(ctrlMDown))
            assertFalse(
                "open menu scope must block outer fallback in onPopupUnhandledKeyEvent",
                host.onPopupUnhandledKeyEvent(ctrlMDown),
            )
        }
        assertEquals("outer command must not run while a focusable PopupMenu is open", 1, mainHits)
    }

    @Test
    fun `outer-armed chord completes via popup fallback and popup-local chord completes in preview`() {
        val outerChord = JewelAction(JewelActionId("test.popup.outerChord"), "Outer Chord")
        val popupChord = JewelAction(JewelActionId("test.popup.localChord"), "Popup Chord")
        val chordMap =
            InMemoryJewelKeymap("popup-chords").apply {
                bind(
                    outerChord.id,
                    JewelKeySequence(JewelKeyStroke(Key.K, ctrl = true), JewelKeyStroke(Key.D, ctrl = true)),
                )
                bind(
                    popupChord.id,
                    JewelKeySequence(JewelKeyStroke(Key.J, ctrl = true), JewelKeyStroke(Key.L, ctrl = true)),
                )
            }
        val host = JewelShortcutHostState(chordTimeoutMillis = 0L) { chordMap }
        val mainFocus = FocusRequester()
        val popupFocus = FocusRequester()
        var showPopup by mutableStateOf(false)
        var outerChordHits = 0
        var popupChordHits = 0
        var popupKeyHandlerHits = 0

        rule.setContent {
            IntUiTheme {
                ProvideJewelShortcutHost(host) {
                    Box(host.resolverRootModifier) {
                        Box(
                            Modifier.size(64.dp)
                                .testTag("mainSurface")
                                .shortcut(outerChord) { outerChordHits++ }
                                .focusRequester(mainFocus)
                                .focusable()
                        )
                        if (showPopup) {
                            Popup(
                                popupPositionProvider = positionProvider,
                                onDismissRequest = { showPopup = false },
                                properties = PopupProperties(focusable = true),
                            ) {
                                Box(
                                    Modifier.size(32.dp)
                                        .testTag("popupSurface")
                                        .shortcut(popupChord) { popupChordHits++ }
                                        .onKeyEvent { event ->
                                            if (event.key == Key.L && event.type == KeyEventType.KeyDown) {
                                                popupKeyHandlerHits++
                                                true
                                            } else {
                                                false
                                            }
                                        }
                                        .focusRequester(popupFocus)
                                        .focusable()
                                )
                            }
                        }
                    }
                }
            }
        }
        focus(mainFocus)
        rule.runOnIdle { showPopup = true }
        rule.waitForIdle()
        focus(popupFocus)

        // Outer chord armed through popup bubble fallback must survive the second stroke's popup-local preview pass.
        rule.onNodeWithTag("popupSurface").performKeyInput {
            withKeyDown(Key.CtrlLeft) {
                pressKey(Key.K)
                pressKey(Key.D)
            }
        }
        rule.waitForIdle()
        assertEquals("outer chord must complete across popup fallback", 1, outerChordHits)

        // Popup-local chord must complete on the preview pass ahead of the popup's own onKeyEvent.
        rule.onNodeWithTag("popupSurface").performKeyInput {
            withKeyDown(Key.CtrlLeft) {
                pressKey(Key.J)
                pressKey(Key.L)
            }
        }
        rule.waitForIdle()
        assertEquals("popup-local chord must complete in preview", 1, popupChordHits)
        assertEquals("popup onKeyEvent must not preempt the popup's own chord completion", 0, popupKeyHandlerHits)
    }
}
