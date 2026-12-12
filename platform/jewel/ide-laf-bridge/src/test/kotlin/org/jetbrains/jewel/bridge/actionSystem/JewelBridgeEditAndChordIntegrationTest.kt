// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.jewel.bridge.actionSystem

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import com.intellij.ide.DataManager
import com.intellij.ide.impl.HeadlessDataManager
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.ActionUiKind
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.actionSystem.KeyboardShortcut
import com.intellij.openapi.actionSystem.PlatformCoreDataKeys
import com.intellij.openapi.actionSystem.PlatformDataKeys
import com.intellij.openapi.actionSystem.Presentation
import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.openapi.keymap.Keymap
import com.intellij.openapi.keymap.ex.KeymapManagerEx
import com.intellij.openapi.keymap.impl.IdeKeyEventDispatcher
import com.intellij.openapi.keymap.impl.KeymapImpl
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.DumbModeTestUtils
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.util.ThrowableRunnable
import com.intellij.util.ui.UIUtil
import java.awt.Component
import java.awt.DefaultKeyboardFocusManager
import java.awt.KeyboardFocusManager
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import javax.swing.JPanel
import javax.swing.JTextField
import javax.swing.KeyStroke
import org.jetbrains.jewel.bridge.JewelComposePanelWrapper
import org.jetbrains.jewel.bridge.installBridgeClaimLane
import org.jetbrains.jewel.foundation.shortcut.InMemoryJewelKeymap
import org.jetbrains.jewel.foundation.shortcut.JewelAction
import org.jetbrains.jewel.foundation.shortcut.JewelActionId
import org.jetbrains.jewel.foundation.shortcut.JewelActions
import org.jetbrains.jewel.foundation.shortcut.JewelKeySequence
import org.jetbrains.jewel.foundation.shortcut.JewelKeyStroke
import org.jetbrains.jewel.foundation.shortcut.JewelShortcutHostState
import org.jetbrains.jewel.foundation.shortcut.ShortcutRepeatPolicy
import org.jetbrains.jewel.foundation.shortcut.claimShortcut
import org.jetbrains.jewel.foundation.shortcut.shortcut
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * Platform integration tests for dumb-mode Copy/Cut/Paste providers and in-flight IDE two-stroke chord precedence over
 * single-stroke Jewel claims.
 */
@TestApplication
@OptIn(ExperimentalTestApi::class)
internal class JewelBridgeEditAndChordIntegrationTest {
    companion object {
        private val projectFixture = projectFixture()

        private const val KEYMAP_NAME = "JewelBridgeEditAndChordTestKeymap"
        private const val CHORD_ACTION_ID = "test.jewel.bridge.chord"
    }

    private class StubFocusManager(private val owner: Component) : DefaultKeyboardFocusManager() {
        override fun getFocusOwner(): Component = owner
    }

    private lateinit var keymap: KeymapImpl
    private lateinit var savedKeymap: Keymap
    private lateinit var savedFocusManager: KeyboardFocusManager
    private lateinit var testDisposable: Disposable

    private var awtFocusOwner: Component? = null
    private lateinit var parentPanel: JPanel
    private lateinit var wrapper: JewelComposePanelWrapper
    private lateinit var inner: JTextField

    private val state = JewelShortcutHostState { InMemoryJewelKeymap("bridge-claims-only") }
    private val focusNode = FocusRequester()
    private val chordAction = JewelAction(JewelActionId(CHORD_ACTION_ID), "Chord Action")

    private var copyCount = 0
    private var cutCount = 0
    private var pasteCount = 0
    private var chordCount = 0
    private var claimCount = 0

    @BeforeEach
    fun setUp() {
        savedFocusManager = KeyboardFocusManager.getCurrentKeyboardFocusManager()
        JewelActionMappings.installStandardMappings()
        testDisposable = Disposer.newDisposable("JewelBridgeEditAndChordIntegrationTest")
        val dataManager = DataManager.getInstance() as HeadlessDataManager
        @Suppress("DEPRECATION")
        dataManager.setTestDataProvider(
            { dataId ->
                when {
                    CommonDataKeys.PROJECT.`is`(dataId) -> projectFixture.get()
                    JEWEL_SHORTCUT_HOST_STATE.`is`(dataId) -> findJewelShortcutHost(awtFocusOwner)
                    PlatformCoreDataKeys.CONTEXT_COMPONENT.`is`(dataId) -> awtFocusOwner
                    PlatformDataKeys.COPY_PROVIDER.`is`(dataId) -> ComposeCopyProvider()
                    PlatformDataKeys.CUT_PROVIDER.`is`(dataId) -> ComposeCutProvider()
                    PlatformDataKeys.PASTE_PROVIDER.`is`(dataId) -> ComposePasteProvider()
                    else -> null
                }
            },
            testDisposable,
        )

        keymap = KeymapImpl()
        keymap.name = KEYMAP_NAME
        KeymapManagerEx.getInstanceEx().schemeManager.addScheme(keymap, false)
        savedKeymap = KeymapManagerEx.getInstanceEx().activeKeymap
        KeymapManagerEx.getInstanceEx().activeKeymap = keymap

        runInEdtAndWait {
            parentPanel = JPanel()
            wrapper = JewelComposePanelWrapper(focusOnClickInside = false)
            inner = JTextField()
            wrapper.composePanel.add(inner)
            parentPanel.add(wrapper)
            wrapper.shortcutHostState = state
        }

        awtFocusOwner = inner
        KeyboardFocusManager.setCurrentKeyboardFocusManager(StubFocusManager(inner))
        IndexingTestUtil.waitUntilIndexesAreReady(projectFixture.get())
    }

    @AfterEach
    fun tearDown() {
        Disposer.dispose(testDisposable)
        KeyboardFocusManager.setCurrentKeyboardFocusManager(savedFocusManager)
        val actionManager = ActionManager.getInstance()
        if (actionManager.getAction(CHORD_ACTION_ID) != null) actionManager.unregisterAction(CHORD_ACTION_ID)
        KeymapManagerEx.getInstanceEx().activeKeymap = savedKeymap
        KeymapManagerEx.getInstanceEx().schemeManager.removeScheme(keymap)
    }

    private suspend fun ComposeUiTest.setUpFocusedComposeContent() {
        setContent {
            Box(state.resolverRootModifier) {
                Box(
                    Modifier.shortcut(chordAction) { chordCount++ }
                        .shortcut(JewelActions.Copy, repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease) {
                            copyCount++
                        }
                        .shortcut(JewelActions.Cut, repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease) { cutCount++ }
                        .shortcut(JewelActions.Paste, repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease) {
                            pasteCount++
                        }
                        .claimShortcut(JewelKeySequence(JewelKeyStroke(Key.D, ctrl = true))) { claimCount++ }
                        .focusRequester(focusNode)
                        .focusable()
                )
            }
        }
        runOnIdle { focusNode.requestFocus() }
        awaitIdle()
    }

    private fun dispatchThroughIdeQueue(dispatcher: IdeKeyEventDispatcher, stroke: KeyStroke) {
        runInEdtAndWait {
            val event =
                KeyEvent(
                    inner,
                    KeyEvent.KEY_PRESSED,
                    System.currentTimeMillis(),
                    stroke.modifiers,
                    stroke.keyCode,
                    KeyEvent.CHAR_UNDEFINED,
                )
            if (!dispatcher.dispatchKeyEvent(event)) {
                KeyboardFocusManager.getCurrentKeyboardFocusManager().dispatchEvent(event)
            }
            UIUtil.dispatchAllInvocationEvents()
        }
    }

    private fun updateAction(action: AnAction, context: DataContext, presentation: Presentation) {
        runInEdtAndWait {
            val event =
                AnActionEvent.createEvent(
                    action,
                    context,
                    presentation,
                    ActionPlaces.MAIN_MENU,
                    ActionUiKind.NONE,
                    null,
                )
            ActionUtil.updateAction(action, event)
        }
    }

    @Test
    fun `focused Copy, Cut, and Paste bindings work while the IDE indexes in dumb mode`() {
        runComposeUiTest {
            setUpFocusedComposeContent()
            val ctrlC = KeyStroke.getKeyStroke(KeyEvent.VK_C, InputEvent.CTRL_DOWN_MASK)
            val ctrlX = KeyStroke.getKeyStroke(KeyEvent.VK_X, InputEvent.CTRL_DOWN_MASK)
            val ctrlV = KeyStroke.getKeyStroke(KeyEvent.VK_V, InputEvent.CTRL_DOWN_MASK)
            keymap.addShortcut(IdeActions.ACTION_COPY, KeyboardShortcut(ctrlC, null))
            keymap.addShortcut(IdeActions.ACTION_CUT, KeyboardShortcut(ctrlX, null))
            keymap.addShortcut(IdeActions.ACTION_PASTE, KeyboardShortcut(ctrlV, null))

            var cutEnabledInMenu = false
            val removeLane = installBridgeClaimLane(wrapper, state)
            try {
                DumbModeTestUtils.runInDumbModeSynchronously(
                    projectFixture.get(),
                    ThrowableRunnable {
                        dispatchThroughIdeQueue(IdeKeyEventDispatcher(null), ctrlC)
                        dispatchThroughIdeQueue(IdeKeyEventDispatcher(null), ctrlX)
                        dispatchThroughIdeQueue(IdeKeyEventDispatcher(null), ctrlV)
                        val cutAction = ActionManager.getInstance().getAction(IdeActions.ACTION_CUT)
                        val presentation = Presentation().apply { copyFrom(cutAction.templatePresentation) }
                        updateAction(cutAction, DataManager.getInstance().getDataContext(inner), presentation)
                        cutEnabledInMenu = presentation.isEnabled
                    },
                )
            } finally {
                removeLane()
            }

            assertEquals(
                listOf(1, 1, 1, true),
                listOf(copyCount, cutCount, pasteCount, cutEnabledInMenu),
                "[Copy runs, Cut runs, Paste runs, Cut enabled in menu]",
            )
        }
    }

    @Test
    fun `in-flight IDE two-stroke chord completes ahead of a focused Jewel claim on its second stroke`() {
        runComposeUiTest {
            setUpFocusedComposeContent()
            ActionManager.getInstance().registerAction(CHORD_ACTION_ID, JewelActionBridgeAction())
            val ctrlK = KeyStroke.getKeyStroke(KeyEvent.VK_K, InputEvent.CTRL_DOWN_MASK)
            val ctrlD = KeyStroke.getKeyStroke(KeyEvent.VK_D, InputEvent.CTRL_DOWN_MASK)
            keymap.addShortcut(CHORD_ACTION_ID, KeyboardShortcut(ctrlK, ctrlD))

            val removeLane = installBridgeClaimLane(wrapper, state)
            try {
                val dispatcher = IdeKeyEventDispatcher(null)
                dispatchThroughIdeQueue(dispatcher, ctrlK)
                dispatchThroughIdeQueue(dispatcher, ctrlD)
                assertEquals(listOf(1, 0), listOf(chordCount, claimCount), "[chord runs, claim runs]")
            } finally {
                removeLane()
            }
        }
    }
}
