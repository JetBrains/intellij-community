// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.jewel.foundation.lazy

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@Suppress("ImplicitUnitReturnType")
@OptIn(ExperimentalTestApi::class)
internal class SingleAndMultiSelectionLazyListStateTest {
    @Test
    fun `SingleSelectionLazyListState starts empty when no initial key is provided`() {
        val state = SingleSelectionLazyListState(lazyListState = LazyListState())

        assertEquals(SelectionMode.Single, state.selectionMode)
        assertEquals(emptySet<Any>(), state.selectedKeys)
    }

    @Test
    fun `SingleSelectionLazyListState keeps only first key when assigning multiple keys`() {
        val state = SingleSelectionLazyListState(lazyListState = LazyListState())

        state.selectedKeys = linkedSetOf("A", "B", "C")

        assertEquals(setOf("A"), state.selectedKeys)
    }

    @Test
    fun `SingleSelectionLazyListState can be cleared`() {
        val state = SingleSelectionLazyListState(lazyListState = LazyListState(), initialSelectedKey = "A")

        state.selectedKeys = emptySet()

        assertEquals(emptySet<Any>(), state.selectedKeys)
    }

    @Test
    fun `MultiSelectionLazyListState preserves all selected keys`() {
        val state = MultiSelectionLazyListState(lazyListState = LazyListState(), initialSelectedKeys = setOf("A", "C"))

        assertEquals(SelectionMode.Multiple, state.selectionMode)
        assertEquals(setOf("A", "C"), state.selectedKeys)
    }

    @Test
    fun `MultiSelectionLazyListState updates and clears selected keys`() {
        val state = MultiSelectionLazyListState(lazyListState = LazyListState())

        state.selectedKeys = linkedSetOf("A", "B")
        assertEquals(setOf("A", "B"), state.selectedKeys)

        state.selectedKeys = emptySet()
        assertEquals(emptySet<Any>(), state.selectedKeys)
    }

    @Test
    fun `rememberSingleSelectionLazyListState applies initial key only once`() {
        runComposeUiTest {
            var initialSelectedKey: Any? by mutableStateOf("A")
            lateinit var state: SingleSelectionLazyListState

            setContent { state = rememberSingleSelectionLazyListState(initialSelectedKey = initialSelectedKey) }
            waitForIdle()
            assertEquals(setOf("A"), state.selectedKeys)

            runOnIdle { initialSelectedKey = "B" }
            waitForIdle()

            assertEquals(setOf("A"), state.selectedKeys)
        }
    }

    @Test
    fun `rememberMultiSelectionLazyListState applies initial keys only once`() {
        runComposeUiTest {
            var initialSelectedKeys by mutableStateOf(listOf("A"))
            lateinit var state: MultiSelectionLazyListState

            setContent {
                state = rememberMultiSelectionLazyListState(initialSelectedKeys = initialSelectedKeys.toSet())
            }
            waitForIdle()
            assertEquals(setOf("A"), state.selectedKeys)

            runOnIdle { initialSelectedKeys = listOf("B", "C") }
            waitForIdle()

            assertEquals(setOf("A"), state.selectedKeys)
        }
    }

    @Test
    fun `rememberSelectableLazyListState with SelectionMode Single keeps only first initial key`() {
        runComposeUiTest {
            lateinit var state: SelectableLazyListState

            setContent {
                state =
                    rememberSelectableLazyListState(
                        selectionMode = SelectionMode.Single,
                        initialSelectedKeys = listOf("A", "B", "C"),
                    )
            }
            waitForIdle()

            assertEquals(setOf("A"), state.selectedKeys)
        }
    }

    @Test
    fun `rememberSelectableLazyListState with SelectionMode None drops all initial keys`() {
        runComposeUiTest {
            lateinit var state: SelectableLazyListState

            setContent {
                state =
                    rememberSelectableLazyListState(
                        selectionMode = SelectionMode.None,
                        initialSelectedKeys = listOf("A", "B"),
                    )
            }
            waitForIdle()

            assertEquals(emptySet<Any>(), state.selectedKeys)
        }
    }

    @Test
    fun `rememberSelectableLazyListState with SelectionMode Multiple deduplicates while preserving insertion order`() {
        runComposeUiTest {
            lateinit var state: SelectableLazyListState

            setContent {
                state =
                    rememberSelectableLazyListState(
                        selectionMode = SelectionMode.Multiple,
                        initialSelectedKeys = listOf("B", "A", "B", "C", "A"),
                    )
            }
            waitForIdle()

            assertEquals(listOf("B", "A", "C"), state.selectedKeys.toList())
        }
    }

    @Test
    fun `rememberSelectableLazyListState legacy two-arg overload delegates to four-arg defaults with SelectionMode Multiple`() {
        runComposeUiTest {
            lateinit var state: SelectableLazyListState

            setContent { state = rememberSelectableLazyListState(3, 7) }
            waitForIdle()

            assertEquals(SelectionMode.Multiple, state.selectionMode)
            assertEquals(emptySet<Any>(), state.selectedKeys)
            assertEquals(3, state.firstVisibleItemIndex)
            assertEquals(7, state.firstVisibleItemScrollOffset)
        }
    }
}
