// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.jewel.ui.component

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import javax.swing.KeyStroke
import org.jetbrains.jewel.intui.standalone.menuShortcut.StandaloneShortcutProvider
import org.jetbrains.jewel.intui.standalone.theme.IntUiTheme
import org.jetbrains.jewel.ui.LocalMenuItemShortcutProvider
import org.junit.jupiter.api.Assertions.assertEquals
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
}
