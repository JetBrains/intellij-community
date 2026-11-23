// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.jewel.ui.component

import androidx.compose.foundation.ContextMenuState
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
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
import org.jetbrains.jewel.intui.standalone.menuShortcut.StandaloneShortcutProvider
import org.jetbrains.jewel.intui.standalone.theme.IntUiTheme
import org.jetbrains.jewel.ui.LocalMenuItemShortcutProvider
import org.jetbrains.jewel.ui.MenuItemShortcutProvider
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

// A fake MenuController that records interactions for assertions.
class FakeMenuController : MenuController {
    val registeredActions = mutableMapOf<KeyStroke, () -> Unit>()
    var clearCount = 0
        private set

    override val onDismissRequest: (InputMode) -> Boolean = { true }

    override fun onHoveredChange(hovered: Boolean) {
        // DO NOTHING
    }

    override fun closeAll(mode: InputMode, force: Boolean) {
        // DO NOTHING
    }

    override fun close(mode: InputMode): Boolean = true

    override fun isRootMenu(): Boolean = true

    override fun isSubmenu(): Boolean = false

    override fun submenuController(onDismissRequest: (InputMode) -> Boolean): MenuController = this

    override fun registerShortcutAction(keyStroke: KeyStroke, action: () -> Unit) {
        registeredActions[keyStroke] = action
    }

    override fun clearShortcutActions() {
        clearCount++
        registeredActions.clear()
    }

    override fun findAndExecuteShortcut(keyStroke: KeyStroke?): Boolean? = null
}

@OptIn(ExperimentalTestApi::class)
class MenuContentShortcutRegistrationTest {
    private lateinit var fakeMenuController: FakeMenuController

    private val copyAction = ContextMenuItemOptionAction.CopyMenuItemOptionAction
    private val pasteAction = ContextMenuItemOptionAction.PasteMenuItemOptionAction

    private val copyKeyStroke = StandaloneShortcutProvider.getShortcutKeyStroke(copyAction)!!
    private val pasteKeyStroke = StandaloneShortcutProvider.getShortcutKeyStroke(pasteAction)!!

    private var triggeredActionType: String? = null

    @BeforeEach
    fun setUp() {
        fakeMenuController = FakeMenuController()
        triggeredActionType = null
    }

    // Helper to create the content lambda for MenuContent
    private fun createMenuContentLambda(items: List<MenuSelectableItem>): MenuScope.() -> Unit = {
        items.forEach { item ->
            selectableItemWithActionType(
                selected = false,
                onClick = item.onClick,
                enabled = item.isEnabled,
                actionType = item.itemOptionAction,
                content = item.content,
            )
        }
    }

    @Test
    fun `reordering items should not mix up shortcut actions`() {
        runComposeUiTest {
            val itemsState =
                mutableStateOf(
                    listOf(
                        MenuSelectableItem(
                            itemOptionAction = copyAction,
                            onClick = { triggeredActionType = "COPY" },
                            isSelected = true,
                            isEnabled = true,
                            iconKey = null,
                            content = {},
                        ),
                        MenuSelectableItem(
                            itemOptionAction = pasteAction,
                            onClick = { triggeredActionType = "PASTE" },
                            isSelected = true,
                            isEnabled = true,
                            iconKey = null,
                            content = {},
                        ),
                    )
                )

            setContent {
                IntUiTheme {
                    CompositionLocalProvider(
                        LocalMenuController provides fakeMenuController,
                        LocalMenuItemShortcutProvider provides StandaloneShortcutProvider,
                    ) {
                        MenuContent(content = createMenuContentLambda(itemsState.value))
                    }
                }
            }

            itemsState.value = itemsState.value.reversed()
            waitForIdle()

            assertTrue(fakeMenuController.clearCount >= 1, "Clear should have been called when items reordered")
            assertEquals(2, fakeMenuController.registeredActions.size)

            fakeMenuController.registeredActions[copyKeyStroke]?.invoke()
            assertEquals("COPY", triggeredActionType, "Copy KeyStroke must still trigger the copy action")

            fakeMenuController.registeredActions[pasteKeyStroke]?.invoke()
            assertEquals("PASTE", triggeredActionType, "Paste KeyStroke must still trigger the paste action")
        }
    }

    @Test
    fun `initial items should register their shortcuts`() {
        runComposeUiTest {
            val initialItems =
                listOf(
                    MenuSelectableItem(
                        itemOptionAction = copyAction,
                        onClick = { triggeredActionType = "COPY" },
                        isSelected = true,
                        isEnabled = true,
                        iconKey = null,
                        content = {},
                    ),
                    MenuSelectableItem(
                        itemOptionAction = pasteAction,
                        onClick = { triggeredActionType = "PASTE" },
                        isSelected = true,
                        isEnabled = true,
                        iconKey = null,
                        content = {},
                    ),
                )

            setContent {
                IntUiTheme {
                    CompositionLocalProvider(
                        LocalMenuController provides fakeMenuController,
                        LocalMenuItemShortcutProvider provides StandaloneShortcutProvider,
                    ) {
                        MenuContent(content = createMenuContentLambda(initialItems))
                    }
                }
            }

            assertEquals(0, fakeMenuController.clearCount, "Clear should NOT be called on first composition")
            assertEquals(2, fakeMenuController.registeredActions.size)
            assertNotNull(fakeMenuController.registeredActions[copyKeyStroke])

            fakeMenuController.registeredActions[copyKeyStroke]?.invoke()
            assertEquals("COPY", triggeredActionType)
        }
    }

    @Test
    fun `disabled items should not have their shortcuts registered`() {
        runComposeUiTest {
            val items =
                listOf(
                    MenuSelectableItem(
                        itemOptionAction = copyAction,
                        onClick = {},
                        isSelected = true,
                        isEnabled = true,
                        iconKey = null,
                        content = {},
                    ),
                    MenuSelectableItem(
                        itemOptionAction = pasteAction,
                        onClick = {},
                        isEnabled = false, // This one is disabled
                        isSelected = true,
                        iconKey = null,
                        content = {},
                    ),
                )

            setContent {
                IntUiTheme {
                    CompositionLocalProvider(
                        LocalMenuController provides fakeMenuController,
                        LocalMenuItemShortcutProvider provides StandaloneShortcutProvider,
                    ) {
                        MenuContent(content = createMenuContentLambda(items))
                    }
                }
            }

            assertEquals(
                1,
                fakeMenuController.registeredActions.size,
                "Only enabled items should have shortcuts registered",
            )
            assertNotNull(
                fakeMenuController.registeredActions[copyKeyStroke],
                "Enabled item's shortcut should be present",
            )
            assertNull(
                fakeMenuController.registeredActions[pasteKeyStroke],
                "Disabled item's shortcut should be absent",
            )
        }
    }

    @Test
    fun `items without an actionType should not have shortcuts registered`() {
        runComposeUiTest {
            val items =
                listOf(
                    MenuSelectableItem(
                        itemOptionAction = copyAction,
                        onClick = {},
                        isSelected = true,
                        isEnabled = true,
                        iconKey = null,
                        content = {},
                    ),
                    MenuSelectableItem(
                        itemOptionAction = null, // No action type
                        onClick = {},
                        isSelected = true,
                        isEnabled = true,
                        iconKey = null,
                        content = {},
                    ),
                )

            setContent {
                IntUiTheme {
                    CompositionLocalProvider(
                        LocalMenuController provides fakeMenuController,
                        LocalMenuItemShortcutProvider provides StandaloneShortcutProvider,
                    ) {
                        MenuContent(content = createMenuContentLambda(items))
                    }
                }
            }

            assertEquals(
                1,
                fakeMenuController.registeredActions.size,
                "Only items with actionType should have shortcuts",
            )
            assertNotNull(fakeMenuController.registeredActions[copyKeyStroke])
            assertEquals(false, fakeMenuController.registeredActions.containsKey(pasteKeyStroke)) // Just to be explicit
        }
    }

    @Test
    fun `empty list of items should result in no registered shortcuts`() {
        runComposeUiTest {
            val itemsState =
                mutableStateOf(
                    listOf(
                        MenuSelectableItem(
                            itemOptionAction = copyAction,
                            onClick = {},
                            isSelected = true,
                            isEnabled = true,
                            iconKey = null,
                            content = {},
                        )
                    )
                )
            setContent {
                IntUiTheme {
                    CompositionLocalProvider(
                        LocalMenuController provides fakeMenuController,
                        LocalMenuItemShortcutProvider provides StandaloneShortcutProvider,
                    ) {
                        MenuContent(content = createMenuContentLambda(itemsState.value))
                    }
                }
            }
            assertEquals(1, fakeMenuController.registeredActions.size, "Should start with one registered shortcut")

            itemsState.value = emptyList()
            waitForIdle()

            assertTrue(fakeMenuController.clearCount == 1, "Clear should have been called when list became empty")
            assertTrue(
                fakeMenuController.registeredActions.isEmpty(),
                "No shortcuts should be registered for an empty list",
            )
        }
    }

    @Test
    fun `toggling an item's enabled state should re-register shortcuts`() {
        runComposeUiTest {
            val itemsState =
                mutableStateOf(
                    listOf(
                        MenuSelectableItem(
                            itemOptionAction = copyAction,
                            onClick = {},
                            isSelected = true,
                            isEnabled = true,
                            iconKey = null,
                            content = {},
                        )
                    )
                )
            setContent {
                IntUiTheme {
                    CompositionLocalProvider(
                        LocalMenuController provides fakeMenuController,
                        LocalMenuItemShortcutProvider provides StandaloneShortcutProvider,
                    ) {
                        MenuContent(content = createMenuContentLambda(itemsState.value))
                    }
                }
            }
            assertEquals(1, fakeMenuController.registeredActions.size, "Enabled item should be registered initially")

            itemsState.value =
                listOf(
                    MenuSelectableItem(
                        itemOptionAction = copyAction,
                        onClick = {},
                        isSelected = true,
                        isEnabled = false, // Toggled state
                        iconKey = null,
                        content = {},
                    )
                )
            waitForIdle()

            assertTrue(fakeMenuController.clearCount == 1, "Clear should be called again when item is disabled")
            assertTrue(fakeMenuController.registeredActions.isEmpty(), "Disabled item should not be registered")

            itemsState.value =
                listOf(
                    MenuSelectableItem(
                        itemOptionAction = copyAction,
                        onClick = {},
                        isSelected = true,
                        isEnabled = true, // Re-enabled state
                        iconKey = null,
                        content = {},
                    )
                )
            waitForIdle()

            assertTrue(fakeMenuController.clearCount == 2, "Clear should be called when item is re-enabled")
            assertEquals(1, fakeMenuController.registeredActions.size, "Re-enabled item should be registered again")
            assertNotNull(fakeMenuController.registeredActions[copyKeyStroke])
        }
    }

    @Test
    fun `changing the menu manager should re-register shortcuts`() {
        runComposeUiTest {
            val items =
                listOf(
                    MenuSelectableItem(
                        itemOptionAction = copyAction,
                        onClick = {},
                        isSelected = true,
                        isEnabled = true,
                        iconKey = null,
                        content = {},
                    )
                )
            val currentMenuController = mutableStateOf<MenuController>(fakeMenuController)

            setContent {
                IntUiTheme {
                    CompositionLocalProvider(
                        LocalMenuController provides currentMenuController.value,
                        LocalMenuItemShortcutProvider provides StandaloneShortcutProvider,
                    ) {
                        MenuContent(content = createMenuContentLambda(items))
                    }
                }
            }
            assertEquals(1, fakeMenuController.registeredActions.size, "Initial manager should have shortcuts")

            val newFakeMenuController = FakeMenuController()
            currentMenuController.value = newFakeMenuController
            waitForIdle()

            assertEquals(1, fakeMenuController.clearCount, "Old manager should be cleared on dispose")
            assertTrue(fakeMenuController.registeredActions.isEmpty(), "Old manager should have no actions")

            assertEquals(0, newFakeMenuController.clearCount, "New manager should not clear on its first composition")
            assertEquals(
                1,
                newFakeMenuController.registeredActions.size,
                "New manager should have the shortcut registered",
            )
            assertNotNull(newFakeMenuController.registeredActions[copyKeyStroke])
        }
    }

    @Test
    fun `updating parent menu items while a submenu is open keeps the submenu shortcut scope on top`() {
        runComposeUiTest {
            val shortcutHost = JewelShortcutHostState { InMemoryJewelKeymap("menu-scope-order") }
            var parentPasteEnabled by mutableStateOf(true)
            var submenuOpen by mutableStateOf(false)
            var parentCopyRuns = 0
            var submenuCopyRuns = 0

            setContent {
                IntUiTheme {
                    ProvideJewelShortcutHost(shortcutHost) {
                        CompositionLocalProvider(
                            LocalMenuController provides fakeMenuController,
                            LocalMenuItemShortcutProvider provides StandaloneShortcutProvider,
                        ) {
                            MenuContent(
                                content =
                                    createMenuContentLambda(
                                        listOf(
                                            MenuSelectableItem(
                                                itemOptionAction = copyAction,
                                                onClick = { parentCopyRuns++ },
                                                isSelected = false,
                                                isEnabled = true,
                                                iconKey = null,
                                                content = {},
                                            ),
                                            MenuSelectableItem(
                                                itemOptionAction = pasteAction,
                                                onClick = {},
                                                isSelected = false,
                                                isEnabled = parentPasteEnabled,
                                                iconKey = null,
                                                content = {},
                                            ),
                                        )
                                    )
                            )
                            if (submenuOpen) {
                                MenuContent(
                                    content =
                                        createMenuContentLambda(
                                            listOf(
                                                MenuSelectableItem(
                                                    itemOptionAction = copyAction,
                                                    onClick = { submenuCopyRuns++ },
                                                    isSelected = false,
                                                    isEnabled = true,
                                                    iconKey = null,
                                                    content = {},
                                                )
                                            )
                                        )
                                )
                            }
                        }
                    }
                }
            }

            // Open submenu so its MenuShortcutScope sits on top of the parent's scope, then mutate a parent item.
            submenuOpen = true
            waitForIdle()
            parentPasteEnabled = false
            waitForIdle()

            val copyEvent =
                AwtKeyEvent(
                        Panel(),
                        AwtKeyEvent.KEY_PRESSED,
                        0L,
                        copyKeyStroke.modifiers,
                        copyKeyStroke.keyCode,
                        AwtKeyEvent.CHAR_UNDEFINED,
                    )
                    .toComposeKeyEvent()
            runOnIdle { assertTrue(shortcutHost.onPreviewKeyEvent(copyEvent)) }

            assertEquals(1, submenuCopyRuns, "submenu shortcut must still win after parent menu items update")
            assertEquals(0, parentCopyRuns, "parent menu scope must not jump ahead of open submenu")
        }
    }

    private class CapturingPopupRenderer : PopupRenderer {
        var capturedOnKeyEvent: ((KeyEvent) -> Boolean)? = null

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
            capturedOnKeyEvent = onKeyEvent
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
            capturedOnKeyEvent = onKeyEvent
            content()
        }
    }

    @Test
    fun `unrepresentable release and AltGraph menu shortcuts remain reachable via ContextMenu fallback with a host`() {
        runComposeUiTest {
            val releaseStroke = KeyStroke.getKeyStroke(AwtKeyEvent.VK_C, 0, true)
            val altGraphStroke = KeyStroke.getKeyStroke(AwtKeyEvent.VK_V, InputEvent.ALT_GRAPH_DOWN_MASK)
            val customProvider =
                object : MenuItemShortcutProvider {
                    override fun getShortcutKeyStroke(actionType: ContextMenuItemOptionAction): KeyStroke? =
                        when (actionType) {
                            ContextMenuItemOptionAction.CopyMenuItemOptionAction -> releaseStroke
                            ContextMenuItemOptionAction.PasteMenuItemOptionAction -> altGraphStroke
                            else -> null
                        }
                }
            val shortcutHost = JewelShortcutHostState { InMemoryJewelKeymap("fallback") }
            var copyRuns = 0
            var pasteRuns = 0
            val capturingRenderer = CapturingPopupRenderer()

            val previousCustomRenderer = JewelFlags.useCustomPopupRenderer
            JewelFlags.useCustomPopupRenderer = true
            try {
                setContent {
                    IntUiTheme {
                        ProvideJewelShortcutHost(shortcutHost) {
                            CompositionLocalProvider(
                                LocalPopupRenderer provides capturingRenderer,
                                LocalMenuItemShortcutProvider provides customProvider,
                            ) {
                                val menuState = remember {
                                    ContextMenuState().apply { status = ContextMenuState.Status.Open(Rect.Zero) }
                                }
                                ContextMenuRepresentation.Representation(menuState) {
                                    listOf(
                                        ContextMenuItemOption(
                                            label = "Copy",
                                            action = { copyRuns++ },
                                            actionType = copyAction,
                                        ),
                                        ContextMenuItemOption(
                                            label = "Paste",
                                            action = { pasteRuns++ },
                                            actionType = pasteAction,
                                        ),
                                    )
                                }
                            }
                        }
                    }
                }
                waitForIdle()

                val onKeyEvent =
                    checkNotNull(capturingRenderer.capturedOnKeyEvent) { "ContextMenu must install onKeyEvent handler" }
                val releaseEvent =
                    AwtKeyEvent(Panel(), AwtKeyEvent.KEY_RELEASED, 0L, 0, AwtKeyEvent.VK_C, AwtKeyEvent.CHAR_UNDEFINED)
                        .toComposeKeyEvent()
                val altGraphEvent =
                    AwtKeyEvent(
                            Panel(),
                            AwtKeyEvent.KEY_PRESSED,
                            0L,
                            InputEvent.ALT_GRAPH_DOWN_MASK,
                            AwtKeyEvent.VK_V,
                            AwtKeyEvent.CHAR_UNDEFINED,
                        )
                        .toComposeKeyEvent()
                assertTrue(
                    onKeyEvent(releaseEvent),
                    "ContextMenu onKeyEvent must execute release-only fallback shortcut",
                )
                assertTrue(onKeyEvent(altGraphEvent), "ContextMenu onKeyEvent must execute AltGraph fallback shortcut")
                assertEquals(1, copyRuns, "release-only menu shortcut must remain reachable via ContextMenu fallback")
                assertEquals(1, pasteRuns, "AltGraph menu shortcut must remain reachable via ContextMenu fallback")
            } finally {
                JewelFlags.useCustomPopupRenderer = previousCustomRenderer
            }
        }
    }

    @Test
    fun `unrepresentable release-only menu shortcut remains reachable in PopupMenu with a host`() {
        runComposeUiTest {
            val releaseStroke = KeyStroke.getKeyStroke(AwtKeyEvent.VK_C, 0, true)
            val customProvider =
                object : MenuItemShortcutProvider {
                    override fun getShortcutKeyStroke(actionType: ContextMenuItemOptionAction): KeyStroke? =
                        if (actionType == ContextMenuItemOptionAction.CopyMenuItemOptionAction) releaseStroke else null
                }
            val shortcutHost = JewelShortcutHostState { InMemoryJewelKeymap("popup-menu-fallback") }
            var copyRuns = 0
            val capturingRenderer = CapturingPopupRenderer()

            val previousCustomRenderer = JewelFlags.useCustomPopupRenderer
            JewelFlags.useCustomPopupRenderer = true
            try {
                setContent {
                    IntUiTheme {
                        ProvideJewelShortcutHost(shortcutHost) {
                            CompositionLocalProvider(
                                LocalPopupRenderer provides capturingRenderer,
                                LocalMenuItemShortcutProvider provides customProvider,
                            ) {
                                PopupMenu(
                                    onDismissRequest = { true },
                                    horizontalAlignment = androidx.compose.ui.Alignment.Start,
                                ) {
                                    selectableItemWithActionType(
                                        selected = false,
                                        onClick = { copyRuns++ },
                                        actionType = copyAction,
                                    ) {
                                        Text("Copy")
                                    }
                                }
                            }
                        }
                    }
                }
                waitForIdle()

                val onKeyEvent =
                    checkNotNull(capturingRenderer.capturedOnKeyEvent) { "PopupMenu must install onKeyEvent handler" }
                val releaseEvent =
                    AwtKeyEvent(Panel(), AwtKeyEvent.KEY_RELEASED, 0L, 0, AwtKeyEvent.VK_C, AwtKeyEvent.CHAR_UNDEFINED)
                        .toComposeKeyEvent()
                assertTrue(onKeyEvent(releaseEvent), "PopupMenu onKeyEvent must execute release-only fallback shortcut")
                assertEquals(1, copyRuns, "release-only menu shortcut must run in PopupMenu")
            } finally {
                JewelFlags.useCustomPopupRenderer = previousCustomRenderer
            }
        }
    }

    @Test
    fun `a non-focusable PopupMenu does not open a host menu scope or steal item shortcuts`() {
        runComposeUiTest {
            val ctrlVStroke = KeyStroke.getKeyStroke(AwtKeyEvent.VK_V, InputEvent.CTRL_DOWN_MASK)
            val customProvider =
                object : MenuItemShortcutProvider {
                    override fun getShortcutKeyStroke(actionType: ContextMenuItemOptionAction): KeyStroke? =
                        if (actionType == ContextMenuItemOptionAction.PasteMenuItemOptionAction) ctrlVStroke else null
                }
            val shortcutHost = JewelShortcutHostState { InMemoryJewelKeymap("non-focusable-menu") }
            var focusable by mutableStateOf(false)
            var pasteRuns = 0

            setContent {
                IntUiTheme {
                    ProvideJewelShortcutHost(shortcutHost) {
                        CompositionLocalProvider(LocalMenuItemShortcutProvider provides customProvider) {
                            PopupMenu(
                                onDismissRequest = { true },
                                horizontalAlignment = androidx.compose.ui.Alignment.Start,
                                popupProperties = PopupProperties(focusable = focusable),
                            ) {
                                selectableItemWithActionType(
                                    selected = false,
                                    onClick = { pasteRuns++ },
                                    actionType = pasteAction,
                                ) {
                                    Text("Paste")
                                }
                            }
                        }
                    }
                }
            }
            waitForIdle()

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

            runOnIdle {
                assertFalse(
                    shortcutHost.claimsKeyDown(ctrlVEvent),
                    "non-focusable PopupMenu must not veto host dispatch via claimsKeyDown",
                )
                assertFalse(
                    shortcutHost.onPreviewKeyEvent(ctrlVEvent),
                    "non-focusable PopupMenu must not consume item shortcuts via onPreviewKeyEvent",
                )
            }
            assertEquals(0, pasteRuns, "non-focusable PopupMenu must not run Paste")

            runOnIdle { focusable = true }
            waitForIdle()

            runOnIdle {
                assertTrue(
                    shortcutHost.claimsKeyDown(ctrlVEvent),
                    "focusable PopupMenu must register its item shortcuts in the host menu scope",
                )
                assertTrue(shortcutHost.onPreviewKeyEvent(ctrlVEvent))
            }
            assertEquals(1, pasteRuns, "focusable PopupMenu must run Paste once")
        }
    }
}
