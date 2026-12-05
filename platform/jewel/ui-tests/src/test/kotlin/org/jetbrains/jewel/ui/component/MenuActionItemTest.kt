// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.jewel.ui.component

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import com.intellij.platform.icons.iconDescriptor
import java.awt.Panel
import java.awt.Shape
import java.awt.event.InputEvent
import java.awt.event.KeyEvent as AwtKeyEvent
import javax.swing.KeyStroke
import org.jetbrains.jewel.foundation.JewelFlags
import org.jetbrains.jewel.foundation.shortcut.InMemoryJewelKeymap
import org.jetbrains.jewel.foundation.shortcut.JewelShortcutHostState
import org.jetbrains.jewel.foundation.shortcut.ProvideJewelShortcutHost
import org.jetbrains.jewel.foundation.shortcut.toComposeKeyEvent
import org.jetbrains.jewel.intui.standalone.theme.IntUiTheme
import org.jetbrains.jewel.ui.LocalMenuItemShortcutProvider
import org.jetbrains.jewel.ui.MenuItemShortcutProvider
import org.jetbrains.jewel.ui.icon.IconKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Verifies [MenuScope.actionItem] semantics, keep-open behavior, icon precedence/gutter, and duplicate shortcuts. */
internal class MenuActionItemTest {
    @JvmField @Rule internal val rule = createComposeRule()

    private class InlinePopupRenderer : PopupRenderer {
        @Composable
        override fun Popup(
            popupPositionProvider: PopupPositionProvider,
            properties: PopupProperties,
            onDismissRequest: ((inputMode: InputMode) -> Unit)?,
            onPreviewKeyEvent: ((KeyEvent) -> Boolean)?,
            onKeyEvent: ((KeyEvent) -> Boolean)?,
            cornerSize: CornerSize,
            windowShape: ((IntSize) -> Shape)?,
            content: @Composable () -> Unit,
        ) {
            content()
        }

        @Suppress("OVERRIDE_DEPRECATION")
        @Composable
        override fun Popup(
            popupPositionProvider: PopupPositionProvider,
            properties: PopupProperties,
            onDismissRequest: (() -> Unit)?,
            onPreviewKeyEvent: ((KeyEvent) -> Boolean)?,
            onKeyEvent: ((KeyEvent) -> Boolean)?,
            cornerSize: CornerSize,
            content: @Composable () -> Unit,
        ) {
            content()
        }
    }

    @Test
    fun `actionItem exposes Checkbox and RadioButton semantics and keepMenuOpenOnClick keeps the menu open`() {
        var dismissRequests = 0
        var toggled by mutableStateOf(false)
        var plainRuns = 0
        val previousCustomRenderer = JewelFlags.useCustomPopupRenderer
        JewelFlags.useCustomPopupRenderer = true
        try {
            rule.setContent {
                IntUiTheme {
                    CompositionLocalProvider(LocalPopupRenderer provides InlinePopupRenderer()) {
                        PopupMenu(
                            onDismissRequest = {
                                dismissRequests++
                                true
                            },
                            horizontalAlignment = Alignment.Start,
                        ) {
                            actionItem(
                                selected = toggled,
                                role = MenuItemAccessibilityRole.Checkbox,
                                keepMenuOpenOnClick = true,
                                onClick = { toggled = !toggled },
                            ) {
                                Text("Soft wraps")
                            }
                            actionItem(selected = true, role = MenuItemAccessibilityRole.RadioButton, onClick = {}) {
                                Text("Sort by name")
                            }
                            actionItem(selected = false, onClick = { plainRuns++ }) { Text("Refresh") }
                        }
                    }
                }
            }
            rule.waitForIdle()

            rule
                .onNodeWithText("Soft wraps")
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox))
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.Off))
            rule
                .onNodeWithText("Sort by name")
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Selected, true))

            rule.onNodeWithText("Soft wraps").performClick()
            rule.waitForIdle()
            assertEquals(
                "[toggled, dismiss requests] after Checkbox keepMenuOpenOnClick item",
                listOf(true, 0),
                listOf(toggled, dismissRequests),
            )
            rule
                .onNodeWithText("Soft wraps")
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On))

            rule.onNodeWithText("Refresh").performClick()
            rule.waitForIdle()
            assertEquals(
                "[plain runs, dismiss requests] after plain item",
                listOf(1, 1),
                listOf(plainRuns, dismissRequests),
            )
        } finally {
            JewelFlags.useCustomPopupRenderer = previousCustomRenderer
        }
    }

    @Test
    fun `actionItem icon takes precedence over iconKey and reserves the icon gutter for icon-only menus`() {
        var iconKeyPathReads = 0
        val trackingIconKey =
            object : IconKey {
                override val iconClass: Class<*> = MenuActionItemTest::class.java

                override fun path(isNewUi: Boolean): String {
                    iconKeyPathReads++
                    return "unused.svg"
                }
            }
        val descriptor = iconDescriptor {}

        rule.setContent {
            IntUiTheme {
                CompositionLocalProvider(LocalMenuController provides FakeMenuController()) {
                    Column {
                        MenuContent {
                            actionItem(selected = false, iconKey = trackingIconKey, icon = descriptor, onClick = {}) {
                                Text("With descriptor")
                            }
                            actionItem(selected = false, onClick = {}) { Text("Aligned sibling") }
                        }
                        MenuContent { actionItem(selected = false, onClick = {}) { Text("No gutter") } }
                    }
                }
            }
        }
        rule.waitForIdle()

        assertEquals(
            "when both icon and iconKey are passed, icon must win without resolving iconKey",
            0,
            iconKeyPathReads,
        )
        val descriptorLabelLeft =
            rule.onNodeWithText("With descriptor", useUnmergedTree = true).getUnclippedBoundsInRoot().left
        val alignedSiblingLeft =
            rule.onNodeWithText("Aligned sibling", useUnmergedTree = true).getUnclippedBoundsInRoot().left
        val noGutterLeft = rule.onNodeWithText("No gutter", useUnmergedTree = true).getUnclippedBoundsInRoot().left
        assertEquals(
            "plain sibling in an icon-only menu must align with the icon item's label",
            descriptorLabelLeft,
            alignedSiblingLeft,
        )
        assertTrue(
            "icon-only menu must reserve the icon gutter ($alignedSiblingLeft > $noGutterLeft)",
            alignedSiblingLeft > noGutterLeft,
        )
    }

    @Test
    fun `two menu items with the same shortcut run the first enabled item in host menu scope`() {
        val pasteAction = ContextMenuItemOptionAction.PasteMenuItemOptionAction
        val ctrlVStroke = KeyStroke.getKeyStroke(AwtKeyEvent.VK_V, InputEvent.CTRL_DOWN_MASK)
        val customProvider =
            object : MenuItemShortcutProvider {
                override fun getShortcutKeyStroke(actionType: ContextMenuItemOptionAction): KeyStroke? =
                    if (actionType == pasteAction) ctrlVStroke else null
            }
        val shortcutHost = JewelShortcutHostState { InMemoryJewelKeymap("duplicate-menu-shortcuts") }
        val runs = mutableListOf<String>()
        var firstEnabled by mutableStateOf(true)
        val previousCustomRenderer = JewelFlags.useCustomPopupRenderer
        JewelFlags.useCustomPopupRenderer = true
        try {
            rule.setContent {
                IntUiTheme {
                    ProvideJewelShortcutHost(shortcutHost) {
                        CompositionLocalProvider(
                            LocalPopupRenderer provides InlinePopupRenderer(),
                            LocalMenuItemShortcutProvider provides customProvider,
                        ) {
                            PopupMenu(onDismissRequest = { true }, horizontalAlignment = Alignment.Start) {
                                selectableItemWithActionType(
                                    selected = false,
                                    enabled = firstEnabled,
                                    onClick = { runs.add("Paste") },
                                    actionType = pasteAction,
                                ) {
                                    Text("Paste")
                                }
                                selectableItemWithActionType(
                                    selected = false,
                                    onClick = { runs.add("Paste as plain text") },
                                    actionType = pasteAction,
                                ) {
                                    Text("Paste as plain text")
                                }
                            }
                        }
                    }
                }
            }
            rule.waitForIdle()

            val ctrlVEvent =
                AwtKeyEvent(
                        Panel(),
                        AwtKeyEvent.KEY_PRESSED,
                        0L,
                        InputEvent.CTRL_DOWN_MASK,
                        AwtKeyEvent.VK_V,
                        AwtKeyEvent.CHAR_UNDEFINED,
                    )
                    .toComposeKeyEvent()

            rule.runOnIdle { assertTrue(shortcutHost.onPreviewKeyEvent(ctrlVEvent)) }
            assertEquals("first enabled matching item must win", listOf("Paste"), runs)

            // Disabling the first item must allow the second enabled item with the same shortcut to run.
            rule.runOnIdle { firstEnabled = false }
            rule.waitForIdle()
            rule.runOnIdle { assertTrue(shortcutHost.onPreviewKeyEvent(ctrlVEvent)) }
            assertEquals(listOf("Paste", "Paste as plain text"), runs)
        } finally {
            JewelFlags.useCustomPopupRenderer = previousCustomRenderer
        }
    }
}
