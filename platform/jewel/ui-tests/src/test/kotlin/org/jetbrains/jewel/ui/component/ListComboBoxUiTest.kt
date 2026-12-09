package org.jetbrains.jewel.ui.component

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.ComposeUiFlags
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.isClearFocusOnMouseDownEnabled
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.MouseButton
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.test.assertTrue
import org.jetbrains.jewel.foundation.lazy.rememberSelectableLazyListState
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.intui.standalone.styling.default
import org.jetbrains.jewel.intui.standalone.styling.defaultWithRowCount
import org.jetbrains.jewel.intui.standalone.theme.IntUiTheme
import org.jetbrains.jewel.ui.component.interactions.performKeyPress
import org.jetbrains.jewel.ui.component.styling.ComboBoxMetrics
import org.jetbrains.jewel.ui.component.styling.ComboBoxStyle
import org.jetbrains.jewel.ui.theme.comboBoxStyle
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Disabled
import org.junit.jupiter.api.Test

const val NUMBER_OF_ROWS = 5
val COMBOBOX_TOTAL_VERTICAL_PADDING = 16.dp
val LIST_ITEM_DEFAULT_HEIGHT = 24.dp

@Suppress("LargeClass")
@OptIn(ExperimentalTestApi::class)
class ListComboBoxUiTest {
    @BeforeEach
    fun disableClearFocusOnMouseDown() {
        ComposeUiFlags.isClearFocusOnMouseDownEnabled = false
    }

    // Helper properties to access common UI elements in tests
    private val ComposeUiTest.popupMenu: SemanticsNodeInteraction
        get() = onNodeWithTag("Jewel.ComboBox.Popup")

    private val ComposeUiTest.chevronContainer: SemanticsNodeInteraction
        get() = onNodeWithTag("Jewel.ComboBox.ChevronContainer", useUnmergedTree = true)

    private val ComposeUiTest.textField: SemanticsNodeInteraction
        get() = onNodeWithTag("Jewel.ComboBox.TextField", useUnmergedTree = true)

    private val ComposeUiTest.comboBox: SemanticsNodeInteraction
        get() = onNodeWithTag("ComboBox")

    private val ComposeUiTest.comboBoxPopupList: SemanticsNodeInteraction
        get() = onNodeWithTag("Jewel.ComboBox.List")

    @Test
    fun `when enabled and editable clicking the chevron container opens the popup`() {
        runComposeUiTest {
            editableListComboBox()
            chevronContainer.assertExists().assertHasClickAction().performClick()
            popupMenu.assertExists()
        }
    }

    @Test
    fun `when disable clicking the chevron container doesn't open the popup`() {
        runComposeUiTest {
            injectListComboBox(FocusRequester(), isEnabled = false)
            chevronContainer.assertExists().assertHasNoClickAction().performClick()
            popupMenu.assertDoesNotExist()
        }
    }

    @Test
    fun `when editable clicking chevron twice opens and closed the popup`() {
        runComposeUiTest {
            injectEditableListComboBox(FocusRequester(), isEnabled = true)
            chevronContainer.assertHasClickAction().performClick()
            popupMenu.assertExists().assertIsDisplayed()

            chevronContainer.performClick()
            popupMenu.assertDoesNotExist()
        }
    }

    @Test
    fun `TAB navigation focuses only the editable combo box's text field`() {
        runComposeUiTest {
            val focusRequester = FocusRequester()
            setContent {
                IntUiTheme {
                    Box(
                        modifier =
                            Modifier.size(20.dp).focusRequester(focusRequester).testTag("Pre-Box").focusable(true)
                    )
                    EditableListComboBox(
                        items = comboBoxItems,
                        onSelectedItemChange = { _: Int -> },
                        modifier = Modifier.width(140.dp).testTag("ComboBox"),
                        selectedIndex = 0,
                    )
                }
            }
            focusRequester.requestFocus()
            onNodeWithTag("Pre-Box").assertIsDisplayed().assertIsFocused()

            onNodeWithTag("Pre-Box").performKeyInput {
                keyDown(Key.Tab)
                keyUp(Key.Tab)
            }

            onNodeWithTag("Jewel.ComboBox.TextField", useUnmergedTree = true).assertIsFocused()

            textField.performKeyInput {
                keyDown(Key.Tab)
                keyUp(Key.Tab)
            }

            onNodeWithTag("Pre-Box").assertIsFocused()
        }
    }

    @Test
    fun `when not-editable click opens popup`() {
        runComposeUiTest {
            val comboBox = focusedListComboBox()
            comboBox.performClick()
            popupMenu.assertIsDisplayed()
            onAllNodesWithText("Item 2", useUnmergedTree = true).onLast().assertIsDisplayed()
        }
    }

    @Test
    fun `when not-editable click on comboBox opens popup`() {
        runComposeUiTest {
            val comboBox = focusedListComboBox()

            comboBox.performClick()
            popupMenu.assertIsDisplayed()
        }
    }

    @Test
    fun `when not-editable double click on comboBox opens and closes popup`() {
        runComposeUiTest {
            val comboBox = focusedListComboBox()

            comboBox.performClick()
            popupMenu.assertIsDisplayed()

            waitForIdle()

            comboBox.performClick()
            popupMenu.assertDoesNotExist()
        }
    }

    @Test
    fun `when not-editable pressing spacebar opens popup`() {
        runComposeUiTest {
            val comboBox = focusedListComboBox()

            popupMenu.assertDoesNotExist()

            comboBox.performKeyInput {
                keyDown(Key.Spacebar)
                keyUp(Key.Spacebar)
            }
            popupMenu.assertIsDisplayed()
        }
    }

    @Disabled("Due to https://youtrack.jetbrains.com/issue/CMP-3710")
    @Test
    fun `when editable pressing spacebar does not open popup`() {
        runComposeUiTest {
            injectEditableListComboBox(FocusRequester(), isEnabled = true)
            popupMenu.assertDoesNotExist()

            textField.assertIsFocused().assertIsDisplayed()
            textField.assertTextContains("Item 1")
            textField.assertIsFocused().performKeyInput {
                keyDown(Key.Spacebar)
                keyUp(Key.Spacebar)
            }
            textField.assertTextEquals("Item 1 ")
            popupMenu.assertDoesNotExist()
        }
    }

    @Test
    fun `when not-editable pressing enter does not open popup`() {
        runComposeUiTest {
            val comboBox = focusedListComboBox()

            popupMenu.assertDoesNotExist()

            comboBox.performKeyInput {
                keyDown(Key.Enter)
                keyUp(Key.Enter)
            }
            popupMenu.assertDoesNotExist()
            onNodeWithTag("Item 1", useUnmergedTree = true).assertDoesNotExist()
        }
    }

    @Test
    fun `when editable, pressing enter does not open popup`() {
        runComposeUiTest {
            val comboBox = editableListComboBox()

            popupMenu.assertDoesNotExist()

            comboBox.performKeyInput {
                keyDown(Key.Enter)
                keyUp(Key.Enter)
            }
            textField.assertIsDisplayed()
            popupMenu.assertDoesNotExist()
        }
    }

    @Test
    fun `when editable, textField is displayed and can receive input`() {
        runComposeUiTest {
            injectEditableListComboBox(FocusRequester(), isEnabled = true)

            onNodeWithTag("ComboBox").assertIsDisplayed().performClick()

            textField.assertIsDisplayed().assertIsFocused().performTextClearance()
            textField.performTextInput("Item 1 edited")

            textField.assertIsDisplayed()
        }
    }

    @Suppress("SwallowedException")
    @Test
    fun `when not editable, non editable text is displayed`() {
        runComposeUiTest {
            injectListComboBox(FocusRequester(), isEnabled = true)

            comboBox.assertIsDisplayed()
            onNodeWithTag("Jewel.ComboBox.NonEditableText", useUnmergedTree = true).assertIsDisplayed()
        }
    }

    @Test
    fun `when disabled, ComboBox cannot be interacted with`() {
        runComposeUiTest {
            val comboBox = disabledEditableListComboBox()
            comboBox.assertIsDisplayed().assertHasNoClickAction().performClick()
            popupMenu.assertDoesNotExist()

            // BasicTextField clickable adds an onClick action even when BTF is disabled
            // textField.assertIsDisplayed().assertIsNotEnabled().assertHasNoClickAction().performClick() ❌
            textField.assertIsDisplayed().assertIsNotEnabled().performClick()
            popupMenu.assertDoesNotExist()
        }
    }

    @Test
    fun `when editable divider is displayed`() {
        runComposeUiTest {
            injectEditableListComboBox(FocusRequester(), isEnabled = true)

            onNode(hasTestTag("Jewel.ComboBox.Divider"), useUnmergedTree = true).assertExists()

            // We can't use assertIsDisplayed() on unmerged nodes, so let's check its bounds instead
            val bounds =
                this@runComposeUiTest.onNode(hasTestTag("Jewel.ComboBox.Divider"), useUnmergedTree = true)
                    .fetchSemanticsNode()
                    .boundsInRoot

            assert(bounds.width > 0f && bounds.height > 0f) {
                "Divider should have non-zero width and height, but was $bounds"
            }
        }
    }

    @Test
    fun `when not-editable divider is not displayed`() {
        runComposeUiTest {
            injectListComboBox(FocusRequester(), isEnabled = true)
            this@runComposeUiTest.onNode(
                    hasTestTag("Jewel.ComboBox.Divider") and hasContentDescription("Jewel.ComboBox.Divider"),
                    useUnmergedTree = true,
                )
                .assertDoesNotExist()
        }
    }

    @Test
    fun `when not-editable the ChevronContainer is clickable and opens popup`() {
        runComposeUiTest {
            injectListComboBox(FocusRequester(), isEnabled = true)

            chevronContainer.assertExists()

            // We can't use assertIsDisplayed() or assertHasClickAction() on unmerged nodes,
            // so we'll check its bounds and perform the click
            val bounds = chevronContainer.fetchSemanticsNode().boundsInRoot
            assert(bounds.width > 0f && bounds.height > 0f) {
                "ChevronContainer should have non-zero width and height, but was $bounds"
            }

            chevronContainer.performClick()

            popupMenu.assertIsDisplayed()
        }
    }

    @Test
    fun `when focused and editable pressing arrow down opens the popup`() {
        runComposeUiTest {
            editableListComboBox()
            popupMenu.assertDoesNotExist()
            textField.performKeyInput {
                keyDown(Key.DirectionDown)
                keyUp(Key.DirectionDown)
            }
            popupMenu.assertIsDisplayed()
        }
    }

    @Test
    fun `when focused and editable pressing arrow down twice opens the popup and selects the second item`() {
        runComposeUiTest {
            editableListComboBox()
            popupMenu.assertDoesNotExist()
            textField.performKeyInput {
                keyDown(Key.DirectionDown)
                keyUp(Key.DirectionDown)
                keyDown(Key.DirectionDown)
                keyUp(Key.DirectionDown)
            }
            popupMenu.assertIsDisplayed()
            onAllNodesWithText("Item 2", useUnmergedTree = true).onLast().assertIsDisplayed()
        }
    }

    @Test
    fun `when enabled but not editable clicking on the comboBox focuses it and open the popup`() {
        runComposeUiTest {
            val focusRequester = FocusRequester()
            injectListComboBox(focusRequester, isEnabled = true)
            val comboBox = comboBox

            comboBox.performClick()
            comboBox.assertIsFocused()
            popupMenu.assertIsDisplayed()
        }
    }

    @Test
    fun `when enabled but not editable spacebar opens the popup`() {
        runComposeUiTest {
            val comboBox = focusedListComboBox()
            comboBox.performKeyInput {
                keyDown(Key.Spacebar)
                keyUp(Key.Spacebar)
            }
            popupMenu.assertIsDisplayed()
        }
    }

    @Test
    fun `when enabled but not editable pressing spacebar twice opens and closes the popup`() {
        runComposeUiTest {
            val comboBox = focusedListComboBox()
            comboBox.performKeyInput {
                keyDown(Key.Spacebar)
                keyUp(Key.Spacebar)
            }
            popupMenu.assertIsDisplayed()
            comboBox.performKeyInput {
                keyDown(Key.Spacebar)
                keyUp(Key.Spacebar)
            }
            popupMenu.assertDoesNotExist()
        }
    }

    @Test
    fun `when enabled and editable with open popup losing focus closes the popup`() {
        runComposeUiTest {
            val focusRequester = FocusRequester()
            injectEditableListComboBox(focusRequester, isEnabled = true)
            focusRequester.requestFocus()

            val comboBox = comboBox
            comboBox.assertIsDisplayed()
            chevronContainer.performClick()
            popupMenu.assertIsDisplayed()

            waitForIdle()

            focusRequester.freeFocus()
            popupMenu.assertIsDisplayed()
        }
    }

    @Test
    fun `when editable pressing enter on opened popup closes it`() {
        runComposeUiTest {
            val comboBox = editableListComboBox()

            chevronContainer.performClick()
            popupMenu.assertIsDisplayed()

            comboBox.performClick()
            popupMenu.assertIsDisplayed()
            comboBox.performKeyInput {
                keyDown(Key.Enter)
                keyUp(Key.Enter)
            }
            popupMenu.assertDoesNotExist()
        }
    }

    @Test
    fun `when editable on opened popup clicking the textfield doesn't close the popup`() {
        runComposeUiTest {
            val comboBox = editableListComboBox()

            chevronContainer.performClick()
            popupMenu.assertIsDisplayed()

            comboBox.performClick()
            popupMenu.assertIsDisplayed()
        }
    }

    @Test
    fun `when editable clicking chevron open the popup and select the first item`() {
        runComposeUiTest {
            // Use the direct composition so we can track the selection state
            val focusRequester = FocusRequester()
            var selectedIndex = 0

            setContent {
                IntUiTheme {
                    EditableListComboBox(
                        items = comboBoxItems,
                        selectedIndex = selectedIndex,
                        onSelectedItemChange = { index: Int -> selectedIndex = index },
                        modifier = Modifier.testTag("ComboBox").width(200.dp).focusRequester(focusRequester),
                        enabled = true,
                        itemKeys = { index: Int, _: String -> index }, // Explicitly use index as key for tests
                    )
                }
            }

            waitForIdle()

            focusRequester.requestFocus()
            waitForIdle()

            comboBox.assertIsDisplayed()
            textField.assertIsDisplayed().assertIsFocused()

            chevronContainer.performClick()
            waitForIdle()
            popupMenu.assertIsDisplayed()

            onAllNodesWithText("Item 1", useUnmergedTree = true).onLast().assertIsDisplayed()

            // Verify selection state through selectedIndex and text field
            assert(selectedIndex == 0) { "Expected selectedIndex to be 0, but was $selectedIndex" }
            textField.assertTextEquals("Item 1")
        }
    }

    @Test
    fun `when editable pressing down twice selects the second element`() {
        runComposeUiTest {
            // Use the direct composition so we can track the selection state
            val focusRequester = FocusRequester()
            var selectedIndex = 0

            setContent {
                IntUiTheme {
                    EditableListComboBox(
                        items = comboBoxItems,
                        selectedIndex = selectedIndex,
                        onSelectedItemChange = { index: Int -> selectedIndex = index },
                        modifier = Modifier.testTag("ComboBox").width(200.dp).focusRequester(focusRequester),
                        enabled = true,
                        itemKeys = { index: Int, _: String -> index }, // Explicitly use index as key for tests
                        listState = rememberSelectableLazyListState(),
                    )
                }
            }

            waitForIdle()

            focusRequester.requestFocus()
            waitForIdle()

            textField.assertIsDisplayed().assertIsFocused()
            popupMenu.assertDoesNotExist()

            textField.performKeyInput {
                keyDown(Key.DirectionDown)
                keyUp(Key.DirectionDown)
            }
            waitForIdle()

            popupMenu.assertIsDisplayed()
            onAllNodesWithText("Item 1", useUnmergedTree = true).onLast().assertIsDisplayed()
            assert(selectedIndex == 0) { "Expected selectedIndex to be 0 after opening popup, but was $selectedIndex" }

            textField.performKeyInput {
                keyDown(Key.DirectionDown)
                keyUp(Key.DirectionDown)
            }
            waitForIdle()

            onAllNodesWithText("Item 2", useUnmergedTree = true).onLast().assertIsDisplayed()
            assert(selectedIndex == 1) {
                "Expected selectedIndex to be 1 after second down press, but was $selectedIndex"
            }

            textField.assertTextEquals("Item 2")
        }
    }

    @Test
    fun `when not editable pressing enter selects the preview selection if any`() {
        runComposeUiTest {
            injectListComboBox(FocusRequester(), isEnabled = true)
            comboBox.performClick()
            popupMenu.assertIsDisplayed()

            // Press down to navigate to second item
            comboBox.performKeyInput {
                keyDown(Key.DirectionDown)
                keyUp(Key.DirectionDown)
            }
            waitForIdle()

            // Verify second item is visible and selected
            onAllNodesWithText("Item 2", useUnmergedTree = true).onLast().assertIsDisplayed()

            // Press enter to select
            comboBox.performKeyInput { pressKey(Key.Enter) }
            waitForIdle()

            // Verify final state
            comboBox.assertTextEquals("Item 2", includeEditableText = false)
        }
    }

    @Test
    fun `stateless ListComboBox displays and selects initial selectedIndex item`() {
        runComposeUiTest {
            var selectedIndex = 2
            var selectedText = "Item 3"

            setContent {
                IntUiTheme {
                    ListComboBox(
                        items = comboBoxItems,
                        selectedIndex = selectedIndex,
                        onSelectedItemChange = { index ->
                            selectedIndex = index
                            selectedText = comboBoxItems[index]
                        },
                        modifier = Modifier.testTag("ComboBox").width(200.dp),
                        itemKeys = { index: Int, _: String -> index },
                    )
                }
            }

            // Wait for LaunchedEffect to complete
            waitForIdle()

            // Verify initial selection
            onNodeWithTag("ComboBox").assertTextEquals("Item 3")

            // Click to open popup
            onNodeWithTag("ComboBox").performClick()

            // Select first item
            comboBoxPopupList.performScrollToIndex(0)
            onNodeWithText("Item 1").performScrollTo().performClick()

            // Verify selection updated
            assertEquals(0, selectedIndex)
            assertEquals("Item 1", selectedText)
        }
    }

    @Test
    fun `when selectedIndex changes externally ListComboBox updates`() {
        runComposeUiTest {
            var selectedIndex by mutableIntStateOf(0)

            setContent {
                IntUiTheme {
                    ListComboBox(
                        items = comboBoxItems,
                        selectedIndex = selectedIndex,
                        onSelectedItemChange = { index -> selectedIndex = index },
                        modifier = Modifier.testTag("ComboBox").width(200.dp),
                        itemKeys = { index: Int, _: String -> index },
                    )
                }
            }

            // Verify initial state
            onNode(hasTestTag("ComboBox")).assertTextEquals("Item 1", includeEditableText = false)

            // Open popup
            comboBox.performClick()
            waitForIdle()

            // Navigate to Book (3 down presses)
            repeat(3) {
                comboBox.performKeyInput {
                    keyDown(Key.DirectionDown)
                    keyUp(Key.DirectionDown)
                }
                waitForIdle()
            }

            // Press enter to select
            comboBox.performKeyInput { pressKey(Key.Enter) }
            waitForIdle()

            // Verify ComboBox text is updated
            onNode(hasTestTag("ComboBox")).assertTextEquals("Book", includeEditableText = false)
            assert(selectedIndex == 3) { "Expected selectedIndex to be 3, but was $selectedIndex" }
        }
    }

    @Test
    fun `when editable ListComboBox text is edited then selectedIndex remains unchanged`() {
        runComposeUiTest {
            var selectedIndex = 2
            val focusRequester = FocusRequester()

            setContent {
                IntUiTheme {
                    EditableListComboBox(
                        items = comboBoxItems,
                        selectedIndex = selectedIndex,
                        onSelectedItemChange = { index: Int -> selectedIndex = index },
                        modifier = Modifier.testTag("ComboBox").width(200.dp).focusRequester(focusRequester),
                        itemKeys = { index: Int, _: String -> index },
                        listState = rememberSelectableLazyListState(),
                    )
                }
            }

            // Request focus and wait for it
            focusRequester.requestFocus()
            waitForIdle()

            // Clear text field and input new text
            textField.assertIsDisplayed().assertIsFocused().performTextClearance()
            textField.performTextInput("Custom text")

            // Verify selectedIndex remains unchanged
            assertEquals(2, selectedIndex)
        }
    }

    @Test
    fun `when editable ListComboBox selectedIndex changes then text field updates`() {
        runComposeUiTest {
            var selectedIndex by mutableIntStateOf(0)
            val focusRequester = FocusRequester()

            setContent {
                IntUiTheme {
                    EditableListComboBox(
                        items = comboBoxItems,
                        selectedIndex = selectedIndex,
                        onSelectedItemChange = { index: Int -> selectedIndex = index },
                        modifier = Modifier.testTag("ComboBox").width(200.dp).focusRequester(focusRequester),
                        itemKeys = { index: Int, _: String -> index },
                    )
                }
            }

            // Wait for initial composition and request focus
            waitForIdle()
            focusRequester.requestFocus()
            waitForIdle()

            // Verify initial text and focus
            textField.assertIsDisplayed().assertIsFocused()
            textField.assertTextEquals("Item 1")

            // Press down to open popup
            textField.performKeyInput {
                keyDown(Key.DirectionDown)
                keyUp(Key.DirectionDown)
            }
            waitForIdle()

            // Press down three more times to get to "Book"
            repeat(3) {
                textField.performKeyInput {
                    keyDown(Key.DirectionDown)
                    keyUp(Key.DirectionDown)
                }
                waitForIdle()
            }

            // Verify popup item is selected
            onAllNodesWithText("Book", useUnmergedTree = true).onLast().assertIsDisplayed()

            // Verify text field updates and selection state
            textField.assertTextEquals("Book")
            assert(selectedIndex == 3) { "Expected selectedIndex to be 3, but was $selectedIndex" }
        }
    }

    @Test
    fun `when opening the popup for the first time, the selected item is visible`() {
        runComposeUiTest {
            var selectedIndex by mutableIntStateOf(comboBoxItems.lastIndex)
            val focusRequester = FocusRequester()

            setContent {
                IntUiTheme {
                    ListComboBox(
                        items = comboBoxItems,
                        selectedIndex = selectedIndex,
                        onSelectedItemChange = { index: Int -> selectedIndex = index },
                        modifier = Modifier.testTag("ComboBox").width(200.dp).focusRequester(focusRequester),
                        itemKeys = { index: Int, _: String -> index },
                        maxPopupHeight = 100.dp,
                    )
                }
            }

            // Wait for initial composition and request focus
            waitForIdle()
            focusRequester.requestFocus()
            waitForIdle()

            // Open the combobox
            comboBox.assertIsDisplayed().performClick()
            popupMenu.assertExists().assertIsDisplayed()

            // The last item should be visible and selected
            this@runComposeUiTest.onNode(
                    hasAnyAncestor(hasTestTag("Jewel.ComboBox.Popup")) and hasText(comboBoxItems.last())
                )
                .assertExists()
                .assertIsDisplayed()
                .assertIsSelected()
        }
    }

    @Test
    fun `when closing the popup, scroll back to the selected item`() {
        runComposeUiTest {
            var selectedIndex by mutableIntStateOf(1) // Item 2
            val focusRequester = FocusRequester()

            setContent {
                IntUiTheme {
                    ListComboBox(
                        items = comboBoxItems,
                        selectedIndex = selectedIndex,
                        onSelectedItemChange = { index: Int -> selectedIndex = index },
                        modifier = Modifier.testTag("ComboBox").width(200.dp).focusRequester(focusRequester),
                        itemKeys = { index: Int, _: String -> index },
                        maxPopupHeight = 100.dp,
                    )
                }
            }

            // Wait for initial composition and request focus
            waitForIdle()
            focusRequester.requestFocus()
            waitForIdle()

            // Open the combobox
            comboBox.assertIsDisplayed().performClick()
            popupMenu.assertExists().assertIsDisplayed()

            // Scroll to last item and ensure selected item is not visible
            this@runComposeUiTest.onNode(hasAnyAncestor(hasTestTag("Jewel.ComboBox.Popup")) and hasText("Item 2"))
                .assertExists()
                .assertIsDisplayed()
                .assertIsSelected()
            comboBoxPopupList.performScrollToIndex(comboBoxItems.lastIndex)
            this@runComposeUiTest.onNode(hasAnyAncestor(hasTestTag("Jewel.ComboBox.Popup")) and hasText("Item 2"))
                .assertDoesNotExist()

            // Close it
            popupMenu.performKeyPress(Key.Escape)

            // Open the combobox again
            comboBox.assertIsDisplayed().performClick()
            popupMenu.assertExists().assertIsDisplayed()

            // Ensure the selected item is visible
            this@runComposeUiTest.onNode(hasAnyAncestor(hasTestTag("Jewel.ComboBox.Popup")) and hasText("Item 2"))
                .assertExists()
                .assertIsDisplayed()
                .assertIsSelected()
        }
    }

    @Test
    fun `when closing the popup, but the selected index is smaller than zero, scroll to first item `() {
        runComposeUiTest {
            var selectedIndex by mutableIntStateOf(-1)
            val focusRequester = FocusRequester()

            setContent {
                IntUiTheme {
                    ListComboBox(
                        items = comboBoxItems,
                        selectedIndex = selectedIndex,
                        onSelectedItemChange = { index: Int -> selectedIndex = index },
                        modifier = Modifier.testTag("ComboBox").width(200.dp).focusRequester(focusRequester),
                        itemKeys = { index: Int, _: String -> index },
                        maxPopupHeight = 100.dp,
                    )
                }
            }

            // Wait for initial composition and request focus
            waitForIdle()
            focusRequester.requestFocus()
            waitForIdle()

            // Open the combobox
            comboBox.assertIsDisplayed().performClick()
            popupMenu.assertExists().assertIsDisplayed()

            // Scroll to last item and ensure selected item is not visible
            this@runComposeUiTest.onNode(hasAnyAncestor(hasTestTag("Jewel.ComboBox.Popup")) and hasText("Item 1"))
                .assertExists()
                .assertIsDisplayed()
            comboBoxPopupList.performScrollToIndex(comboBoxItems.lastIndex)
            this@runComposeUiTest.onNode(hasAnyAncestor(hasTestTag("Jewel.ComboBox.Popup")) and hasText("Item 1"))
                .assertDoesNotExist()

            // Close it
            popupMenu.performKeyPress(Key.Escape)

            // Open the combobox again
            comboBox.assertIsDisplayed().performClick()
            popupMenu.assertExists().assertIsDisplayed()

            // Ensure the selected item is visible
            this@runComposeUiTest.onNode(hasAnyAncestor(hasTestTag("Jewel.ComboBox.Popup")) and hasText("Item 1"))
                .assertExists()
                .assertIsDisplayed()
        }
    }

    @Test
    fun `when closing the popup, but the selected index is greater than the last index, scroll to first item`() {
        runComposeUiTest {
            var selectedIndex by mutableIntStateOf(comboBoxItems.size)
            val focusRequester = FocusRequester()

            setContent {
                IntUiTheme {
                    ListComboBox(
                        items = comboBoxItems,
                        selectedIndex = selectedIndex,
                        onSelectedItemChange = { index: Int -> selectedIndex = index },
                        modifier = Modifier.testTag("ComboBox").width(200.dp).focusRequester(focusRequester),
                        itemKeys = { index: Int, _: String -> index },
                        maxPopupHeight = 100.dp,
                    )
                }
            }

            // Wait for initial composition and request focus
            waitForIdle()
            focusRequester.requestFocus()
            waitForIdle()

            // Open the combobox
            comboBox.assertIsDisplayed().performClick()
            popupMenu.assertExists().assertIsDisplayed()

            // Scroll to last item and ensure selected item is not visible
            this@runComposeUiTest.onNode(hasAnyAncestor(hasTestTag("Jewel.ComboBox.Popup")) and hasText("Item 1"))
                .assertExists()
                .assertIsDisplayed()
            comboBoxPopupList.performScrollToIndex(comboBoxItems.lastIndex)
            this@runComposeUiTest.onNode(hasAnyAncestor(hasTestTag("Jewel.ComboBox.Popup")) and hasText("Item 1"))
                .assertDoesNotExist()

            // Close it
            popupMenu.performKeyPress(Key.Escape)

            // Open the combobox again
            comboBox.assertIsDisplayed().performClick()
            popupMenu.assertExists().assertIsDisplayed()

            // Ensure the selected item is visible
            this@runComposeUiTest.onNode(hasAnyAncestor(hasTestTag("Jewel.ComboBox.Popup")) and hasText("Item 1"))
                .assertExists()
                .assertIsDisplayed()
        }
    }

    @Test
    fun `when closing the popup that has no items, no crash should happen`() {
        runComposeUiTest {
            var selectedIndex by mutableIntStateOf(comboBoxItems.size)
            val focusRequester = FocusRequester()

            setContent {
                IntUiTheme {
                    ListComboBox(
                        items = emptyList(),
                        selectedIndex = selectedIndex,
                        onSelectedItemChange = { index: Int -> selectedIndex = index },
                        modifier = Modifier.testTag("ComboBox").width(200.dp).focusRequester(focusRequester),
                        itemKeys = { index: Int, _: String -> index },
                        maxPopupHeight = 100.dp,
                    )
                }
            }

            // Wait for initial composition and request focus
            waitForIdle()
            focusRequester.requestFocus()
            waitForIdle()

            // Open the combobox
            comboBox.assertIsDisplayed().performClick()
            popupMenu.assertExists().assertIsDisplayed()

            // Close it
            popupMenu.performKeyPress(Key.Escape)

            // Wait for initial composition and request focus
            waitForIdle()
            focusRequester.requestFocus()
            waitForIdle()

            // Open the combobox
            comboBox.assertIsDisplayed().performClick()
            popupMenu.assertExists().assertIsDisplayed()

            // Close it
            popupMenu.performKeyPress(Key.Escape)
        }
    }

    @Test
    fun `popup width equals combobox width when nothing is set`() {
        runComposeUiTest {
            setContent {
                IntUiTheme {
                    ListComboBox(
                        items = comboBoxItems,
                        selectedIndex = 0,
                        onSelectedItemChange = {},
                        modifier = Modifier.testTag("ComboBox").width(200.dp),
                        itemKeys = { index: Int, _: String -> index },
                    )
                }
            }

            comboBox.assertIsDisplayed().performClick()
            popupMenu.assertIsDisplayed()
            waitForIdle()

            // The popup should have the same width as the combobox (200dp)
            popupMenu.assertWidthIsEqualTo(200.dp)
        }
    }

    @Test
    fun `popup can have a width that is bigger than the combo box`() {
        runComposeUiTest {
            setContent {
                IntUiTheme {
                    ListComboBox(
                        items = comboBoxItems,
                        selectedIndex = 0,
                        onSelectedItemChange = {},
                        modifier = Modifier.testTag("ComboBox").width(200.dp),
                        itemKeys = { index: Int, _: String -> index },
                        maxPopupWidth = 500.dp,
                    )
                }
            }

            comboBox.assertIsDisplayed().performClick()
            popupMenu.assertIsDisplayed()

            // The popup should have the width specified in popupModifier (500dp)
            popupMenu.assertWidthIsEqualTo(500.dp)
        }
    }

    @Test
    fun `popup cannot be smaller than the combo box width when setting maxPopupWidth to a smaller value`() {
        runComposeUiTest {
            setContent {
                IntUiTheme {
                    ListComboBox(
                        items = comboBoxItems,
                        selectedIndex = 0,
                        onSelectedItemChange = {},
                        modifier = Modifier.testTag("ComboBox").width(200.dp),
                        itemKeys = { index: Int, _: String -> index },
                        // Will be ignored as it cannot be smaller than the combobox width
                        maxPopupHeight = 100.dp,
                    )
                }
            }

            comboBox.assertIsDisplayed().performClick()
            popupMenu.assertIsDisplayed()

            // The popup should have the combobox width (200dp) as minimum, not the smaller popupModifier width (100dp)
            popupMenu.assertWidthIsEqualTo(200.dp)
        }
    }

    @Test
    fun `popup cannot be smaller than the combo box width by setting width in the popup modifier`() {
        runComposeUiTest {
            setContent {
                IntUiTheme {
                    ListComboBox(
                        items = comboBoxItems,
                        selectedIndex = 0,
                        onSelectedItemChange = {},
                        modifier = Modifier.testTag("ComboBox").width(200.dp),
                        itemKeys = { index: Int, _: String -> index },
                        // Will be ignored as it cannot be smaller than the combobox width
                        popupModifier = Modifier.width(100.dp),
                    )
                }
            }

            comboBox.assertIsDisplayed().performClick()
            popupMenu.assertIsDisplayed()

            // The popup should have the combobox width (200dp) as minimum, not the smaller popupModifier width (100dp)
            popupMenu.assertWidthIsEqualTo(200.dp)
        }
    }

    @Test
    fun `popup max height from parameters should be respected`() {
        runComposeUiTest {
            setContent {
                IntUiTheme {
                    ListComboBox(
                        items = List(10) { comboBoxItems }.flatten(),
                        selectedIndex = 0,
                        onSelectedItemChange = {},
                        modifier = Modifier.testTag("ComboBox").width(200.dp),
                        style =
                            ComboBoxStyle(
                                colors = JewelTheme.comboBoxStyle.colors,
                                metrics = ComboBoxMetrics.default(maxPopupHeight = 200.dp), // Small size on theme
                                icons = JewelTheme.comboBoxStyle.icons,
                            ),
                        itemKeys = { index: Int, _: String -> index },
                        maxPopupHeight = 500.dp,
                    )
                }
            }

            comboBox.assertIsDisplayed().performClick()
            popupMenu.assertIsDisplayed()

            // The popup should be equal to the 'maxPopupHeight' size
            popupMenu.assertHeightIsEqualTo(500.dp)
        }
    }

    @Test
    fun `popup height should be calculated based on maxPopupRowCount`() {
        runComposeUiTest {
            setContent {
                IntUiTheme {
                    ListComboBox(
                        items = List(20) { "Item $it" }, // More items than maxPopupRowCount
                        selectedIndex = 0,
                        onSelectedItemChange = {},
                        modifier = Modifier.testTag("ComboBox").width(200.dp),
                        style =
                            ComboBoxStyle(
                                colors = JewelTheme.comboBoxStyle.colors,
                                metrics =
                                    ComboBoxMetrics.defaultWithRowCount(
                                        maxPopupRowCount = 5, // Show only 5 rows
                                        popupContentPadding = PaddingValues(vertical = 8.dp),
                                    ),
                                icons = JewelTheme.comboBoxStyle.icons,
                            ),
                        itemKeys = { index: Int, _: String -> index },
                    )
                }
            }

            comboBox.assertIsDisplayed().performClick()
            popupMenu.assertIsDisplayed()

            val expectedHeight = (LIST_ITEM_DEFAULT_HEIGHT * NUMBER_OF_ROWS) + COMBOBOX_TOTAL_VERTICAL_PADDING
            popupMenu.assertHeightIsEqualTo(expectedHeight)
        }
    }

    @Test
    fun `popup height must be at least as big as the combo box height`() {
        runComposeUiTest {
            setContent {
                IntUiTheme {
                    ListComboBox(
                        items = emptyList(),
                        selectedIndex = -1,
                        onSelectedItemChange = {},
                        modifier = Modifier.testTag("ComboBox").heightIn(48.dp),
                        style =
                            ComboBoxStyle(
                                colors = JewelTheme.comboBoxStyle.colors,
                                metrics =
                                    ComboBoxMetrics.default(
                                        popupContentPadding = PaddingValues(vertical = 8.dp),
                                        maxPopupHeight = Dp.Unspecified,
                                    ), // Small size on theme
                                icons = JewelTheme.comboBoxStyle.icons,
                            ),
                        itemKeys = { index: Int, _: String -> index },
                    )
                }
            }

            comboBox.assertIsDisplayed().performClick()
            popupMenu.assertIsDisplayed()

            // 64 = 48 (Base from the combo box) + 16 from vertical padding from style
            popupMenu.assertHeightIsEqualTo(64.dp)
        }
    }

    @Test
    fun `commit mapped selection to external on popup close after delete and re-add`() {
        runComposeUiTest {
            val focusRequester = FocusRequester()
            // Hoist states outside composition to mutate during the test
            var items by mutableStateOf((1..5).map { "Item $it" })
            var selectedIndex by mutableIntStateOf(2) // start at "Item 3"

            setContent {
                IntUiTheme {
                    ListComboBox(
                        items = items,
                        selectedIndex = selectedIndex,
                        onSelectedItemChange = { selectedIndex = it },
                        modifier = Modifier.testTag("ComboBox").width(200.dp).focusRequester(focusRequester),
                        // Use item text as key to allow mapping across re-adds
                        itemKeys = { _: Int, item: String -> item },
                    )
                }
            }

            // Focus and open popup
            focusRequester.requestFocus()
            comboBox.assertIsDisplayed().assertIsFocused().performClick()
            popupMenu.assertIsDisplayed()

            // Simulate delete + re-add while popup is open
            runOnUiThread { items = emptyList() }
            waitForIdle()
            runOnUiThread { items = (1..5).map { "Item $it" } }
            waitForIdle()

            // Drive: Down then Enter
            comboBox.performKeyPress(Key.DirectionDown, rule = this@runComposeUiTest)
            comboBox.performKeyPress(Key.Enter, rule = this@runComposeUiTest)

            // Popup should close and selection should advance to Item 4 (index 3)
            popupMenu.assertDoesNotExist()
            assertEquals(3, selectedIndex)
            onNode(hasTestTag("ComboBox")).assertTextEquals("Item 4", includeEditableText = false)
        }
    }

    @Test
    fun `external selection is reconciled to mapped keys on popup close when changed programmatically while visible`() {
        runComposeUiTest {
            val focusRequester = FocusRequester()
            val items by mutableStateOf((1..5).map { "Item $it" })
            var selectedIndex by mutableIntStateOf(2) // start at "Item 3"

            setContent {
                IntUiTheme {
                    ListComboBox(
                        items = items,
                        selectedIndex = selectedIndex,
                        onSelectedItemChange = { selectedIndex = it },
                        modifier = Modifier.testTag("ComboBox").width(200.dp).focusRequester(focusRequester),
                        itemKeys = { _: Int, item: String -> item },
                    )
                }
            }

            // Focus and open popup
            focusRequester.requestFocus()
            comboBox.assertIsDisplayed().assertIsFocused().performClick()
            popupMenu.assertIsDisplayed()

            // Programmatic external change while popup is visible (should be gated by ListComboBoxImpl)
            runOnUiThread { selectedIndex = 3 } // "Item 4"
            waitForIdle()

            // Close without selecting anything from the popup so that commit-on-close logic reconciles divergence
            comboBox.performKeyPress(Key.Enter, rule = this@runComposeUiTest)

            // After close, external selection should be reconciled to mapped keys (back to index 2 -> "Item 3")
            popupMenu.assertDoesNotExist()
            assertEquals(2, selectedIndex)
            onNode(hasTestTag("ComboBox")).assertTextEquals("Item 3", includeEditableText = false)
        }
    }

    @Test
    fun `popup item click must trigger even for faster taps`() {
        runComposeUiTest {
            var selectedItemChangeTriggered = false

            setContent {
                IntUiTheme {
                    ListComboBox(
                        items = comboBoxItems,
                        selectedIndex = 0,
                        onSelectedItemChange = { selectedItemChangeTriggered = true },
                        modifier = Modifier.testTag("ComboBox"),
                        itemKeys = { index: Int, _: String -> index },
                    )
                }
            }

            comboBox.assertIsDisplayed().performClick()
            popupMenu.assertIsDisplayed()

            this@runComposeUiTest.onNode(hasAnyAncestor(hasTestTag("Jewel.ComboBox.Popup")) and hasText("Item 2"))
                .assertExists()
                .assertIsDisplayed()
                .performMouseInput {
                    // Move cursor to be on top of the item
                    updatePointerTo(center)
                    advanceEventTime()

                    // Press and release in a short period (no advance), like a tap event from macOS trackpad
                    press(MouseButton.Primary)
                    release(MouseButton.Primary)
                }

            waitForIdle()

            assertTrue(selectedItemChangeTriggered, "Item click should be detected for faster taps")
        }
    }

    @Test
    fun `when ListComboBox selectedIndex is reset externally while popup is closed, selection updates correctly`() {
        runComposeUiTest {
            var selectedIndex by mutableIntStateOf(4) // Start at "Laughter"
            val focusRequester = FocusRequester()

            setContent {
                IntUiTheme {
                    ListComboBox(
                        items = comboBoxItems,
                        selectedIndex = selectedIndex,
                        onSelectedItemChange = { index -> selectedIndex = index },
                        modifier = Modifier.testTag("ComboBox").width(200.dp).focusRequester(focusRequester),
                        itemKeys = { _, item -> item },
                    )
                }
            }

            focusRequester.requestFocus()

            comboBox.assertTextEquals("Laughter", includeEditableText = false)
            assertEquals(4, selectedIndex)

            // Reset selectedIndex externally while popup is closed
            runOnUiThread { selectedIndex = 0 }

            // Verify combo box label updated
            comboBox.assertTextEquals("Item 1", includeEditableText = false)

            // Open popup and verify the correct item is selected
            comboBox.performClick()
            popupMenu.assertIsDisplayed()

            comboBoxPopupList.performScrollToIndex(0)

            this@runComposeUiTest.onNode(hasAnyAncestor(hasTestTag("Jewel.ComboBox.Popup")) and hasText("Item 1"))
                .assertExists()
                .assertIsDisplayed()
                .assertIsSelected()

            // Previously selected item should not be selected anymore
            this@runComposeUiTest.onNode(hasAnyAncestor(hasTestTag("Jewel.ComboBox.Popup")) and hasText("Laughter"))
                .assertExists()
                .assertIsDisplayed()
                .assertIsNotSelected()
        }
    }

    @Test
    fun `when ListComboBox selectedIndex is reset externally while popup is open, selection is not disrupted`() {
        runComposeUiTest {
            var selectedIndex by mutableIntStateOf(4) // Start at "Laughter"
            val focusRequester = FocusRequester()

            setContent {
                IntUiTheme {
                    ListComboBox(
                        items = comboBoxItems,
                        selectedIndex = selectedIndex,
                        onSelectedItemChange = { index -> selectedIndex = index },
                        modifier = Modifier.testTag("ComboBox").width(200.dp).focusRequester(focusRequester),
                        itemKeys = { _, item -> item },
                    )
                }
            }

            focusRequester.requestFocus()

            // Verify initial state
            comboBox.assertTextEquals("Laughter", includeEditableText = false)
            assertEquals(4, selectedIndex)

            // Open popup
            comboBox.performClick()
            popupMenu.assertIsDisplayed()

            // Verify "Laughter" is selected in the popup
            this@runComposeUiTest.onNode(hasAnyAncestor(hasTestTag("Jewel.ComboBox.Popup")) and hasText("Laughter"))
                .assertExists()
                .assertIsDisplayed()
                .assertIsSelected()

            // Reset selectedIndex externally while popup is open
            runOnUiThread { selectedIndex = 0 }

            // Verify popup still shows "Laughter" as selected (not disrupted by external change)
            this@runComposeUiTest.onNode(hasAnyAncestor(hasTestTag("Jewel.ComboBox.Popup")) and hasText("Laughter"))
                .assertExists()
                .assertIsDisplayed()
                .assertIsSelected()

            // Press Enter to commit current selection (should reconcile to internal listState)
            comboBox.performKeyPress(Key.Enter, rule = this@runComposeUiTest)
            popupMenu.assertDoesNotExist()

            // After closing, selectedIndex should be reconciled back to "Laughter" (index 4)
            assertEquals(4, selectedIndex)
            comboBox.assertTextEquals("Laughter", includeEditableText = false)
        }
    }

    @Test
    fun `when EditableListComboBox selectedIndex is reset externally while popup is closed, selection updates correctly`() {
        runComposeUiTest {
            var selectedIndex by mutableIntStateOf(4) // Start at "Laughter"
            val focusRequester = FocusRequester()

            setContent {
                IntUiTheme {
                    EditableListComboBox(
                        items = comboBoxItems,
                        selectedIndex = selectedIndex,
                        onSelectedItemChange = { index -> selectedIndex = index },
                        modifier = Modifier.testTag("ComboBox").width(200.dp).focusRequester(focusRequester),
                        itemKeys = { _, item -> item },
                    )
                }
            }

            focusRequester.requestFocus()
            waitForIdle()

            textField.assertTextEquals("Laughter")
            assertEquals(4, selectedIndex)

            // Reset selectedIndex externally while popup is closed
            runOnUiThread { selectedIndex = 0 }
            waitForIdle()

            // Verify text field updated
            textField.assertTextEquals("Item 1")

            // Open popup and verify the correct item is selected
            chevronContainer.performClick()
            popupMenu.assertIsDisplayed()

            comboBoxPopupList.performScrollToIndex(0)

            this@runComposeUiTest.onNode(hasAnyAncestor(hasTestTag("Jewel.ComboBox.Popup")) and hasText("Item 1"))
                .assertExists()
                .assertIsDisplayed()
                .assertIsSelected()

            // Previously selected item should not be selected anymore
            this@runComposeUiTest.onNode(hasAnyAncestor(hasTestTag("Jewel.ComboBox.Popup")) and hasText("Laughter"))
                .assertExists()
                .assertIsDisplayed()
                .assertIsNotSelected()
        }
    }

    @Test
    fun `when EditableListComboBox selectedIndex is reset externally while popup is open, selection is not disrupted`() {
        runComposeUiTest {
            var selectedIndex by mutableIntStateOf(4) // Start at "Laughter"
            val focusRequester = FocusRequester()

            setContent {
                IntUiTheme {
                    EditableListComboBox(
                        items = comboBoxItems,
                        selectedIndex = selectedIndex,
                        onSelectedItemChange = { index -> selectedIndex = index },
                        modifier = Modifier.testTag("ComboBox").width(200.dp).focusRequester(focusRequester),
                        itemKeys = { _, item -> item },
                    )
                }
            }

            focusRequester.requestFocus()
            waitForIdle()

            // Verify initial state
            textField.assertTextEquals("Laughter")
            assertEquals(4, selectedIndex)

            // Open popup
            chevronContainer.performClick()
            popupMenu.assertIsDisplayed()

            // Verify "Laughter" is selected in the popup
            this@runComposeUiTest.onNode(hasAnyAncestor(hasTestTag("Jewel.ComboBox.Popup")) and hasText("Laughter"))
                .assertExists()
                .assertIsDisplayed()
                .assertIsSelected()

            // Reset selectedIndex externally while popup is open
            runOnUiThread { selectedIndex = 0 }
            waitForIdle()

            // Verify popup still shows "Laughter" as selected (not disrupted by external change)
            this@runComposeUiTest.onNode(hasAnyAncestor(hasTestTag("Jewel.ComboBox.Popup")) and hasText("Laughter"))
                .assertExists()
                .assertIsDisplayed()
                .assertIsSelected()

            // Press Enter to commit current selection (should reconcile to internal listState)
            comboBox.performKeyPress(Key.Enter, rule = this@runComposeUiTest)
            popupMenu.assertDoesNotExist()

            // After closing, selectedIndex should be reconciled back to "Laughter" (index 4)
            assertEquals(4, selectedIndex)
            textField.assertTextEquals("Laughter")
        }
    }

    private fun ComposeUiTest.editableListComboBox(): SemanticsNodeInteraction {
        val focusRequester = FocusRequester()
        setContent {
            IntUiTheme {
                EditableListComboBox(
                    items = comboBoxItems,
                    selectedIndex = 0,
                    onSelectedItemChange = { _: Int -> },
                    modifier = Modifier.testTag("ComboBox").width(200.dp).focusRequester(focusRequester),
                    enabled = true,
                    itemKeys = { index: Int, _: String -> index }, // Explicitly use index as key for tests
                )
            }
        }
        focusRequester.requestFocus()
        val comboBox = comboBox
        comboBox.assertIsDisplayed()

        textField.assertIsDisplayed().assertIsFocused()
        return comboBox
    }

    private fun ComposeUiTest.disabledEditableListComboBox(): SemanticsNodeInteraction {
        val focusRequester = FocusRequester()
        injectEditableListComboBox(focusRequester, isEnabled = false)
        focusRequester.requestFocus()
        val comboBox = comboBox
        comboBox.assertIsDisplayed()
        textField.assertIsDisplayed()
        return comboBox
    }

    private fun ComposeUiTest.focusedListComboBox(
        focusRequester: FocusRequester = FocusRequester(),
        isEnabled: Boolean = true,
    ): SemanticsNodeInteraction {
        injectListComboBox(focusRequester, isEnabled)
        focusRequester.requestFocus()
        val comboBox = comboBox
        comboBox.assertIsDisplayed().assertIsFocused()
        return comboBox
    }

    private fun ComposeUiTest.injectListComboBox(focusRequester: FocusRequester, isEnabled: Boolean) {
        setContent {
            IntUiTheme {
                var selectedIndex by remember { mutableIntStateOf(0) }
                ListComboBox(
                    items = comboBoxItems,
                    selectedIndex = selectedIndex,
                    onSelectedItemChange = { selectedIndex = it },
                    modifier = Modifier.testTag("ComboBox").width(200.dp).focusRequester(focusRequester),
                    enabled = isEnabled,
                    itemKeys = { index: Int, _: String -> index },
                )
            }
        }
    }

    private fun ComposeUiTest.injectEditableListComboBox(focusRequester: FocusRequester, isEnabled: Boolean) {
        setContent {
            IntUiTheme {
                var selectedIndex by remember { mutableIntStateOf(0) }
                EditableListComboBox(
                    items = comboBoxItems,
                    selectedIndex = selectedIndex,
                    onSelectedItemChange = { selectedIndex = it },
                    modifier = Modifier.testTag("ComboBox").width(200.dp).focusRequester(focusRequester),
                    enabled = isEnabled,
                    itemKeys = { index: Int, _: String -> index },
                )
            }
        }
    }

    private val comboBoxItems =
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
