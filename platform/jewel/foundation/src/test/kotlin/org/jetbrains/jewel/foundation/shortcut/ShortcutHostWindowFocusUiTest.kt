// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.jewel.foundation.shortcut

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.key
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import java.awt.Panel
import java.awt.event.InputEvent
import java.awt.event.KeyEvent as AwtKeyEvent
import org.jetbrains.jewel.foundation.InternalJewelApi
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** UI tests for multi-window command boundaries when a modal window takes focus from an owner window. */
@OptIn(ExperimentalTestApi::class)
internal class ShortcutHostWindowFocusUiTest {
    private val ownerFocus = FocusRequester()
    private val modalFocus = FocusRequester()

    private suspend fun ComposeUiTest.focus(requester: FocusRequester) {
        runOnIdle { requester.requestFocus() }
        awaitIdle()
    }

    @Test
    fun `focused modal window root blocks command bindings in a deactivated owner window`() {
        runComposeUiTest {
            val ownerWindow =
                object : WindowInfo {
                    override var isWindowFocused: Boolean by mutableStateOf(true)
                }
            val modalWindow =
                object : WindowInfo {
                    override var isWindowFocused: Boolean by mutableStateOf(false)
                }
            val cut = JewelAction(JewelActionId("test.ui.modalCut"), "Cut")
            val keymap =
                InMemoryJewelKeymap("modal").apply {
                    bind(cut.id, JewelKeySequence(JewelKeyStroke(Key.X, ctrl = true)))
                }
            val localHost = JewelShortcutHostState { keymap }
            var ownerCuts = 0
            var showModal by mutableStateOf(false)

            setContent {
                CompositionLocalProvider(LocalWindowInfo provides ownerWindow) {
                    Box(localHost.resolverRootModifier) {
                        Box(Modifier.shortcut(cut) { ownerCuts++ }.focusRequester(ownerFocus).focusable())
                    }
                }
                if (showModal) {
                    CompositionLocalProvider(LocalWindowInfo provides modalWindow) {
                        Box(localHost.resolverRootModifier) { Box(Modifier.focusRequester(modalFocus).focusable()) }
                    }
                }
            }
            focus(ownerFocus)

            val ctrlX =
                AwtKeyEvent(
                        Panel(),
                        AwtKeyEvent.KEY_PRESSED,
                        0L,
                        InputEvent.CTRL_DOWN_MASK,
                        AwtKeyEvent.VK_X,
                        AwtKeyEvent.CHAR_UNDEFINED,
                    )
                    .toComposeKeyEvent()

            val presentationFlow = localHost.presentations.acquire(cut.id)
            runOnIdle {
                assertTrue(presentationFlow.value.enabled)
                assertTrue(localHost.onPreviewKeyEvent(ctrlX))
                assertEquals(1, ownerCuts)
                ownerWindow.isWindowFocused = false
                modalWindow.isWindowFocused = true
                showModal = true
            }
            waitForIdle()

            runOnIdle {
                assertFalse(
                    presentationFlow.value.enabled,
                    "window focus transition to modal must invalidate presentation flow",
                )
                assertFalse(
                    localHost.onPreviewKeyEvent(ctrlX),
                    "deactivated owner command binding must not fire while a modal window root is focused",
                )
                assertEquals(1, ownerCuts)
            }
        }
    }

    @OptIn(ExperimentalComposeUiApi::class, InternalJewelApi::class)
    @Test
    fun `an unfocused modeless dialog sharing the host does not take keys from the focused main window`() {
        // Each window has its own scene, so each keeps its own focused node, as two real windows do.
        val mainWindow =
            object : WindowInfo {
                override var isWindowFocused: Boolean by mutableStateOf(true)
            }
        val dialogWindow =
            object : WindowInfo {
                override var isWindowFocused: Boolean by mutableStateOf(false)
            }
        val ping = JewelAction(JewelActionId("test.ui.ping"), "Ping")
        val keymap =
            InMemoryJewelKeymap("modeless").apply { bind(ping.id, JewelKeySequence(JewelKeyStroke(Key.G, alt = true))) }
        val sharedHost = JewelShortcutHostState { keymap }
        val claimJ = JewelKeySequence(JewelKeyStroke(Key.J, alt = true))
        var mainPings = 0
        var mainClaims = 0
        var dialogPings = 0
        var dialogClaims = 0
        val mainFocus = FocusRequester()
        val dialogFocus = FocusRequester()

        val mainScene =
            ImageComposeScene(100, 100) {
                CompositionLocalProvider(LocalWindowInfo provides mainWindow) {
                    Box(sharedHost.resolverRootModifier) {
                        Box(
                            Modifier.shortcut(ping) { mainPings++ }
                                .claimShortcut(claimJ) { mainClaims++ }
                                .focusRequester(mainFocus)
                                .focusable()
                        )
                    }
                }
            }
        val dialogScene =
            ImageComposeScene(100, 100) {
                CompositionLocalProvider(LocalWindowInfo provides dialogWindow) {
                    Box(sharedHost.resolverRootModifier) {
                        Box(
                            Modifier.shortcut(ping) { dialogPings++ }
                                .claimShortcut(claimJ) { dialogClaims++ }
                                .focusRequester(dialogFocus)
                                .focusable()
                        )
                    }
                }
            }
        try {
            fun renderBoth() {
                mainScene.render()
                dialogScene.render()
            }
            renderBoth()
            mainFocus.requestFocus()
            // The user opens the modeless dialog and clicks into it.
            mainWindow.isWindowFocused = false
            dialogWindow.isWindowFocused = true
            dialogFocus.requestFocus()
            renderBoth()
            // The user clicks back into the main window. The dialog stays open, and its node keeps Compose focus.
            dialogWindow.isWindowFocused = false
            mainWindow.isWindowFocused = true
            renderBoth()

            fun altKey(keyCode: Int) =
                AwtKeyEvent(
                        Panel(),
                        AwtKeyEvent.KEY_PRESSED,
                        0L,
                        InputEvent.ALT_DOWN_MASK,
                        keyCode,
                        AwtKeyEvent.CHAR_UNDEFINED,
                    )
                    .toComposeKeyEvent()
            sharedHost.onPreviewKeyEvent(altKey(AwtKeyEvent.VK_G))
            sharedHost.onPreviewKeyEvent(altKey(AwtKeyEvent.VK_J))

            assertEquals(
                listOf(1, 1, 0, 0),
                listOf(mainPings, mainClaims, dialogPings, dialogClaims),
                "[main Ping, main claim, dialog Ping, dialog claim] after Alt+G and Alt+J in the main window",
            )
            // Cross-surface handler resolution (used by bridge $Copy/$Cut/$SelectAll) must also respect activeRoots().
            sharedHost
                .resolveFocusedHandlerForComponent(ping.id, targetComponent = Panel(), allowCrossSurfaceFallback = true)
                ?.invoke()
            assertEquals(listOf(2, 1, 0, 0), listOf(mainPings, mainClaims, dialogPings, dialogClaims))
        } finally {
            dialogScene.close()
            mainScene.close()
        }
    }

    @OptIn(ExperimentalComposeUiApi::class, InternalJewelApi::class)
    @Test
    fun `popup overlay overrides focused main window even when popup WindowInfo is unfocused and modeless dialog is open`() {
        val mainWindow =
            object : WindowInfo {
                override var isWindowFocused: Boolean by mutableStateOf(true)
            }
        val popupWindow =
            object : WindowInfo {
                override var isWindowFocused: Boolean by mutableStateOf(false)
            }
        val dialogWindow =
            object : WindowInfo {
                override var isWindowFocused: Boolean by mutableStateOf(false)
            }
        val ping = JewelAction(JewelActionId("test.ui.overlayPing"), "Ping")
        val keymap =
            InMemoryJewelKeymap("overlay").apply { bind(ping.id, JewelKeySequence(JewelKeyStroke(Key.G, alt = true))) }
        val sharedHost = JewelShortcutHostState { keymap }
        val claimJ = JewelKeySequence(JewelKeyStroke(Key.J, alt = true))
        var mainPings = 0
        var mainClaims = 0
        var popupPings = 0
        var popupClaims = 0
        var dialogPings = 0
        var dialogClaims = 0
        val mainFocus = FocusRequester()
        val popupFocus = FocusRequester()
        val dialogFocus = FocusRequester()

        val mainScene =
            ImageComposeScene(100, 100) {
                CompositionLocalProvider(LocalWindowInfo provides mainWindow) {
                    Box(sharedHost.resolverRootModifier) {
                        Box(
                            Modifier.shortcut(ping) { mainPings++ }
                                .claimShortcut(claimJ) { mainClaims++ }
                                .focusRequester(mainFocus)
                                .focusable()
                        )
                    }
                }
            }
        val popupScene =
            ImageComposeScene(100, 100) {
                CompositionLocalProvider(LocalWindowInfo provides popupWindow) {
                    Box(sharedHost.popupResolverRootModifier(mainWindow)) {
                        Box(
                            Modifier.shortcut(ping) { popupPings++ }
                                .claimShortcut(claimJ) { popupClaims++ }
                                .focusRequester(popupFocus)
                                .focusable()
                        )
                    }
                }
            }
        val dialogScene =
            ImageComposeScene(100, 100) {
                CompositionLocalProvider(LocalWindowInfo provides dialogWindow) {
                    Box(sharedHost.resolverRootModifier) {
                        Box(
                            Modifier.shortcut(ping) { dialogPings++ }
                                .claimShortcut(claimJ) { dialogClaims++ }
                                .focusRequester(dialogFocus)
                                .focusable()
                        )
                    }
                }
            }
        try {
            fun renderAll() {
                mainScene.render()
                popupScene.render()
                dialogScene.render()
            }
            renderAll()
            mainFocus.requestFocus()
            popupFocus.requestFocus()
            dialogFocus.requestFocus()
            renderAll()

            fun altKey(keyCode: Int) =
                AwtKeyEvent(
                        Panel(),
                        AwtKeyEvent.KEY_PRESSED,
                        0L,
                        InputEvent.ALT_DOWN_MASK,
                        keyCode,
                        AwtKeyEvent.CHAR_UNDEFINED,
                    )
                    .toComposeKeyEvent()

            assertTrue(sharedHost.onPreviewKeyEvent(altKey(AwtKeyEvent.VK_G)))
            assertTrue(sharedHost.onPreviewKeyEvent(altKey(AwtKeyEvent.VK_J)))

            assertEquals(
                listOf(0, 0, 1, 1, 0, 0),
                listOf(mainPings, mainClaims, popupPings, popupClaims, dialogPings, dialogClaims),
                "[main Ping, main claim, popup Ping, popup claim, dialog Ping, dialog claim]",
            )
        } finally {
            dialogScene.close()
            popupScene.close()
            mainScene.close()
        }
    }

    @OptIn(ExperimentalComposeUiApi::class, InternalJewelApi::class)
    @Test
    fun `popup owned by unfocused modeless dialog does not steal commands, claims, or cross-surface handlers from focused main window`() {
        val mainWindow =
            object : WindowInfo {
                override var isWindowFocused: Boolean by mutableStateOf(true)
            }
        val dialogWindow =
            object : WindowInfo {
                override var isWindowFocused: Boolean by mutableStateOf(false)
            }
        val popupWindow =
            object : WindowInfo {
                override var isWindowFocused: Boolean by mutableStateOf(false)
            }
        val ping = JewelAction(JewelActionId("test.ui.dialogPopupPing"), "Ping")
        val keymap =
            InMemoryJewelKeymap("dialog-popup").apply {
                bind(ping.id, JewelKeySequence(JewelKeyStroke(Key.G, alt = true)))
            }
        val sharedHost = JewelShortcutHostState { keymap }
        val claimJ = JewelKeySequence(JewelKeyStroke(Key.J, alt = true))
        var mainPings = 0
        var mainClaims = 0
        var mainRawClaims = 0
        var popupPings = 0
        var popupClaims = 0
        var popupRawClaims = 0
        val mainFocus = FocusRequester()
        val dialogFocus = FocusRequester()
        val popupFocus = FocusRequester()

        val mainScene =
            ImageComposeScene(100, 100) {
                CompositionLocalProvider(LocalWindowInfo provides mainWindow) {
                    Box(sharedHost.resolverRootModifier) {
                        Box(
                            Modifier.shortcut(ping) { mainPings++ }
                                .claimShortcut(claimJ) { mainClaims++ }
                                .claimKeyEvent({ it.key == Key.K }) { mainRawClaims++ }
                                .focusRequester(mainFocus)
                                .focusable()
                        )
                    }
                }
            }
        val dialogScene =
            ImageComposeScene(100, 100) {
                CompositionLocalProvider(LocalWindowInfo provides dialogWindow) {
                    Box(sharedHost.resolverRootModifier) { Box(Modifier.focusRequester(dialogFocus).focusable()) }
                }
            }
        val dialogPopupScene =
            ImageComposeScene(100, 100) {
                CompositionLocalProvider(LocalWindowInfo provides popupWindow) {
                    Box(sharedHost.popupResolverRootModifier(dialogWindow)) {
                        Box(
                            Modifier.shortcut(ping) { popupPings++ }
                                .claimShortcut(claimJ) { popupClaims++ }
                                .claimKeyEvent({ it.key == Key.K }) { popupRawClaims++ }
                                .focusRequester(popupFocus)
                                .focusable()
                        )
                    }
                }
            }
        try {
            fun renderAll() {
                mainScene.render()
                dialogScene.render()
                dialogPopupScene.render()
            }
            renderAll()
            mainFocus.requestFocus()
            // User focuses dialog, opens a popup inside it, then clicks back to main window while popup remains open.
            mainWindow.isWindowFocused = false
            dialogWindow.isWindowFocused = true
            dialogFocus.requestFocus()
            popupFocus.requestFocus()
            renderAll()
            dialogWindow.isWindowFocused = false
            mainWindow.isWindowFocused = true
            renderAll()

            fun keyEvent(keyCode: Int, modifiers: Int = 0) =
                AwtKeyEvent(Panel(), AwtKeyEvent.KEY_PRESSED, 0L, modifiers, keyCode, AwtKeyEvent.CHAR_UNDEFINED)
                    .toComposeKeyEvent()

            assertTrue(sharedHost.onPreviewKeyEvent(keyEvent(AwtKeyEvent.VK_G, InputEvent.ALT_DOWN_MASK)))
            assertTrue(sharedHost.onPreviewKeyEvent(keyEvent(AwtKeyEvent.VK_J, InputEvent.ALT_DOWN_MASK)))
            assertTrue(sharedHost.onPreviewKeyEvent(keyEvent(AwtKeyEvent.VK_K)))
            assertEquals(
                listOf(1, 1, 1, 0, 0, 0),
                listOf(mainPings, mainClaims, mainRawClaims, popupPings, popupClaims, popupRawClaims),
            )

            sharedHost
                .resolveFocusedHandlerForComponent(ping.id, targetComponent = Panel(), allowCrossSurfaceFallback = true)
                ?.invoke()
            assertEquals(listOf(2, 0), listOf(mainPings, popupPings))
        } finally {
            dialogPopupScene.close()
            dialogScene.close()
            mainScene.close()
        }
    }

    @OptIn(ExperimentalComposeUiApi::class)
    @Test
    fun `unfocused modeless dialog does not steal raw key claims from focused main window`() {
        val mainWindow =
            object : WindowInfo {
                override var isWindowFocused: Boolean by mutableStateOf(true)
            }
        val dialogWindow =
            object : WindowInfo {
                override var isWindowFocused: Boolean by mutableStateOf(false)
            }
        val sharedHost = JewelShortcutHostState { InMemoryJewelKeymap("raw-claim") }
        var mainRawClaims = 0
        var dialogRawClaims = 0
        val mainFocus = FocusRequester()
        val dialogFocus = FocusRequester()

        val mainScene =
            ImageComposeScene(100, 100) {
                CompositionLocalProvider(LocalWindowInfo provides mainWindow) {
                    Box(sharedHost.resolverRootModifier) {
                        Box(
                            Modifier.claimKeyEvent({ it.key == Key.K }) { mainRawClaims++ }
                                .focusRequester(mainFocus)
                                .focusable()
                        )
                    }
                }
            }
        val dialogScene =
            ImageComposeScene(100, 100) {
                CompositionLocalProvider(LocalWindowInfo provides dialogWindow) {
                    Box(sharedHost.resolverRootModifier) {
                        Box(
                            Modifier.claimKeyEvent({ it.key == Key.K }) { dialogRawClaims++ }
                                .focusRequester(dialogFocus)
                                .focusable()
                        )
                    }
                }
            }
        try {
            mainScene.render()
            dialogScene.render()
            mainFocus.requestFocus()
            mainWindow.isWindowFocused = false
            dialogWindow.isWindowFocused = true
            dialogFocus.requestFocus()
            mainScene.render()
            dialogScene.render()
            dialogWindow.isWindowFocused = false
            mainWindow.isWindowFocused = true
            mainScene.render()
            dialogScene.render()

            val kEvent =
                AwtKeyEvent(Panel(), AwtKeyEvent.KEY_PRESSED, 0L, 0, AwtKeyEvent.VK_K, AwtKeyEvent.CHAR_UNDEFINED)
                    .toComposeKeyEvent()
            assertTrue(sharedHost.onPreviewKeyEvent(kEvent))
            assertEquals(listOf(1, 0), listOf(mainRawClaims, dialogRawClaims))
        } finally {
            dialogScene.close()
            mainScene.close()
        }
    }

    @OptIn(ExperimentalComposeUiApi::class)
    @Test
    fun `clearing active window focus during dispatch resets OnceUntilRelease even when an unfocused dialog keeps subtree focus`() {
        val mainWindow =
            object : WindowInfo {
                override var isWindowFocused: Boolean by mutableStateOf(true)
            }
        val dialogWindow =
            object : WindowInfo {
                override var isWindowFocused: Boolean by mutableStateOf(false)
            }
        val sharedHost = JewelShortcutHostState { InMemoryJewelKeymap("deferred-reset") }
        val claimL = JewelKeySequence(JewelKeyStroke(Key.L, ctrl = true))
        val mainFocus = FocusRequester()
        val dialogFocus = FocusRequester()
        var hits = 0

        val mainScene =
            ImageComposeScene(100, 100) {
                val mainFocusManager = LocalFocusManager.current
                CompositionLocalProvider(LocalWindowInfo provides mainWindow) {
                    Box(sharedHost.resolverRootModifier) {
                        Box(
                            Modifier.claimShortcut(claimL, repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease) {
                                    hits++
                                    mainFocusManager.clearFocus(force = true)
                                }
                                .focusRequester(mainFocus)
                                .focusable()
                        )
                    }
                }
            }
        val dialogScene =
            ImageComposeScene(100, 100) {
                CompositionLocalProvider(LocalWindowInfo provides dialogWindow) {
                    Box(sharedHost.resolverRootModifier) { Box(Modifier.focusRequester(dialogFocus).focusable()) }
                }
            }
        try {
            mainScene.render()
            dialogScene.render()
            mainFocus.requestFocus()
            // Focus the modeless dialog so its root retains subtreeHadFocusState == true after deactivation.
            mainWindow.isWindowFocused = false
            dialogWindow.isWindowFocused = true
            dialogFocus.requestFocus()
            mainScene.render()
            dialogScene.render()
            dialogWindow.isWindowFocused = false
            mainWindow.isWindowFocused = true
            mainScene.render()
            dialogScene.render()

            val ctrlLDown =
                AwtKeyEvent(
                        Panel(),
                        AwtKeyEvent.KEY_PRESSED,
                        0L,
                        InputEvent.CTRL_DOWN_MASK,
                        AwtKeyEvent.VK_L,
                        AwtKeyEvent.CHAR_UNDEFINED,
                    )
                    .toComposeKeyEvent()

            // Handler clears focus in the active main window; deferred reset must inspect activeRoots(), not
            // attachedRoots (where the unfocused dialog still has subtreeHadFocusState == true).
            assertTrue(sharedHost.onPreviewKeyEvent(ctrlLDown))
            assertEquals(1, hits)

            mainFocus.requestFocus()
            mainScene.render()

            assertTrue(sharedHost.onPreviewKeyEvent(ctrlLDown))
            assertEquals(2, hits, "OnceUntilRelease latch must reset when all active roots lose focus during dispatch")
        } finally {
            dialogScene.close()
            mainScene.close()
        }
    }
}
