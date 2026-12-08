// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.jewel.ui.component

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.layout.onFirstVisible
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import kotlin.test.assertEquals
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.jetbrains.jewel.foundation.lazy.rememberSelectableLazyListState
import org.jetbrains.jewel.intui.standalone.theme.IntUiTheme
import org.jetbrains.jewel.ui.component.interactions.performKeyPress
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * Tests for [FilterableLazyColumn] validating the built-in filtering functionality.
 *
 * This test suite validates the behavior of FilterableLazyColumn where the filtering logic is built directly into the
 * component through FilterableLazyColumnScope.
 *
 * Key features tested:
 * - **Built-in filtering**: Items that don't match are removed from the DOM (not rendered)
 * - **Search state integration**: Uses SearchAreaState for managing search query
 * - **Selection handling**: Validates selection updates when items are filtered
 * - **Index mapping**: Ensures proper mapping between filtered and original item indices
 *
 * Testing approach:
 * - Uses [rememberSearchAreaState] for state management
 * - Uses FilterableLazyColumn's built-in filtering through textContent parameter
 * - Validates items are actually removed from the component tree (not just hidden)
 * - Tests the complete user workflow: type → filter → navigate → clear
 */
@Suppress("ImplicitUnitReturnType")
@OptIn(ExperimentalCoroutinesApi::class, ExperimentalTestApi::class)
internal class FilterableLazyColumnTest {
    private val testDispatcher = UnconfinedTestDispatcher()

    private val ComposeUiTest.onLazyColumn
        get() = onNodeWithTag("LazyColumn")

    private val ComposeUiTest.onSearchAreaInput
        get() = onNodeWithTag("Jewel.Search.Input")

    private fun ComposeUiTest.onLazyColumnItem(text: String) =
        onNode(hasAnyAncestor(hasTestTag("LazyColumn")) and hasText(text))

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `on type, search text field should appear`() = runFilterableComposeTest {
        // Validate content was rendered
        onLazyColumnItem("Spring Boot").assertExists()

        // On type, show the input
        onLazyColumn.performKeyPress("S", rule = this)
        onSearchAreaInput.assertIsDisplayed()

        // Continue typing, field still visible
        onLazyColumn.performKeyPress("pring", rule = this)
        onSearchAreaInput.assertIsDisplayed()

        // Clear it partially, but still has text, still visible
        repeat(5) { onLazyColumn.performKeyPress(Key.Backspace, rule = this) }
        onSearchAreaInput.assertIsDisplayed()

        // Clear all, hide the text
        onLazyColumn.performKeyPress(Key.Backspace, rule = this)
        onSearchAreaInput.assertDoesNotExist()
    }

    @Test
    fun `on type, filter list to show only matching items`() = runFilterableComposeTest {
        // Initially, all items should be visible
        onLazyColumnItem("Spring Boot").assertExists()
        onLazyColumnItem("React").assertExists()
        onLazyColumnItem("Django").assertExists()

        // Type "Spring" - only items containing "Spring" should be visible
        onLazyColumn.performKeyPress("Spring", rule = this)

        // These should be visible (match "Spring")
        onLazyColumnItem("Spring Boot").assertIsDisplayed()
        onLazyColumnItem("Spring Framework").assertIsDisplayed()
        onLazyColumnItem("Spring Data").assertIsDisplayed()
        onLazyColumnItem("Spring Security").assertIsDisplayed()

        // These should not exist in the tree at all (filtered out)
        onLazyColumnItem("React").assertDoesNotExist()
        onLazyColumnItem("Angular").assertDoesNotExist()
        onLazyColumnItem("Django").assertDoesNotExist()
    }

    @Test
    fun `on type more characters, further narrow filtered results`() = runFilterableComposeTest {
        // Type "S" - many items match
        onLazyColumn.performKeyPress("S", rule = this)
        onLazyColumnItem("Spring Boot").assertExists()
        onLazyColumnItem("Spring Framework").assertExists()
        onLazyColumnItem("Next.js").assertExists()

        // Type "pr" - only "Spring" items should remain
        onLazyColumn.performKeyPress("pr", rule = this)
        onLazyColumnItem("Spring Boot").assertIsDisplayed()
        onLazyColumnItem("Spring Framework").assertIsDisplayed()
        onLazyColumnItem("Next.js").assertDoesNotExist()

        // Type "ing B" - only "Spring Boot" should match
        onLazyColumn.performKeyPress("ing B", rule = this)
        onLazyColumnItem("Spring Boot").assertIsDisplayed()
        onLazyColumnItem("Spring Framework").assertDoesNotExist()
        onLazyColumnItem("Spring Data").assertDoesNotExist()
    }

    @Test
    fun `on backspace, expand filtered list`() = runFilterableComposeTest {
        // Type "Spring Boot" - only one item matches
        onLazyColumn.performKeyPress("Spring Boot", rule = this)
        onLazyColumnItem("Spring Boot").assertIsDisplayed()
        onLazyColumnItem("Spring Framework").assertDoesNotExist()

        // Delete " Boot" by pressing backspace 5 times
        repeat(5) { onLazyColumn.performKeyPress(Key.Backspace, rule = this) }

        // Now "Spring" matches multiple items
        onLazyColumnItem("Spring Boot").assertIsDisplayed()
        onLazyColumnItem("Spring Framework").assertIsDisplayed()
        onLazyColumnItem("Spring Data").assertIsDisplayed()
        onLazyColumnItem("Spring Security").assertIsDisplayed()
    }

    @Test
    fun `on no matches, list should be empty`() = runFilterableComposeTest {
        // Type something that doesn't match any item
        onLazyColumn.performKeyPress("NonexistentFramework", rule = this)

        // All items should be filtered out
        onLazyColumnItem("Spring Boot").assertDoesNotExist()
        onLazyColumnItem("React").assertDoesNotExist()
        onLazyColumnItem("Django").assertDoesNotExist()

        // Count all list items in the LazyColumn - should be 0
        onAllNodes(hasAnyAncestor(hasTestTag("LazyColumn"))).assertCountEquals(0)
    }

    @Test
    fun `filtered items should select first match`() = runFilterableComposeTest {
        // Type "Vue" - should select first match
        onLazyColumn.performKeyPress("Spring", rule = this)

        // "Spring Boot" should be the first match and selected
        onLazyColumnItem("Spring Boot").assertIsDisplayed().assertIsSelected()

        // Other matches should exist but not be selected
        onLazyColumnItem("Spring Framework").assertIsDisplayed()
        onLazyColumnItem("Spring Data").assertIsDisplayed()
        onLazyColumnItem("Spring Security").assertIsDisplayed()
    }

    @Test
    fun `navigation should cycle through filtered items only`() = runFilterableComposeTest {
        // Type "Angular" - filters to Angular-related items
        onLazyColumn.performKeyPress("Angular", rule = this)

        // First match should be selected
        onLazyColumnItem("Angular").assertIsDisplayed().assertIsSelected()

        // Navigate down - should go to next filtered item
        onLazyColumn.performKeyPress(Key.DirectionDown, rule = this)
        onLazyColumnItem("AngularJS").assertIsDisplayed().assertIsSelected()

        // Navigate up - should go back to Angular
        onLazyColumn.performKeyPress(Key.DirectionUp, rule = this)
        onLazyColumnItem("Angular").assertIsDisplayed().assertIsSelected()
    }

    @Test
    fun `partial match filtering should work correctly`() = runFilterableComposeTest {
        // Type "Nest" - should match NestJS
        onLazyColumn.performKeyPress("Nest", rule = this)
        onLazyColumnItem("NestJS").assertIsDisplayed()

        // Should not match Express.js (doesn't contain "Nest")
        onLazyColumnItem("Express.js").assertDoesNotExist()
    }

    @Test
    fun `case insensitive filtering should work`() = runFilterableComposeTest {
        // Type lowercase "spring"
        onLazyColumn.performKeyPress("spring", rule = this)

        // Should match items with uppercase "Spring"
        onLazyColumnItem("Spring Boot").assertIsDisplayed()
        onLazyColumnItem("Spring Framework").assertIsDisplayed()
    }

    @Test
    fun `special characters should work in filtering`() =
        runFilterableComposeTest(listEntries = listOf("React.js", "Vue.js", "Next.js", "Nuxt.js", "Express.js")) {
            // Type ".js" - all items contain ".js"
            onLazyColumn.performKeyPress(".js", rule = this)

            onLazyColumnItem("React.js").assertIsDisplayed()
            onLazyColumnItem("Vue.js").assertIsDisplayed()
            onLazyColumnItem("Next.js").assertIsDisplayed()
            onLazyColumnItem("Nuxt.js").assertIsDisplayed()
            onLazyColumnItem("Express.js").assertIsDisplayed()
        }

    @Test
    fun `adding character after match should update filter immediately`() = runFilterableComposeTest {
        // Type "Spring"
        onLazyColumn.performKeyPress("Spring", rule = this)

        // 4 Spring items should be visible
        onLazyColumnItem("Spring Boot").assertIsDisplayed()
        onLazyColumnItem("Spring Framework").assertIsDisplayed()
        onLazyColumnItem("Spring Data").assertIsDisplayed()
        onLazyColumnItem("Spring Security").assertIsDisplayed()

        // Add " F" to narrow to "Spring F"
        onLazyColumn.performKeyPress(" F", rule = this)

        // Only "Spring Framework" should remain
        onLazyColumnItem("Spring Framework").assertIsDisplayed()
        onLazyColumnItem("Spring Boot").assertDoesNotExist()
        onLazyColumnItem("Spring Data").assertDoesNotExist()
        onLazyColumnItem("Spring Security").assertDoesNotExist()
    }

    @Test
    fun `changing search should update filtered list dynamically`() = runFilterableComposeTest {
        // Type "Kotlin"
        onLazyColumn.performKeyPress("Kotlin", rule = this)
        onLazyColumnItem("Kotlinx Serialization").assertIsDisplayed()
        onLazyColumnItem("React").assertDoesNotExist()

        // Delete "Kotlin" and type "React"
        repeat(6) { onLazyColumn.performKeyPress(Key.Backspace, rule = this) }
        onLazyColumn.performKeyPress("React", rule = this)

        // Now React items should be visible, Kotlin items hidden
        onLazyColumnItem("React").assertIsDisplayed()
        onLazyColumnItem("React Native").assertIsDisplayed()
        onLazyColumnItem("Kotlinx Serialization").assertDoesNotExist()
    }

    @Test
    fun `on press esc, hide the search text field and list all entries`() = runFilterableComposeTest {
        // All items should be visible when start
        onLazyColumnItem("React").assertExists()
        onLazyColumnItem("Redux").assertExists()

        // Type to filter
        onLazyColumn.performKeyPress("React", rule = this)
        onLazyColumnItem("React").assertIsDisplayed()
        onLazyColumnItem("Redux").assertDoesNotExist()

        // Click button to lose focus
        onLazyColumn.performKeyPress(Key.Escape, rule = this)
        onSearchAreaInput.assertDoesNotExist()

        // All items should be visible again
        onLazyColumnItem("React").assertExists()
        onLazyColumnItem("Redux").assertExists()
    }

    @Test
    fun `empty search should show all items`() = runFilterableComposeTest {
        // Type a space (which is valid input)
        onLazyColumn.performKeyPress(" ", rule = this)

        // All items should still be visible (blank search shows all)
        onLazyColumnItem("Spring Boot").assertExists()
        onLazyColumnItem("React").assertExists()
        onLazyColumnItem("Django").assertExists()
    }

    @Test
    fun `filtering large list should perform correctly`() =
        runFilterableComposeTest(listEntries = List(500) { "Item $it" }) {
            // Type "1" - should match all items containing "1"
            onLazyColumn.performKeyPress("1", rule = this)

            // Should match items like "Item 1", "Item 10", "Item 21", etc.
            onLazyColumnItem("Item 1").assertIsDisplayed()
            onLazyColumnItem("Item 10").assertIsDisplayed()
            onLazyColumnItem("Item 11").assertIsDisplayed()
            onLazyColumnItem("Item 21").assertIsDisplayed()

            // Should not match items without "1"
            onLazyColumnItem("Item 2").assertDoesNotExist()
            onLazyColumnItem("Item 3").assertDoesNotExist()

            // Type "23" to narrow down
            onLazyColumn.performKeyPress("23", rule = this)

            // Only items containing "123" should remain
            onLazyColumnItem("Item 123").assertIsDisplayed()
            onLazyColumnItem("Item 1").assertDoesNotExist()
            onLazyColumnItem("Item 10").assertDoesNotExist()
        }

    @Test
    fun `multiple word search should filter correctly`() = runFilterableComposeTest {
        // Type "Spring Frame" - should match "Spring Framework"
        onLazyColumn.performKeyPress("Spring Frame", rule = this)

        onLazyColumnItem("Spring Framework").assertIsDisplayed()
        onLazyColumnItem("Spring Boot").assertDoesNotExist()
        onLazyColumnItem("Spring Data").assertDoesNotExist()
    }

    @Test
    fun `navigation after filter clear and dismiss should work correctly`() = runFilterableComposeTest {
        // Filter by 'RxJS' - will match only one item
        onLazyColumn.performKeyPress("RxJS", rule = this)
        onLazyColumnItem("RxJS").assertIsDisplayed()
        onLazyColumnItem("React").assertDoesNotExist()
        onLazyColumnItem("Ruby on Rails").assertDoesNotExist()

        // Delete all filter text (4 characters)
        repeat(4) { onLazyColumn.performKeyPress(Key.Backspace, rule = this) }
        waitForIdle()

        // Close the search with Escape - this should restore the full list and keep RxJS selected
        onLazyColumn.performKeyPress(Key.Escape, rule = this)
        onSearchAreaInput.assertDoesNotExist()

        // RxJS should still be selected and visible
        // My fix ensures lastActiveItemIndex is updated to RxJS's position in the full list (index 10)
        onLazyColumnItem("RxJS").assertIsDisplayed().assertIsSelected()

        // Navigate down through the list - should be able to reach all items
        // RxJS is at position 10, Compose Multiplatform at 25, Ruby on Rails at 32
        // Need to press down 22 times to go from position 10 to 32
        repeat(22) { onLazyColumn.performKeyPress(Key.DirectionDown, rule = this) }

        // Should now be at "Ruby on Rails" (position 32)
        // This verifies the fix: navigation correctly continues from RxJS's true position
        onLazyColumnItem("Ruby on Rails").assertIsDisplayed().assertIsSelected()
    }

    @Test
    fun `item function should properly filter single items`() = runFilterableComposeTest {
        setContent {
            val focusRequester = remember { FocusRequester() }
            val searchState = rememberSearchAreaState()
            val state = rememberSelectableLazyListState()

            IntUiTheme {
                Column {
                    FilterableLazyColumn(
                        modifier = Modifier.testTag("FilterableLazyColumn"),
                        lazyColumnModifier =
                            Modifier.size(200.dp, 400.dp)
                                .testTag("LazyColumn")
                                .focusRequester(focusRequester)
                                .onFirstVisible { focusRequester.requestFocus() },
                        state = state,
                        searchState = searchState,
                        dispatcher = testDispatcher,
                    ) {
                        item(key = "item1", textContent = { "First Item" }) { Text(AnnotatedString("First Item")) }

                        item(key = "item2", textContent = { "Second Item" }) { Text(AnnotatedString("Second Item")) }

                        item(key = "item3", textContent = { "Third Item" }) { Text(AnnotatedString("Third Item")) }
                    }

                    DefaultButton(onClick = {}, modifier = Modifier.testTag("Button")) { Text("Press me") }
                }
            }
        }

        waitForIdle()

        // Initially all items should be visible
        onLazyColumnItem("First Item").assertExists()
        onLazyColumnItem("Second Item").assertExists()
        onLazyColumnItem("Third Item").assertExists()

        // Type "Second" - should show only Second Item
        onLazyColumn.performKeyPress("Second", rule = this)
        onLazyColumnItem("Second Item").assertIsDisplayed()
        onLazyColumnItem("First Item").assertDoesNotExist()
        onLazyColumnItem("Third Item").assertDoesNotExist()
    }

    @Test
    fun `onSelectedIndexesChange reports original unfiltered indices`() = runFilterableComposeTest {
        var reportedIndexes: List<Int> = emptyList()

        setContent {
            val focusRequester = remember { FocusRequester() }
            val searchState = rememberSearchAreaState()
            val state = rememberSelectableLazyListState()

            IntUiTheme {
                Column {
                    FilterableLazyColumn(
                        modifier = Modifier.testTag("FilterableLazyColumn"),
                        lazyColumnModifier =
                            Modifier.size(200.dp, 400.dp)
                                .testTag("LazyColumn")
                                .focusRequester(focusRequester)
                                .onFirstVisible { focusRequester.requestFocus() },
                        state = state,
                        searchState = searchState,
                        onSelectedIndexesChange = { reportedIndexes = it },
                        dispatcher = testDispatcher,
                    ) {
                        item(key = "alpha", textContent = { "Alpha" }) { Text(AnnotatedString("Alpha")) }
                        item(key = "beta", textContent = { "Beta" }) { Text(AnnotatedString("Beta")) }
                        item(key = "gamma", textContent = { "Gamma" }) { Text(AnnotatedString("Gamma")) }
                    }

                    DefaultButton(onClick = {}, modifier = Modifier.testTag("Button")) { Text("Press me") }
                }
            }
        }

        waitForIdle()

        // Type "Gamma", only Gamma matches, which is at original index 2
        onLazyColumn.performKeyPress("Gamma", rule = this)

        // The callback should report the original unfiltered index (2), not the filtered index (0)
        assertEquals(listOf(2), reportedIndexes)
    }

    @Test
    fun `null textContent items are shown when filter is empty and hidden when filter is active`() =
        runFilterableComposeTest {
            setContent {
                val focusRequester = remember { FocusRequester() }
                val searchState = rememberSearchAreaState()
                val state = rememberSelectableLazyListState()

                IntUiTheme {
                    Column {
                        FilterableLazyColumn(
                            modifier = Modifier.testTag("FilterableLazyColumn"),
                            lazyColumnModifier =
                                Modifier.size(200.dp, 400.dp)
                                    .testTag("LazyColumn")
                                    .focusRequester(focusRequester)
                                    .onFirstVisible { focusRequester.requestFocus() },
                            state = state,
                            searchState = searchState,
                            dispatcher = testDispatcher,
                        ) {
                            item(key = "searchable", textContent = { "Searchable Item" }) {
                                Text(AnnotatedString("Searchable Item"))
                            }
                            item(key = "non-searchable", textContent = { null }) {
                                Text(AnnotatedString("Non-searchable Item"))
                            }
                        }

                        DefaultButton(onClick = {}, modifier = Modifier.testTag("Button")) { Text("Press me") }
                    }
                }
            }

            waitForIdle()

            // Initially both items should be visible (no filter active)
            onLazyColumnItem("Searchable Item").assertExists()
            onLazyColumnItem("Non-searchable Item").assertExists()

            // When filter is active, null-textContent items are excluded
            onLazyColumn.performKeyPress("Searchable", rule = this)
            onLazyColumnItem("Searchable Item").assertIsDisplayed()
            onLazyColumnItem("Non-searchable Item").assertDoesNotExist()
        }

    @Test
    fun `stickyHeader items are filtered like regular items`() = runFilterableComposeTest {
        setContent {
            val focusRequester = remember { FocusRequester() }
            val searchState = rememberSearchAreaState()
            val state = rememberSelectableLazyListState()

            IntUiTheme {
                Column {
                    FilterableLazyColumn(
                        modifier = Modifier.testTag("FilterableLazyColumn"),
                        lazyColumnModifier =
                            Modifier.size(200.dp, 400.dp)
                                .testTag("LazyColumn")
                                .focusRequester(focusRequester)
                                .onFirstVisible { focusRequester.requestFocus() },
                        state = state,
                        searchState = searchState,
                        dispatcher = testDispatcher,
                    ) {
                        stickyHeader(key = "spring-header", textContent = { "Spring Section" }) {
                            Text(AnnotatedString("Spring Section"))
                        }
                        item(key = "spring-boot", textContent = { "Spring Boot" }) {
                            Text(AnnotatedString("Spring Boot"))
                        }
                        item(key = "react", textContent = { "React" }) { Text(AnnotatedString("React")) }
                    }

                    DefaultButton(onClick = {}, modifier = Modifier.testTag("Button")) { Text("Press me") }
                }
            }
        }

        waitForIdle()

        // Initially all items and the header are visible
        onLazyColumnItem("Spring Section").assertExists()
        onLazyColumnItem("Spring Boot").assertExists()
        onLazyColumnItem("React").assertExists()

        // Type "Spring", header and Spring Boot match, React does not
        onLazyColumn.performKeyPress("Spring", rule = this)
        onLazyColumnItem("Spring Section").assertIsDisplayed()
        onLazyColumnItem("Spring Boot").assertIsDisplayed()
        onLazyColumnItem("React").assertDoesNotExist()

        // Switch to "React", only React matches, Spring items disappear
        repeat(6) { onLazyColumn.performKeyPress(Key.Backspace, rule = this) }
        onLazyColumn.performKeyPress("React", rule = this)
        onLazyColumnItem("React").assertIsDisplayed()
        onLazyColumnItem("Spring Section").assertDoesNotExist()
        onLazyColumnItem("Spring Boot").assertDoesNotExist()
    }

    @Test
    fun `fallback selection skips non-selectable items`() = runFilterableComposeTest {
        setContent {
            val focusRequester = remember { FocusRequester() }
            val searchState = rememberSearchAreaState()
            val state = rememberSelectableLazyListState()

            IntUiTheme {
                Column {
                    FilterableLazyColumn(
                        modifier = Modifier.testTag("FilterableLazyColumn"),
                        lazyColumnModifier =
                            Modifier.size(200.dp, 400.dp)
                                .testTag("LazyColumn")
                                .focusRequester(focusRequester)
                                .onFirstVisible { focusRequester.requestFocus() },
                        state = state,
                        searchState = searchState,
                        dispatcher = testDispatcher,
                    ) {
                        item(key = "header", textContent = { "My Section" }, selectable = false) {
                            Text(AnnotatedString("My Section"))
                        }
                        item(key = "alpha", textContent = { "My Alpha" }) { Text(AnnotatedString("My Alpha")) }
                        item(key = "beta", textContent = { "My Beta" }) { Text(AnnotatedString("My Beta")) }
                    }

                    DefaultButton(onClick = {}, modifier = Modifier.testTag("Button")) { Text("Press me") }
                }
            }
        }

        waitForIdle()

        // Type "My", all items match, but fallback must skip the non-selectable header
        onLazyColumn.performKeyPress("My", rule = this)

        // "My Alpha" should be selected (first selectable item), not "My Section"
        onLazyColumnItem("My Section").assertIsDisplayed()
        onLazyColumnItem("My Alpha").assertIsDisplayed().assertIsSelected()
        onLazyColumnItem("My Beta").assertIsDisplayed()
    }

    @Test
    fun `mixed DSL usage with items, item, and stickyHeader filters correctly`() = runFilterableComposeTest {
        setContent {
            val focusRequester = remember { FocusRequester() }
            val searchState = rememberSearchAreaState()
            val state = rememberSelectableLazyListState()

            IntUiTheme {
                Column {
                    FilterableLazyColumn(
                        modifier = Modifier.testTag("FilterableLazyColumn"),
                        lazyColumnModifier =
                            Modifier.size(200.dp, 400.dp)
                                .testTag("LazyColumn")
                                .focusRequester(focusRequester)
                                .onFirstVisible { focusRequester.requestFocus() },
                        state = state,
                        searchState = searchState,
                        dispatcher = testDispatcher,
                    ) {
                        stickyHeader(key = "spring-header", textContent = { "Spring Frameworks" }) {
                            Text(AnnotatedString("Spring Frameworks"))
                        }
                        items(items = listOf("Spring Boot", "Spring Data"), textContent = { it }, key = { it }) {
                            Text(AnnotatedString(it))
                        }
                        item(key = "react", textContent = { "React" }) { Text(AnnotatedString("React")) }
                    }

                    DefaultButton(onClick = {}, modifier = Modifier.testTag("Button")) { Text("Press me") }
                }
            }
        }

        waitForIdle()

        // Initially all items are visible
        onLazyColumnItem("Spring Frameworks").assertExists()
        onLazyColumnItem("Spring Boot").assertExists()
        onLazyColumnItem("Spring Data").assertExists()
        onLazyColumnItem("React").assertExists()

        // Type "Spring", header and both Spring items match; React does not
        onLazyColumn.performKeyPress("Spring", rule = this)
        onLazyColumnItem("Spring Frameworks").assertIsDisplayed()
        onLazyColumnItem("Spring Boot").assertIsDisplayed()
        onLazyColumnItem("Spring Data").assertIsDisplayed()
        onLazyColumnItem("React").assertDoesNotExist()

        // Switch to "React", only the single item() entry matches
        repeat(6) { onLazyColumn.performKeyPress(Key.Backspace, rule = this) }
        onLazyColumn.performKeyPress("React", rule = this)
        onLazyColumnItem("React").assertIsDisplayed()
        onLazyColumnItem("Spring Frameworks").assertDoesNotExist()
        onLazyColumnItem("Spring Boot").assertDoesNotExist()
        onLazyColumnItem("Spring Data").assertDoesNotExist()
    }

    private fun runFilterableComposeTest(listEntries: List<String> = TEST_FRAMEWORKS, block: ComposeUiTest.() -> Unit) {
        runComposeUiTest {
            setContent {
                val focusRequester = remember { FocusRequester() }
                val searchState = rememberSearchAreaState()
                val state = rememberSelectableLazyListState()

                IntUiTheme {
                    Column {
                        FilterableLazyColumn(
                            modifier = Modifier.testTag("FilterableLazyColumn"),
                            lazyColumnModifier =
                                Modifier.size(200.dp, 400.dp)
                                    .testTag("LazyColumn")
                                    .focusRequester(focusRequester)
                                    .onFirstVisible { focusRequester.requestFocus() },
                            state = state,
                            searchState = searchState,
                            dispatcher = testDispatcher,
                        ) {
                            items(items = listEntries, textContent = { it }, key = { it }) { item ->
                                SimpleListItem(
                                    text = AnnotatedString(item),
                                    selected = isSelected,
                                    active = isActive,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }

                        DefaultButton(onClick = {}, modifier = Modifier.testTag("Button")) { Text("Press me") }
                    }
                }
            }

            waitForIdle()
            block()
        }
    }
}

private val TEST_FRAMEWORKS =
    listOf(
        "Spring Boot",
        "Spring Framework",
        "Spring Data",
        "Spring Security",
        "React",
        "React Native",
        "Redux",
        "Next.js",
        "Angular",
        "AngularJS",
        "RxJS",
        "Vue.js",
        "Vuex",
        "Nuxt.js",
        "Django",
        "Django REST Framework",
        "Flask",
        "FastAPI",
        "Express.js",
        "NestJS",
        "Koa",
        "Ktor",
        "Exposed",
        "Kotlinx Serialization",
        "Jetpack Compose",
        "Compose Multiplatform",
        "SwiftUI",
        "UIKit",
        "Combine",
        "Flutter",
        "Dart",
        "GetX",
        "Ruby on Rails",
        "Sinatra",
        "Hanami",
        "Laravel",
        "Symfony",
        "CodeIgniter",
        "ASP.NET Core",
        "Entity Framework",
        "Blazor",
        "Quarkus",
        "Micronaut",
        "Helidon",
        "Node.js",
        "Deno",
        "Bun",
    )
