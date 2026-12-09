// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.jewel.foundation.lazy.tree

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performMultiModalInput
import androidx.compose.ui.test.rightClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import org.junit.jupiter.api.Test

@OptIn(ExperimentalTestApi::class)
internal class BasicLazyTreeTest {
    @Test
    fun `cmd right-click on unselected row replaces selection`() {
        runComposeUiTest {
            setContent { TestTree() }

            onNodeWithText("root 1").performMouseInput { click() }.assertIsSelected()

            onNodeWithText("root 3").performMultiModalInput {
                key { keyDown(Key.MetaLeft) }
                mouse { rightClick() }
                key { keyUp(Key.MetaLeft) }
            }

            onNodeWithText("root 1").assertIsNotSelected()
            onNodeWithText("root 3").assertIsSelected()
        }
    }

    @Test
    fun `cmd right-click on a selected row keeps the multi-selection`() {
        runComposeUiTest {
            setContent { TestTree() }

            onNodeWithText("root 1").performMouseInput { click() }

            this@runComposeUiTest.onNodeWithText("root 2") // adds root 2 to the selection
                .performMultiModalInput {
                    key { keyDown(Key.MetaLeft) }
                    mouse { click() }
                    key { keyUp(Key.MetaLeft) }
                }

            this@runComposeUiTest.onNodeWithText("root 2") // cmd + right click root 2
                .performMultiModalInput {
                    key { keyDown(Key.MetaLeft) }
                    mouse { rightClick() }
                    key { keyUp(Key.MetaLeft) }
                }

            onNodeWithText("root 1").assertIsSelected()
            onNodeWithText("root 2").assertIsSelected()
        }
    }

    @Test
    fun `shift right-click on another item should not select a range of items`() {
        runComposeUiTest {
            setContent { TestTree() }

            onNodeWithText("root 1").performMouseInput { click() }

            onNodeWithText("root 3").performMultiModalInput {
                key { keyDown(Key.ShiftLeft) }
                mouse { rightClick() }
                key { keyUp(Key.ShiftLeft) }
            }

            onNodeWithText("root 1").assertIsNotSelected()
            onNodeWithText("root 2").assertIsNotSelected()
            onNodeWithText("root 3").assertIsSelected()
        }
    }

    @Test
    fun `right-click on selected item should keep it selected`() {
        runComposeUiTest {
            setContent { TestTree() }

            onNodeWithText("root 1").performMouseInput { click() }

            this@runComposeUiTest.onNodeWithText("root 2") // adds root 2 to the selection
                .performMultiModalInput {
                    key { keyDown(Key.MetaLeft) }
                    mouse { click() }
                    key { keyUp(Key.MetaLeft) }
                }

            onNodeWithText("root 1").performMouseInput { rightClick() }

            onNodeWithText("root 1").assertIsSelected()
            onNodeWithText("root 2").assertIsSelected()
        }
    }

    @Test
    fun `right-clicking an unselected item makes it selected`() {
        runComposeUiTest {
            setContent { TestTree() }

            onNodeWithText("root 1").performMouseInput { click() }

            onNodeWithText("root 3").performMouseInput { rightClick() }

            onNodeWithText("root 1").assertIsNotSelected()
            onNodeWithText("root 3").assertIsSelected()
        }
    }

    @Test
    fun `cmd left-click unselected item should add item to selection`() {
        runComposeUiTest {
            setContent { TestTree() }

            onNodeWithText("root 1").performMouseInput { click() }

            onNodeWithText("root 3").performMultiModalInput {
                key { keyDown(Key.MetaLeft) }
                mouse { click() }
                key { keyUp(Key.MetaLeft) }
            }

            onNodeWithText("root 1").assertIsSelected()
            onNodeWithText("root 3").assertIsSelected()
        }
    }

    @Composable
    private fun TestTree() {
        val treeContent = buildTree {
            addNode("root 1") {
                addLeaf("leaf 1")
                addLeaf("leaf 2")
            }
            addNode("root 2") {
                addLeaf("leaf 1")
                addNode("node 1") {
                    addLeaf("leaf 1")
                    addLeaf("leaf 2")
                }
            }
            addNode("root 3") {
                addLeaf("leaf 1")
                addLeaf("leaf 2")
            }
        }

        val treeState = rememberTreeState()

        BasicLazyTree(
            treeContent,
            Color.Red,
            Color.Yellow,
            Color.Blue,
            5.dp,
            CornerSize(10.dp),
            PaddingValues(5.dp),
            PaddingValues(5.dp),
            10.dp,
            3.dp,
            {},
            {},
            {},
            {},
            treeState = treeState,
            keyActions =
                DefaultTreeViewKeyActions(
                    DefaultMacOsTreeColumnKeybindings,
                    DefaultTreeViewOnKeyEvent(DefaultMacOsTreeColumnKeybindings, treeState),
                ),
            nodeContent = { element ->
                Box(Modifier.fillMaxWidth()) { BasicText(element.data, Modifier.padding(2.dp)) }
            },
        )
    }
}
