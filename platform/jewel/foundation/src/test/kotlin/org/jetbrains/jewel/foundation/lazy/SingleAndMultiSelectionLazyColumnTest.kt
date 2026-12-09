// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.jewel.foundation.lazy

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredHeight
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performMultiModalInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.rightClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.unit.dp
import org.jetbrains.jewel.foundation.lazy.tree.DefaultSelectableLazyColumnKeyActions
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@Suppress("ImplicitUnitReturnType")
@OptIn(ExperimentalTestApi::class)
internal class SingleAndMultiSelectionLazyColumnTest {
    private val items = listOf("A", "B", "C", "D")

    @Test
    fun `SingleSelectionLazyColumn keeps one selected key and emits single index`() {
        runComposeUiTest {
            lateinit var state: SingleSelectionLazyListState
            val callbackInvocations = mutableListOf<List<Int>>()

            setContent {
                state = rememberSingleSelectionLazyListState(initialSelectedKey = "A")
                Box(modifier = Modifier.requiredHeight(300.dp)) {
                    SingleSelectionLazyColumn(
                        modifier = Modifier.testTag("list"),
                        state = state,
                        onSelectedIndexesChange = { callbackInvocations += it },
                    ) {
                        items(items.size, key = { items[it] }) { index ->
                            BasicText(items[index], modifier = Modifier.testTag(items[index]))
                        }
                    }
                }
            }

            awaitIdle()
            assertEquals(setOf("A"), state.selectedKeys)
            assertTrue(callbackInvocations.isEmpty())

            onNodeWithTag("C", useUnmergedTree = true).performClick()
            awaitIdle()
            assertEquals(setOf("C"), state.selectedKeys)
            assertEquals(listOf(listOf(2)), callbackInvocations)

            onNodeWithTag("B", useUnmergedTree = true).performClick()
            awaitIdle()
            assertEquals(setOf("B"), state.selectedKeys)
            assertEquals(listOf(listOf(2), listOf(1)), callbackInvocations)
        }
    }

    @Test
    fun `MultiSelectionLazyColumn extends selection with shift arrow and emits updated indices`() {
        runComposeUiTest {
            lateinit var state: MultiSelectionLazyListState
            val callbackInvocations = mutableListOf<List<Int>>()

            setContent {
                state = rememberMultiSelectionLazyListState()
                Box(modifier = Modifier.requiredHeight(300.dp)) {
                    MultiSelectionLazyColumn(
                        modifier = Modifier.testTag("list"),
                        state = state,
                        onSelectedIndexesChange = { callbackInvocations += it },
                    ) {
                        items(items.size, key = { items[it] }) { index ->
                            BasicText(items[index], modifier = Modifier.testTag(items[index]))
                        }
                    }
                }
            }

            awaitIdle()
            assertTrue(callbackInvocations.isEmpty())

            onNodeWithTag("B", useUnmergedTree = true).performClick()
            awaitIdle()
            assertEquals(setOf("B"), state.selectedKeys)
            assertEquals(listOf(listOf(1)), callbackInvocations)

            onNodeWithTag("list").performKeyInput { withKeyDown(Key.ShiftLeft) { pressKey(Key.DirectionDown) } }
            awaitIdle()

            assertEquals(setOf("B", "C"), state.selectedKeys)
            assertEquals(listOf(listOf(1), listOf(1, 2)), callbackInvocations)
        }
    }

    @Test
    fun `MultiSelectionLazyColumn keeps non-contiguous picks and adds next item on shift down`() {
        runComposeUiTest {
            val localItems = listOf("1", "2", "3", "4", "5")
            lateinit var state: MultiSelectionLazyListState
            val callbackInvocations = mutableListOf<List<Int>>()

            setContent {
                state = rememberMultiSelectionLazyListState()
                Box(modifier = Modifier.requiredHeight(300.dp)) {
                    MultiSelectionLazyColumn(
                        modifier = Modifier.testTag("list"),
                        state = state,
                        onSelectedIndexesChange = { callbackInvocations += it },
                    ) {
                        items(localItems.size, key = { localItems[it] }) { index ->
                            BasicText(localItems[index], modifier = Modifier.testTag(localItems[index]))
                        }
                    }
                }
            }

            awaitIdle()
            // Ensure the list has keyboard focus before sending key events.
            onNodeWithTag("3", useUnmergedTree = true).performClick()
            awaitIdle()
            runOnIdle {
                state.selectedKeys = setOf("1", "3")
                state.lastActiveItemIndex = 2
            }
            awaitIdle()
            callbackInvocations.clear()

            onNodeWithTag("list").performKeyInput { withKeyDown(Key.ShiftLeft) { pressKey(Key.DirectionDown) } }
            awaitIdle()

            assertEquals(setOf("1", "3", "4"), state.selectedKeys)
            assertEquals(listOf(listOf(0, 2, 3)), callbackInvocations)
        }
    }

    @Test
    fun `MultiSelectionLazyColumn cmd right-click on unselected row replaces selection`() {
        runComposeUiTest {
            setContent { MultiSelectionColumnTest() }

            onNodeWithText("item 1").performMouseInput { click() }.assertIsSelected()

            onNodeWithText("item 3").performMultiModalInput {
                key { keyDown(Key.MetaLeft) }
                mouse { rightClick() }
                key { keyUp(Key.MetaLeft) }
            }

            onNodeWithText("item 1").assertIsNotSelected()
            onNodeWithText("item 3").assertIsSelected()
        }
    }

    @Test
    fun `MultiSelectionLazyColumn cmd right-click on a selected row keeps the multi-selection`() {
        runComposeUiTest {
            setContent { MultiSelectionColumnTest() }

            onNodeWithText("item 1").performMouseInput { click() }

            this@runComposeUiTest.onNodeWithText("item 2") // adds item 2 to the selection
                .performMultiModalInput {
                    key { keyDown(Key.MetaLeft) }
                    mouse { click() }
                    key { keyUp(Key.MetaLeft) }
                }

            this@runComposeUiTest.onNodeWithText("item 2") // cmd + right click item 2
                .performMultiModalInput {
                    key { keyDown(Key.MetaLeft) }
                    mouse { rightClick() }
                    key { keyUp(Key.MetaLeft) }
                }

            onNodeWithText("item 1").assertIsSelected()
            onNodeWithText("item 2").assertIsSelected()
        }
    }

    @Test
    fun `MultiSelectionLazyColumn shift right-click on another item should not select a range of items`() {
        runComposeUiTest {
            setContent { MultiSelectionColumnTest() }

            onNodeWithText("item 1").performMouseInput { click() }

            onNodeWithText("item 3").performMultiModalInput {
                key { keyDown(Key.ShiftLeft) }
                mouse { rightClick() }
                key { keyUp(Key.ShiftLeft) }
            }

            onNodeWithText("item 1").assertIsNotSelected()
            onNodeWithText("item 2").assertIsNotSelected()
            onNodeWithText("item 3").assertIsSelected()
        }
    }

    @Test
    fun `MultiSelectionLazyColumn right-click on selected item should keep it selected`() {
        runComposeUiTest {
            setContent { MultiSelectionColumnTest() }

            onNodeWithText("item 1").performMouseInput { click() }

            this@runComposeUiTest.onNodeWithText("item 2") // adds item 2 to the selection
                .performMultiModalInput {
                    key { keyDown(Key.MetaLeft) }
                    mouse { click() }
                    key { keyUp(Key.MetaLeft) }
                }

            onNodeWithText("item 1").performMouseInput { rightClick() }

            onNodeWithText("item 1").assertIsSelected()
            onNodeWithText("item 2").assertIsSelected()
        }
    }

    @Test
    fun `MultiSelectionLazyColumn right-clicking an unselected item makes it selected`() {
        runComposeUiTest {
            setContent { MultiSelectionColumnTest() }

            onNodeWithText("item 1").performMouseInput { click() }

            onNodeWithText("item 3").performMouseInput { rightClick() }

            onNodeWithText("item 1").assertIsNotSelected()
            onNodeWithText("item 3").assertIsSelected()
        }
    }

    @Test
    fun `MultiSelectionLazyColumn cmd left-click unselected item should add item to selection`() {
        runComposeUiTest {
            setContent { MultiSelectionColumnTest() }

            onNodeWithText("item 1").performMouseInput { click() }

            onNodeWithText("item 3").performMultiModalInput {
                key { keyDown(Key.MetaLeft) }
                mouse { click() }
                key { keyUp(Key.MetaLeft) }
            }

            onNodeWithText("item 1").assertIsSelected()
            onNodeWithText("item 3").assertIsSelected()
        }
    }

    @Composable
    private fun MultiSelectionColumnTest() {
        val localItems = listOf("item 1", "item 2", "item 3", "item 4", "item 5")
        val state: MultiSelectionLazyListState = rememberMultiSelectionLazyListState()

        Box(modifier = Modifier.requiredHeight(300.dp)) {
            MultiSelectionLazyColumn(
                modifier = Modifier.testTag("list"),
                state = state,
                keyActions = DefaultSelectableLazyColumnKeyActions(DefaultMacOsSelectableColumnKeybindings),
            ) {
                items(localItems.size, key = { localItems[it] }) { index ->
                    BasicText(localItems[index], modifier = Modifier.testTag(localItems[index]))
                }
            }
        }
    }
}
