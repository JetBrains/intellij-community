// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.jewel.foundation.shortcut

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import java.awt.Panel
import java.awt.event.InputEvent
import java.awt.event.KeyEvent as AwtKeyEvent
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** UI tests verifying deferred focus-loss settlement when focus moves within a resolver root outside key dispatch. */
@OptIn(ExperimentalTestApi::class)
internal class ShortcutHostFocusMoveLatchUiTest {
    private suspend fun ComposeUiTest.focus(requester: FocusRequester) {
        runOnIdle { requester.requestFocus() }
        awaitIdle()
    }

    private fun keyEvent(id: Int, keyCode: Int, modifiers: Int = 0, keyChar: Char = AwtKeyEvent.CHAR_UNDEFINED) =
        AwtKeyEvent(Panel(), id, 0L, modifiers, keyCode, keyChar).toComposeKeyEvent()

    @Test
    fun `a focus move in LaunchedEffect after dispatch keeps the OnceUntilRelease latch`() {
        runComposeUiTest {
            val edit = JewelAction(JewelActionId("test.ui.edit"), "Edit")
            val commit = JewelAction(JewelActionId("test.ui.commit"), "Commit")
            val keymap =
                InMemoryJewelKeymap("ui-test-deferred-focus-move").apply {
                    bind(edit.id, JewelKeySequence(JewelKeyStroke(Key.Enter)))
                    bind(commit.id, JewelKeySequence(JewelKeyStroke(Key.Enter)))
                }
            val host = JewelShortcutHostState { keymap }
            val stageFocus = FocusRequester()
            val editorFocus = FocusRequester()
            var editing by mutableStateOf(false)
            var editHits = 0
            var commitHits = 0
            lateinit var focusManager: FocusManager

            setContent {
                focusManager = LocalFocusManager.current
                Box(host.resolverRootModifier) {
                    // Stage stays mounted and focusable while the sibling editor opens and takes focus in
                    // LaunchedEffect.
                    Box(
                        Modifier.shortcut(edit, repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease) {
                                editHits++
                                editing = true
                            }
                            .focusRequester(stageFocus)
                            .focusable()
                    )
                    if (editing) {
                        LaunchedEffect(Unit) { editorFocus.requestFocus() }
                        Box(
                            Modifier.shortcut(commit, repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease) {
                                    commitHits++
                                }
                                .focusRequester(editorFocus)
                                .focusable()
                        )
                    }
                }
            }
            focus(stageFocus)
            val enterDown = keyEvent(AwtKeyEvent.KEY_PRESSED, AwtKeyEvent.VK_ENTER, keyChar = '\n')
            val enterUp = keyEvent(AwtKeyEvent.KEY_RELEASED, AwtKeyEvent.VK_ENTER, keyChar = '\n')

            // Initial press opens the editor; its LaunchedEffect moves focus a frame later with dispatchDepth == 0.
            runOnIdle { assertTrue(host.onPreviewKeyEvent(enterDown)) }
            waitForIdle()
            assertEquals(1, editHits)
            assertEquals(0, commitHits)

            // Held Enter auto-repeat must stay suppressed instead of immediately committing the freshly opened editor.
            runOnIdle { assertTrue(host.onPreviewKeyEvent(enterDown)) }
            waitForIdle()
            assertEquals(0, commitHits, "held Enter repeat after LaunchedEffect focus move must stay suppressed")

            // Releasing Enter and pressing again commits as a fresh press.
            runOnIdle { host.onPreviewKeyEvent(enterUp) }
            runOnIdle { assertTrue(host.onPreviewKeyEvent(enterDown)) }
            waitForIdle()
            assertEquals(1, commitHits)

            // Real focus loss outside dispatch must still reset the latch once focus settles.
            runOnIdle { focusManager.clearFocus(force = true) }
            waitForIdle()
            focus(editorFocus)
            runOnIdle { assertTrue(host.onPreviewKeyEvent(enterDown)) }
            waitForIdle()
            assertEquals(2, commitHits, "settled focus loss outside dispatch must still reset the latch")
        }
    }

    @Test
    fun `replacing the focused node with an editor focused in LaunchedEffect keeps the OnceUntilRelease latch`() {
        runComposeUiTest {
            val edit = JewelAction(JewelActionId("test.ui.replaceEdit"), "Edit")
            val commit = JewelAction(JewelActionId("test.ui.replaceCommit"), "Commit")
            val keymap =
                InMemoryJewelKeymap("ui-test-replace-focus-move").apply {
                    bind(edit.id, JewelKeySequence(JewelKeyStroke(Key.Enter)))
                    bind(commit.id, JewelKeySequence(JewelKeyStroke(Key.Enter)))
                }
            val host = JewelShortcutHostState { keymap }
            val stageFocus = FocusRequester()
            val editorFocus = FocusRequester()
            var editing by mutableStateOf(false)
            var editHits = 0
            var commitHits = 0

            setContent {
                Box(host.resolverRootModifier) {
                    if (!editing) {
                        Box(
                            Modifier.shortcut(edit, repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease) {
                                    editHits++
                                    editing = true
                                }
                                .focusRequester(stageFocus)
                                .focusable()
                        )
                    } else {
                        LaunchedEffect(Unit) { editorFocus.requestFocus() }
                        Box(
                            Modifier.shortcut(commit, repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease) {
                                    commitHits++
                                }
                                .focusRequester(editorFocus)
                                .focusable()
                        )
                    }
                }
            }
            focus(stageFocus)
            val enterDown = keyEvent(AwtKeyEvent.KEY_PRESSED, AwtKeyEvent.VK_ENTER, keyChar = '\n')

            runOnIdle { assertTrue(host.onPreviewKeyEvent(enterDown)) }
            waitForIdle()
            assertEquals(1, editHits)

            runOnIdle { assertTrue(host.onPreviewKeyEvent(enterDown)) }
            waitForIdle()
            assertEquals(0, commitHits, "held Enter repeat after replacing focused node must stay suppressed")
        }
    }

    @Test
    fun `releasing primary modifier while holding Enter after commit does not trigger stage bare Enter edit`() {
        runComposeUiTest {
            val edit = JewelAction(JewelActionId("test.ui.stageEdit"), "Edit")
            val commit = JewelAction(JewelActionId("test.ui.editorCommit"), "Commit")
            val keymap =
                InMemoryJewelKeymap("ui-test-modifier-first-release").apply {
                    bind(edit.id, JewelKeySequence(JewelKeyStroke(Key.Enter)))
                    bind(commit.id, JewelKeySequence(JewelKeyStroke(Key.Enter, meta = true)))
                }
            val host = JewelShortcutHostState { keymap }
            val stageFocus = FocusRequester()
            val editorFocus = FocusRequester()
            var editing by mutableStateOf(true)
            var editHits = 0
            var commitHits = 0

            setContent {
                Box(host.resolverRootModifier) {
                    Box(
                        Modifier.shortcut(edit, repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease) {
                                editHits++
                                editing = true
                            }
                            .focusRequester(stageFocus)
                            .focusable()
                    )
                    if (editing) {
                        LaunchedEffect(Unit) { editorFocus.requestFocus() }
                        Box(
                            Modifier.shortcut(commit, repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease) {
                                    commitHits++
                                    editing = false
                                    stageFocus.requestFocus()
                                }
                                .focusRequester(editorFocus)
                                .focusable()
                        )
                    }
                }
            }
            waitForIdle()

            val metaEnterDown =
                keyEvent(AwtKeyEvent.KEY_PRESSED, AwtKeyEvent.VK_ENTER, InputEvent.META_DOWN_MASK, keyChar = '\n')
            val metaUp = keyEvent(AwtKeyEvent.KEY_RELEASED, AwtKeyEvent.VK_META)
            val enterDown = keyEvent(AwtKeyEvent.KEY_PRESSED, AwtKeyEvent.VK_ENTER, keyChar = '\n')
            val enterUp = keyEvent(AwtKeyEvent.KEY_RELEASED, AwtKeyEvent.VK_ENTER, keyChar = '\n')

            // Press Cmd+Enter: commits editor and returns focus to stage binding bare Enter.
            runOnIdle { assertTrue(host.onPreviewKeyEvent(metaEnterDown)) }
            waitForIdle()
            assertEquals(1, commitHits)
            assertFalse(editing)

            // Release Cmd while keeping Enter held: bare Enter auto-repeat must stay suppressed.
            runOnIdle { host.onPreviewKeyEvent(metaUp) }
            runOnIdle { assertTrue(host.onPreviewKeyEvent(enterDown)) }
            waitForIdle()
            assertEquals(0, editHits, "held Enter repeat after releasing Meta must not reopen the editor")
            assertFalse(editing)

            // Releasing Enter and pressing again opens the editor as a fresh press.
            runOnIdle { host.onPreviewKeyEvent(enterUp) }
            runOnIdle { assertTrue(host.onPreviewKeyEvent(enterDown)) }
            waitForIdle()
            assertEquals(1, editHits)
            assertTrue(editing)
        }
    }

    @Test
    fun `bridge unclaimed key-down retires post-modifier latch for another key while keeping bare repeat suppressed`() {
        runComposeUiTest {
            val commit = JewelAction(JewelActionId("test.ui.bridgeCommit"), "Commit")
            val edit = JewelAction(JewelActionId("test.ui.bridgeEdit"), "Edit")
            val host = JewelShortcutHostState { InMemoryJewelKeymap("bridge-retire") }
            val focusRequester = FocusRequester()

            setContent {
                Box(host.resolverRootModifier) {
                    Box(
                        Modifier.shortcut(commit, repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease) {}
                            .shortcut(edit, repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease) {}
                            .focusRequester(focusRequester)
                            .focusable()
                    )
                }
            }
            focus(focusRequester)

            val metaEnterDown =
                keyEvent(AwtKeyEvent.KEY_PRESSED, AwtKeyEvent.VK_ENTER, InputEvent.META_DOWN_MASK, keyChar = '\n')
            val metaUp = keyEvent(AwtKeyEvent.KEY_RELEASED, AwtKeyEvent.VK_META)
            val enterDown = keyEvent(AwtKeyEvent.KEY_PRESSED, AwtKeyEvent.VK_ENTER, keyChar = '\n')
            val otherKeyDown = keyEvent(AwtKeyEvent.KEY_PRESSED, AwtKeyEvent.VK_A, keyChar = 'a')

            // Bridge commits Meta+Enter, releases Meta, then sees bare Enter: must remain suppressed.
            runOnIdle {
                assertFalse(host.consumeIfRepeatSuppressed(commit.id, metaEnterDown))
                host.onPreviewKeyEvent(metaUp)
                host.retireStaleTypedSuppressionForUnclaimedKeyDown(enterDown)
                assertTrue(host.consumeIfRepeatSuppressed(edit.id, enterDown))
            }

            // Another unclaimed key (e.g. a native IDE action on 'A') clears the post-modifier latch for Enter.
            runOnIdle {
                host.retireStaleTypedSuppressionForUnclaimedKeyDown(otherKeyDown)
                assertFalse(host.consumeIfRepeatSuppressed(edit.id, enterDown))
            }
        }
    }

    @Test
    fun `moving focus to a sibling outside dispatch preserves an armed chord while leaving the root resets it`() {
        runComposeUiTest {
            val reformat = JewelAction(JewelActionId("test.ui.siblingChord"), "Reformat")
            val keymap =
                InMemoryJewelKeymap("ui-test-sibling-chord").apply {
                    bind(
                        reformat.id,
                        JewelKeySequence(JewelKeyStroke(Key.K, ctrl = true), JewelKeyStroke(Key.D, ctrl = true)),
                    )
                }
            val host = JewelShortcutHostState(chordTimeoutMillis = 0L) { keymap }
            val firstFocus = FocusRequester()
            val secondFocus = FocusRequester()
            val outsideFocus = FocusRequester()
            var hits = 0

            setContent {
                Box {
                    Box(host.resolverRootModifier) {
                        Box(Modifier.shortcut(reformat) { hits++ }.focusRequester(firstFocus).focusable())
                        Box(Modifier.shortcut(reformat) { hits++ }.focusRequester(secondFocus).focusable())
                    }
                    Box(Modifier.focusRequester(outsideFocus).focusable())
                }
            }
            focus(firstFocus)

            val ctrlKDown = keyEvent(AwtKeyEvent.KEY_PRESSED, AwtKeyEvent.VK_K, InputEvent.CTRL_DOWN_MASK)
            val ctrlDDown = keyEvent(AwtKeyEvent.KEY_PRESSED, AwtKeyEvent.VK_D, InputEvent.CTRL_DOWN_MASK)
            runOnIdle { assertTrue(host.onPreviewKeyEvent(ctrlKDown)) }
            waitForIdle()
            assertTrue(host.isAwaitingSecondStroke)

            focus(secondFocus)
            assertTrue(
                host.isAwaitingSecondStroke,
                "moving focus to a sibling under the same root must preserve the pending chord",
            )

            runOnIdle { assertTrue(host.onPreviewKeyEvent(ctrlDDown)) }
            waitForIdle()
            assertEquals(1, hits)

            // Arm again and move focus outside the resolver root: chord must clear once settled.
            runOnIdle { assertTrue(host.onPreviewKeyEvent(ctrlKDown)) }
            waitForIdle()
            assertTrue(host.isAwaitingSecondStroke)
            focus(outsideFocus)
            assertFalse(
                host.isAwaitingSecondStroke,
                "moving focus outside the resolver root must clear the pending chord",
            )
        }
    }

    @OptIn(ExperimentalComposeUiApi::class)
    @Test
    fun `unfocused dialog gaining focus outside dispatch does not cancel deferred reset for active window`() {
        val mainWindow =
            object : WindowInfo {
                override var isWindowFocused: Boolean by mutableStateOf(true)
            }
        val dialogWindow =
            object : WindowInfo {
                override var isWindowFocused: Boolean by mutableStateOf(false)
            }
        val sharedHost = JewelShortcutHostState { InMemoryJewelKeymap("deferred-dialog-gain") }
        val claimL = JewelKeySequence(JewelKeyStroke(Key.L, ctrl = true))
        val mainFocus = FocusRequester()
        val dialogFocus = FocusRequester()
        lateinit var mainFocusManager: FocusManager
        var hits = 0

        val mainScene =
            ImageComposeScene(100, 100) {
                mainFocusManager = LocalFocusManager.current
                CompositionLocalProvider(LocalWindowInfo provides mainWindow) {
                    Box(sharedHost.resolverRootModifier) {
                        Box(
                            Modifier.claimShortcut(claimL, repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease) {
                                    hits++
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
            mainScene.render()

            val ctrlLDown = keyEvent(AwtKeyEvent.KEY_PRESSED, AwtKeyEvent.VK_L, InputEvent.CTRL_DOWN_MASK)
            assertTrue(sharedHost.onPreviewKeyEvent(ctrlLDown))
            assertEquals(1, hits)

            // Clear focus in the active window outside dispatch, then focus an inactive modeless dialog before the
            // next frame settles; the inactive dialog must not cancel the pending deferred reset.
            mainFocusManager.clearFocus(force = true)
            dialogFocus.requestFocus()
            mainScene.render(nanoTime = 16_000_000L)
            dialogScene.render(nanoTime = 16_000_000L)

            mainFocus.requestFocus()
            mainScene.render(nanoTime = 32_000_000L)
            assertTrue(sharedHost.onPreviewKeyEvent(ctrlLDown))
            assertEquals(2, hits, "inactive dialog gaining focus must not suppress active window focus-loss reset")
        } finally {
            dialogScene.close()
            mainScene.close()
        }
    }
}
