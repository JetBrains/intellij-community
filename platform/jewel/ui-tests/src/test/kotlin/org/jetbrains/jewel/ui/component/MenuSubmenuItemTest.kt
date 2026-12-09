package org.jetbrains.jewel.ui.component

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import org.jetbrains.jewel.foundation.JewelFlags
import org.jetbrains.jewel.intui.standalone.theme.IntUiTheme
import org.jetbrains.jewel.ui.component.interactions.performKeyPress
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@OptIn(ExperimentalTestApi::class)
class MenuSubmenuItemTest {
    @Test
    fun `clicking submenu item opens submenu`() {
        runComposeUiTest {
            val selected = mutableStateOf(false)

            setContent {
                IntUiTheme {
                    CompositionLocalProvider(LocalMenuController provides FakeMenuController()) {
                        MenuSubmenuItem(
                            showIcon = false,
                            selected = selected.value,
                            onSelectedChange = { selected.value = it },
                            submenu = { selectableItem(false, onClick = {}) { Text("Submenu") } },
                            content = { Text("Parent") },
                        )
                    }
                }
            }

            // submenu not yet visible
            onNode(hasText("Submenu").and(hasAnyAncestor(isPopup()))).assertDoesNotExist()

            onNodeWithText("Parent").performClick()
            waitForIdle()

            onNode(hasText("Submenu").and(hasAnyAncestor(isPopup()))).assertIsDisplayed()
        }
    }

    @Test
    fun `disabling while submenu is open closes the submenu`() {
        runComposeUiTest {
            val enabled = mutableStateOf(true)
            val selected = mutableStateOf(false)

            setContent {
                IntUiTheme {
                    CompositionLocalProvider(LocalMenuController provides FakeMenuController()) {
                        MenuSubmenuItem(
                            showIcon = false,
                            selected = selected.value,
                            onSelectedChange = { selected.value = it },
                            enabled = enabled.value,
                            submenu = { selectableItem(false, onClick = {}) { Text("Submenu") } },
                            content = { Text("Parent") },
                        )
                    }
                }
            }

            onNodeWithText("Parent").performClick()
            waitForIdle()
            onNode(hasText("Submenu").and(hasAnyAncestor(isPopup()))).assertIsDisplayed()

            enabled.value = false
            waitForIdle()

            onNode(hasText("Submenu").and(hasAnyAncestor(isPopup()))).assertDoesNotExist()
        }
    }

    @Test
    fun `disabled items cannot be opened`() {
        runComposeUiTest {
            setContent {
                IntUiTheme {
                    CompositionLocalProvider(LocalMenuController provides FakeMenuController()) {
                        MenuSubmenuItem(
                            showIcon = false,
                            selected = false,
                            onSelectedChange = {},
                            enabled = false,
                            submenu = { selectableItem(selected = false, onClick = {}) { Text("Submenu") } },
                            content = { Text("Parent") },
                        )
                    }
                }
            }

            onNodeWithText("Parent").performClick()
            waitForIdle()

            onNode(hasText("Submenu").and(hasAnyAncestor(isPopup()))).assertDoesNotExist()
        }
    }

    @Test
    fun `right arrow opens submenu`() {
        runComposeUiTest {
            val selected = mutableStateOf(false)

            setContent {
                IntUiTheme {
                    CompositionLocalProvider(LocalMenuController provides FakeMenuController()) {
                        MenuSubmenuItem(
                            showIcon = false,
                            selected = selected.value,
                            onSelectedChange = { selected.value = it },
                            submenu = { selectableItem(selected = false, onClick = {}) { Text("Submenu") } },
                            content = { Text("Parent") },
                        )
                    }
                }
            }

            onNodeWithText("Parent").performSemanticsAction(SemanticsActions.RequestFocus)
            waitForIdle()

            onNodeWithText("Parent").performKeyPress(Key.DirectionRight)
            waitForIdle()

            onNode(hasText("Submenu").and(hasAnyAncestor(isPopup()))).assertIsDisplayed()
        }
    }

    @Test
    fun `clicking hovered submenu item in PopupMenu keeps submenu open`() {
        runComposeUiTest {
            setContent {
                IntUiTheme {
                    PopupMenu(onDismissRequest = { true }, horizontalAlignment = Alignment.Start) {
                        submenu(submenu = { selectableItem(selected = false, onClick = {}) { Text("Submenu") } }) {
                            Text("Parent")
                        }
                    }
                }
            }

            onNodeWithText("Parent").performMouseInput { moveTo(center) }
            waitForIdle()
            onNode(hasText("Submenu").and(hasAnyAncestor(isPopup()))).assertIsDisplayed()

            onNodeWithText("Parent").performClick()
            waitForIdle()
            onNode(hasText("Submenu").and(hasAnyAncestor(isPopup()))).assertIsDisplayed()
        }
    }

    @Test
    fun `nested submenus align vertically and sit flush horizontally with parent menu`() {
        runComposeUiTest {
            val previousFlag = JewelFlags.useCustomPopupRenderer
            JewelFlags.useCustomPopupRenderer = false
            try {
                setContent {
                    IntUiTheme {
                        Box(modifier = Modifier.size(600.dp, 300.dp)) {
                            PopupMenu(
                                onDismissRequest = { true },
                                horizontalAlignment = Alignment.Start,
                                modifier = Modifier.testTag("rootMenu"),
                            ) {
                                submenu(
                                    submenu = {
                                        submenu(
                                            submenu = {
                                                selectableItem(selected = false, onClick = {}) { Text("Leaf 1") }
                                            }
                                        ) {
                                            Text("Level 2")
                                        }
                                        selectableItem(selected = false, onClick = {}) { Text("Other 2") }
                                    }
                                ) {
                                    Text("Level 1")
                                }
                                selectableItem(selected = false, onClick = {}) { Text("Other 1") }
                            }
                        }
                    }
                }

                waitForIdle()
                onNodeWithText("Level 1").performClick()
                waitForIdle()
                onNodeWithText("Level 2").performClick()
                waitForIdle()
                onNode(hasText("Leaf 1").and(hasAnyAncestor(isPopup()))).assertIsDisplayed()

                val rootMenu = onNodeWithTag("rootMenu").fetchSemanticsNode().boundsInWindow
                val level1Row = onNodeWithText("Level 1").fetchSemanticsNode().boundsInWindow
                val level2Row = onNodeWithText("Level 2").fetchSemanticsNode().boundsInWindow
                val leaf1Row = onNodeWithText("Leaf 1").fetchSemanticsNode().boundsInWindow

                val horizontalPaddingPx = with(density) { 2.dp.toPx() }
                val verticalPaddingPx = with(density) { 7.dp.toPx() }
                assertEquals(horizontalPaddingPx, level1Row.left - rootMenu.left, 0.5f)
                assertEquals(horizontalPaddingPx, rootMenu.right - level1Row.right, 0.5f)
                assertEquals(verticalPaddingPx, level1Row.top - rootMenu.top, 0.5f)

                val submenu1Left = level2Row.left - horizontalPaddingPx
                assertEquals(level1Row.top, level2Row.top, 0.5f)
                assertEquals(rootMenu.right, submenu1Left, 0.5f)

                val submenu1Right = level2Row.right + horizontalPaddingPx
                val submenu2Left = leaf1Row.left - horizontalPaddingPx
                assertEquals(level2Row.top, leaf1Row.top, 0.5f)
                assertEquals(submenu1Right, submenu2Left, 0.5f)
            } finally {
                JewelFlags.useCustomPopupRenderer = previousFlag
            }
        }
    }
}
