// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.jewel.ui.component

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.size
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.jetbrains.jewel.intui.standalone.theme.IntUiTheme
import org.jetbrains.jewel.ui.component.interactions.performKeyPress
import org.junit.jupiter.api.Test

@OptIn(ExperimentalTestApi::class)
class ComboBoxTest {
    private val ComposeUiTest.popupMenu: SemanticsNodeInteraction
        get() = onNodeWithTag("Jewel.ComboBox.Popup")

    private val ComposeUiTest.comboBox: SemanticsNodeInteraction
        get() = onNodeWithTag("ComboBox")

    @Test
    fun `escape closes popup without propagating to parent`() {
        runComposeUiTest {
            var receivedEscape = false
            setContent {
                IntUiTheme {
                    Box(
                        modifier =
                            Modifier.onKeyEvent {
                                if (it.type == KeyEventType.KeyDown && it.key == Key.Escape) {
                                    receivedEscape = true
                                }
                                false
                            }
                    ) {
                        ComboBox(
                            labelText = "Just a label",
                            modifier = Modifier.testTag("ComboBox"),
                            popupContent = { Text("Popup content") },
                        )
                    }
                }
            }

            comboBox.performClick()
            popupMenu.assertIsDisplayed()

            comboBox.performKeyPress(Key.Escape, rule = this@runComposeUiTest)

            popupMenu.assertDoesNotExist()
            assertFalse(receivedEscape)
        }
    }

    @Test
    fun `popup width can be bigger than combo box width when nothing is set`() {
        runComposeUiTest {
            setContent {
                IntUiTheme {
                    ComboBox(
                        labelText = "Just a label",
                        modifier = Modifier.width(200.dp).testTag("ComboBox"),
                        maxPopupWidth = Dp.Unspecified,
                        popupContent = {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                popupItems.forEach { Text(it, modifier = Modifier.padding(horizontal = 16.dp)) }
                            }
                        },
                    )
                }
            }

            comboBox.assertIsDisplayed().performClick()
            waitForIdle()

            popupMenu.assertIsDisplayed()
            waitForIdle()

            // The popup should have at least the same width as the combobox (200dp)
            popupMenu.assertWidthIsAtLeast(200.dp)
        }
    }

    @Test
    fun `popup width cannot be smaller than the combo box width when setting maxPopupWidth to a smaller value`() {
        runComposeUiTest {
            setContent {
                IntUiTheme {
                    ComboBox(
                        labelText = "Just a label",
                        modifier = Modifier.width(200.dp).testTag("ComboBox"),
                        maxPopupWidth = 100.dp, // Will be coerced to be at least 200dp as the combo box width
                        popupContent = {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                popupItems.forEach { Text(it, modifier = Modifier.padding(horizontal = 16.dp)) }
                            }
                        },
                    )
                }
            }

            comboBox.assertIsDisplayed().performClick()
            waitForIdle()

            popupMenu.assertIsDisplayed()
            waitForIdle()

            // The popup should have at least the same width as the combobox (200dp)
            popupMenu.assertWidthIsEqualTo(200.dp)
        }
    }

    @Test
    fun `popup width cannot be smaller than the combo box width when setting width in the popupModifier`() {
        runComposeUiTest {
            setContent {
                IntUiTheme {
                    ComboBox(
                        labelText = "Just a label",
                        modifier = Modifier.width(200.dp).testTag("ComboBox"),
                        maxPopupWidth = Dp.Unspecified,
                        popupModifier =
                            Modifier.width(100.dp), // Will be coerced to be at least 200dp as the combo box width
                        popupContent = {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                popupItems.forEach { Text(it, modifier = Modifier.padding(horizontal = 16.dp)) }
                            }
                        },
                    )
                }
            }

            comboBox.assertIsDisplayed().performClick()
            waitForIdle()

            popupMenu.assertIsDisplayed()
            waitForIdle()

            // The popup should have at least the same width as the combobox (200dp)
            popupMenu.assertWidthIsEqualTo(200.dp)
        }
    }

    @Test
    fun `popup max height from parameters should be respected`() {
        runComposeUiTest {
            setContent {
                IntUiTheme {
                    ComboBox(
                        labelText = "Just a label",
                        modifier = Modifier.width(200.dp).testTag("ComboBox"),
                        maxPopupWidth = Dp.Unspecified,
                        maxPopupHeight = 100.dp,
                        popupContent = {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                popupItems.forEach { Text(it, modifier = Modifier.padding(horizontal = 16.dp)) }
                            }
                        },
                    )
                }
            }

            comboBox.assertIsDisplayed().performClick()
            waitForIdle()

            popupMenu.assertIsDisplayed()
            waitForIdle()

            popupMenu.assertHeightIsEqualTo(100.dp)
        }
    }

    @Test
    fun `popup resize based on the label content`() {
        runComposeUiTest {
            val labelText = mutableStateOf("My Text")
            setContent {
                IntUiTheme {
                    ComboBox(
                        labelText = labelText.value,
                        modifier = Modifier.testTag("ComboBox"),
                        popupContent = {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                popupItems.forEach { Text(it, modifier = Modifier.padding(horizontal = 16.dp)) }
                            }
                        },
                    )
                }
            }

            val initialSize = onNodeWithTag("ComboBox").getBoundsInRoot().size

            labelText.value = "This is another text to perform resize"
            waitForIdle()

            val secondSize = onNodeWithTag("ComboBox").getBoundsInRoot().size

            assertTrue(initialSize.width < secondSize.width, "The width of the combobox should have been resized")

            labelText.value = "small"
            waitForIdle()

            val thirdSize = onNodeWithTag("ComboBox").getBoundsInRoot().size

            assertTrue(secondSize.width > thirdSize.width, "The width of the combobox should have been resized")
        }
    }

    @Test
    fun `popup should not change width if defined via modifier`() {
        runComposeUiTest {
            val labelText = mutableStateOf("My Text")
            setContent {
                IntUiTheme {
                    ComboBox(
                        labelText = labelText.value,
                        modifier = Modifier.testTag("ComboBox").width(300.dp),
                        popupContent = {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                popupItems.forEach { Text(it, modifier = Modifier.padding(horizontal = 16.dp)) }
                            }
                        },
                    )
                }
            }

            onNodeWithTag("ComboBox").assertWidthIsEqualTo(300.dp)

            labelText.value = "This is another text to perform resize"
            waitForIdle()
            onNodeWithTag("ComboBox").assertWidthIsEqualTo(300.dp)

            labelText.value = "small"
            waitForIdle()
            onNodeWithTag("ComboBox").assertWidthIsEqualTo(300.dp)
        }
    }

    @Test
    fun `popup should respect min and max width if defined`() {
        runComposeUiTest {
            val labelText = mutableStateOf("My Text")
            setContent {
                IntUiTheme {
                    ComboBox(
                        labelText = labelText.value,
                        modifier = Modifier.testTag("ComboBox").widthIn(100.dp, 250.dp),
                        popupContent = {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                popupItems.forEach { Text(it, modifier = Modifier.padding(horizontal = 16.dp)) }
                            }
                        },
                    )
                }
            }

            onNodeWithTag("ComboBox").assertWidthIsEqualTo(100.dp)

            labelText.value = "This is another text to perform resize"
            waitForIdle()
            onNodeWithTag("ComboBox").assertWidthIsEqualTo(250.dp)

            labelText.value = "small"
            waitForIdle()
            onNodeWithTag("ComboBox").assertWidthIsEqualTo(100.dp)
        }
    }

    @Test
    fun `selected item is reflected when menu reopens after selection`() {
        runComposeUiTest {
            val items = listOf("Alpha", "Beta", "Gamma")

            setContent {
                IntUiTheme {
                    var selectedIndex by remember { mutableIntStateOf(0) }
                    MenuComboBox(
                        labelContent = { Text(items[selectedIndex]) },
                        content = {
                            items.forEachIndexed { index, item ->
                                selectableItem(selected = index == selectedIndex, onClick = { selectedIndex = index }) {
                                    Text(item)
                                }
                            }
                        },
                    )
                }
            }

            // Open and click "Beta"
            onNodeWithText("Alpha").performClick()
            waitForIdle()
            onNode(hasText("Beta").and(hasAnyAncestor(isPopup()))).performClick()
            waitForIdle()

            // Reopen the popup
            onNodeWithText("Beta").performClick()
            waitForIdle()

            // Only beta must be selected
            onNode(hasText("Beta").and(hasAnyAncestor(isPopup()))).assertIsSelected()
            onNode(hasText("Alpha").and(hasAnyAncestor(isPopup()))).assert(!isSelected())
            onNode(hasText("Gamma").and(hasAnyAncestor(isPopup()))).assert(!isSelected())
        }
    }

    private val popupItems =
        listOf(
            "Item 1",
            "Item 2",
            "Item 3",
            "Book",
            "Laughter",
            "Whisper",
            "Ocean",
            "Serendipity lorem ipsum dolor sit amet consectetur",
            "Umbrella",
            "Joy",
        )
}
