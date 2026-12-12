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
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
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
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test

/** Verifies two-phase command dispatch for focusable Jewel [Popup] components. */
@OptIn(ExperimentalTestApi::class)
internal class PopupCommandDispatchTest {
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

    private fun ComposeUiTest.focus(requester: FocusRequester) {
        runBlocking {
            runOnIdle { requester.requestFocus() }
            awaitIdle()
        }
    }

    private fun awtKeyDown(keyCode: Int, modifiers: Int = 0, keyChar: Char = AwtKeyEvent.CHAR_UNDEFINED) =
        AwtKeyEvent(Panel(), AwtKeyEvent.KEY_PRESSED, 0L, modifiers, keyCode, keyChar).toComposeKeyEvent()

    @Test
    fun `a command on the surface behind a focused Popup does not take the popup's Enter`() {
        runComposeUiTest {
            val submit = JewelAction(JewelActionId("test.popup.submit"), "Submit")
            val enterMap =
                InMemoryJewelKeymap("popup-enter").apply {
                    bind(submit.id, JewelKeySequence(JewelKeyStroke(Key.Enter)))
                }
            val host = JewelShortcutHostState(chordTimeoutMillis = 0L) { enterMap }
            val mainFocus = FocusRequester()
            val popupFocus = FocusRequester()
            var showPopup by mutableStateOf(false)
            var mainCommandHits = 0
            var popupKeyHits = 0

            setContent {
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
            runOnIdle { showPopup = true }
            waitForIdle()
            focus(popupFocus)

            val enterDown = awtKeyDown(AwtKeyEvent.VK_ENTER, keyChar = '\n')
            runOnIdle {
                assertFalse(
                    host.onPreviewKeyEvent(enterDown),
                    "window-level preview hook must not preempt a focused same-window popup with an outer command",
                )
            }

            onNodeWithTag("popupSurface").performKeyInput { pressKey(Key.Enter) }
            waitForIdle()

            assertEquals(0, mainCommandHits, "the command on the surface behind the popup must not fire")
            assertEquals(1, popupKeyHits, "the focused popup must receive its own Enter")
        }
    }

    @OptIn(InternalJewelApi::class)
    @Test
    fun `an outer command bound to Escape leaves Escape unconsumed for focusable Popup dismissal`() {
        runComposeUiTest {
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

            setContent {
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
                                    Box(
                                        Modifier.size(32.dp)
                                            .testTag("popupSurface")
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
            runOnIdle { showPopup = true }
            waitForIdle()
            focus(popupFocus)

            val escDown = awtKeyDown(AwtKeyEvent.VK_ESCAPE)
            runOnIdle {
                assertFalse(
                    host.onPreviewKeyEvent(escDown),
                    "window preview must leave bare Escape unconsumed while popup is active",
                )
                assertFalse(host.onPopupPreviewKeyEvent(escDown), "popup preview must leave bare Escape unconsumed")
                assertFalse(
                    host.onPopupUnhandledKeyEvent(escDown),
                    "popup unhandled fallback must leave bare Escape unconsumed for popup dismissal",
                )
            }

            onNodeWithTag("popupSurface").performKeyInput { pressKey(Key.Escape) }
            waitForIdle()
            assertEquals(0, mainCancelHits, "outer bare Escape command must not fire behind a focusable popup")

            onNodeWithTag("popupSurface").performKeyInput { withKeyDown(Key.ShiftLeft) { pressKey(Key.Escape) } }
            waitForIdle()
            assertEquals(
                1,
                shiftEscapeHits,
                "modified Shift+Escape is not a dismiss request and must still fall through",
            )
        }
    }

    @OptIn(InternalJewelApi::class)
    @Test
    fun `unhandled non-menu popup commands fall through unless blocked or a menu scope is open`() {
        runComposeUiTest {
            val host = JewelShortcutHostState(chordTimeoutMillis = 0L) { keymap }
            val mainFocus = FocusRequester()
            val popupFocus = FocusRequester()
            var showPopup by mutableStateOf(false)
            var blockMainInPopup by mutableStateOf(false)
            var showMenu by mutableStateOf(false)
            var mainHits = 0

            setContent {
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
                                            Modifier.shortcut(
                                                mainAction,
                                                enabled = false,
                                                blocksOuterBindings = true,
                                            ) {}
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
            runOnIdle { showPopup = true }
            waitForIdle()
            focus(popupFocus)
            onNodeWithTag("popupSurface").performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.M) } }
            waitForIdle()
            assertEquals(1, mainHits, "unhandled Ctrl+M in a non-menu popup must fall through")

            // 2) Disabled blocking binding inside the popup suppresses the matching outer action on fallback.
            runOnIdle { blockMainInPopup = true }
            waitForIdle()
            onNodeWithTag("popupSurface").performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.M) } }
            waitForIdle()
            assertEquals(1, mainHits, "blocksOuterBindings inside the popup must block outer fallback")

            // 3) An open focusable PopupMenu blocks outer command fallback altogether.
            runOnIdle {
                showPopup = false
                showMenu = true
            }
            waitForIdle()
            val ctrlMDown = awtKeyDown(AwtKeyEvent.VK_M, InputEvent.CTRL_DOWN_MASK)
            runOnIdle {
                assertFalse(
                    host.onPreviewKeyEvent(ctrlMDown),
                    "open menu scope must not fall through to outer commands",
                )
                assertFalse(
                    host.onPopupUnhandledKeyEvent(ctrlMDown),
                    "open menu scope must block outer fallback in onPopupUnhandledKeyEvent",
                )
            }
            assertEquals(1, mainHits, "outer command must not run while a focusable PopupMenu is open")
        }
    }

    @Test
    fun `outer-armed chord completes via popup fallback and popup-local chord completes in preview`() {
        runComposeUiTest {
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

            setContent {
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
            runOnIdle { showPopup = true }
            waitForIdle()
            focus(popupFocus)

            // Outer chord armed through popup bubble fallback must survive the second stroke's popup-local preview
            // pass.
            onNodeWithTag("popupSurface").performKeyInput {
                withKeyDown(Key.CtrlLeft) {
                    pressKey(Key.K)
                    pressKey(Key.D)
                }
            }
            waitForIdle()
            assertEquals(1, outerChordHits, "outer chord must complete across popup fallback")

            // Popup-local chord must complete on the preview pass ahead of the popup's own onKeyEvent.
            onNodeWithTag("popupSurface").performKeyInput {
                withKeyDown(Key.CtrlLeft) {
                    pressKey(Key.J)
                    pressKey(Key.L)
                }
            }
            waitForIdle()
            assertEquals(1, popupChordHits, "popup-local chord must complete in preview")
            assertEquals(0, popupKeyHandlerHits, "popup onKeyEvent must not preempt the popup's own chord completion")
        }
    }
}
