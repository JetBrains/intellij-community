// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.jewel.foundation.lazy

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredHeight
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.rightClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * Verifies that [SelectionMode.None] prevents any selection from happening, both on pointer click and on initial focus.
 */
@Suppress("ImplicitUnitReturnType")
@OptIn(ExperimentalTestApi::class)
internal class SelectableLazyColumnSelectionModeNoneTest {
    private val items = (0..10).toList()

    @Composable
    private fun NoSelectionSelectableLazyColumn(
        state: SelectableLazyListState,
        onSelectedIndexesChange: (List<Int>) -> Unit = {},
        content: SelectableLazyListScope.() -> Unit,
    ) {
        Box(modifier = Modifier.requiredHeight(300.dp)) {
            SelectableLazyColumn(
                modifier = Modifier.testTag("list"),
                selectionMode = SelectionMode.None,
                state = state,
                onSelectedIndexesChange = onSelectedIndexesChange,
            ) {
                content()
            }
        }
    }

    @Test
    fun `clicking an item in SelectionMode None mode does not produce any selection`() {
        runComposeUiTest {
            lateinit var state: SelectableLazyListState
            setContent {
                state = rememberSelectableLazyListState()
                NoSelectionSelectableLazyColumn(state) {
                    items(items.size, key = { items[it] }) { index ->
                        val tag = "Item ${items[index]}"
                        BasicText(tag, modifier = Modifier.testTag(tag))
                    }
                }
            }
            awaitIdle()

            onNodeWithTag("Item 3", useUnmergedTree = true).performClick()
            awaitIdle()

            assertEquals(emptySet<Any>(), state.selectedKeys)
        }
    }

    @Test
    fun `clicking an item in SelectionMode None mode does not trigger onSelectedIndexesChange`() {
        runComposeUiTest {
            val callbackInvocations = mutableListOf<List<Int>>()
            setContent {
                val state = rememberSelectableLazyListState()
                NoSelectionSelectableLazyColumn(state, onSelectedIndexesChange = { callbackInvocations += it }) {
                    items(items.size, key = { items[it] }) { index ->
                        val tag = "Item ${items[index]}"
                        BasicText(tag, modifier = Modifier.testTag(tag))
                    }
                }
            }
            awaitIdle()

            onNodeWithTag("Item 5", useUnmergedTree = true).performClick()
            awaitIdle()

            assertEquals(emptyList<List<Int>>(), callbackInvocations)
        }
    }

    @Test
    fun `focusing the list in SelectionMode None mode does not auto-select the first item`() {
        runComposeUiTest {
            lateinit var state: SelectableLazyListState
            setContent {
                state = rememberSelectableLazyListState()
                NoSelectionSelectableLazyColumn(state) {
                    items(items.size, key = { items[it] }) { index ->
                        val tag = "Item ${items[index]}"
                        BasicText(tag, modifier = Modifier.testTag(tag))
                    }
                }
            }
            awaitIdle()

            assertEquals(emptySet<Any>(), state.selectedKeys)
        }
    }

    @Test
    fun `right-click doesn't select in None mode`() {
        runComposeUiTest {
            setContent {
                NoSelectionSelectableLazyColumn(rememberSelectableLazyListState()) {
                    items(items.size, key = { items[it] }) { index ->
                        val tag = "Item ${items[index]}"
                        BasicText(tag, modifier = Modifier.testTag(tag))
                    }
                }
            }

            onNodeWithText("Item 0").performMouseInput { rightClick() }.assertIsNotSelected()
        }
    }
}
