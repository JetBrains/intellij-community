// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.jewel.ui.component

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlinx.coroutines.runBlocking
import org.jetbrains.jewel.foundation.Stroke
import org.jetbrains.jewel.foundation.modifier.border
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.intui.standalone.styling.default
import org.jetbrains.jewel.intui.standalone.theme.IntUiTheme
import org.jetbrains.jewel.ui.component.styling.ScrollbarStyle
import org.jetbrains.jewel.ui.component.styling.ScrollbarVisibility
import org.jetbrains.jewel.ui.component.styling.TrackClickBehavior
import org.jetbrains.jewel.ui.theme.scrollbarStyle
import org.jetbrains.skiko.OS
import org.jetbrains.skiko.hostOs
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test

@Suppress("LargeClass") // Big test suite is big
@OptIn(ExperimentalTestApi::class)
class ScrollableContainerTest {
    @Test
    fun `content should be as wide as container when scrollbar is always visible and content is too short to scroll (non-lazy)`() {
        runComposeUiTest {
            val scrollState = ScrollState(0)
            setContent {
                IntUiTheme {
                    val scrollbarStyle by rememberScrollbarStyle(alwaysVisible = true)

                    VerticallyScrollableContainer(
                        modifier = Modifier.size(width = 200.dp, height = 300.dp).testTag("container"),
                        scrollState = scrollState,
                        style = scrollbarStyle,
                    ) {
                        Column(modifier = Modifier.testTag("column")) {
                            repeat(3) {
                                Text("Item $it", modifier = Modifier.fillMaxWidth().testTag("item-$it").padding(20.dp))
                            }
                        }
                    }
                }
            }

            assertFalse(scrollState.canScrollForward)

            onNodeWithTag("container").assertWidthIsEqualTo(200.dp)
            onNodeWithTag("column").assertWidthIsEqualTo(200.dp)
            onNodeWithTag("item-0").assertWidthIsEqualTo(200.dp)
        }
    }

    @Test
    fun `content should leave room for vScrollbar when scrollbar is always visible and content can scroll (non-lazy) (macOS only)`() {
        runComposeUiTest {
            assumeTrue(hostOs == OS.MacOS, "The lanes are only reserved on macOS")

            val scrollState = ScrollState(0)
            setContent {
                IntUiTheme {
                    val scrollbarStyle by rememberScrollbarStyle(alwaysVisible = true)

                    VerticallyScrollableContainer(
                        modifier = Modifier.size(width = 200.dp, height = 300.dp).testTag("container"),
                        scrollState = scrollState,
                        style = scrollbarStyle,
                    ) {
                        Column(modifier = Modifier.testTag("column")) {
                            repeat(50) {
                                Text("Item $it", modifier = Modifier.fillMaxWidth().testTag("item-$it").padding(20.dp))
                            }
                        }
                    }
                }
            }

            assertTrue(scrollState.canScrollForward)

            onNodeWithTag("container").assertWidthIsEqualTo(200.dp)

            val scrollbarWidth = ScrollbarVisibility.AlwaysVisible.default().trackThicknessExpanded
            onNodeWithTag("column").assertWidthIsEqualTo(200.dp - scrollbarWidth)
            onNodeWithTag("item-0").assertWidthIsEqualTo(200.dp - scrollbarWidth)
        }
    }

    @Test
    fun `content should not leave room for vScrollbar when scrollbar is always visible and content can scroll (non-lazy) (Win+Linux)`() {
        runComposeUiTest {
            if (hostOs == OS.MacOS) return@runComposeUiTest

            val scrollState = ScrollState(0)
            setContent {
                IntUiTheme {
                    val scrollbarStyle by rememberScrollbarStyle(alwaysVisible = true)

                    VerticallyScrollableContainer(
                        modifier = Modifier.size(width = 200.dp, height = 300.dp).testTag("container"),
                        scrollState = scrollState,
                        style = scrollbarStyle,
                    ) {
                        Column(modifier = Modifier.testTag("column")) {
                            repeat(50) {
                                Text("Item $it", modifier = Modifier.fillMaxWidth().testTag("item-$it").padding(20.dp))
                            }
                        }
                    }
                }
            }

            assertTrue(scrollState.canScrollForward)

            onNodeWithTag("container").assertWidthIsEqualTo(200.dp)
            onNodeWithTag("column").assertWidthIsEqualTo(200.dp)
            onNodeWithTag("item-0").assertWidthIsEqualTo(200.dp)
        }
    }

    @Test
    fun `scrolling a lazy list does not measure the container on every frame`() {
        for (alwaysVisible in listOf(false, true)) {
            runComposeUiTest {
                val scrollState = LazyListState()
                var containerMeasures = 0
                setContent {
                    IntUiTheme {
                        val scrollbarStyle by rememberScrollbarStyle(alwaysVisible = alwaysVisible)

                        VerticallyScrollableContainer(
                            modifier =
                                Modifier.size(width = 200.dp, height = 300.dp).layout { measurable, constraints ->
                                    containerMeasures++
                                    val placeable = measurable.measure(constraints)
                                    layout(placeable.width, placeable.height) { placeable.place(0, 0) }
                                },
                            scrollState = scrollState,
                            style = scrollbarStyle,
                        ) {
                            LazyColumn(state = scrollState) { items(100) { Text("Item $it") } }
                        }
                    }
                }
                waitForIdle()
                val before = containerMeasures

                repeat(10) {
                    runOnIdle { runBlocking { scrollState.scrollBy(10f) } }
                    waitForIdle()
                }

                val measures = containerMeasures - before
                assertTrue(measures <= 1, "Always visible: $alwaysVisible. The container measured $measures times")
            }
        }
    }

    @Test
    fun `content should be as wide as container when scrollbar is always visible and content is too short to scroll (lazy)`() {
        runComposeUiTest {
            val scrollState = LazyListState()
            setContent {
                IntUiTheme {
                    val scrollbarStyle by rememberScrollbarStyle(alwaysVisible = true)

                    VerticallyScrollableContainer(
                        modifier = Modifier.size(width = 200.dp, height = 300.dp).testTag("container"),
                        scrollState = scrollState,
                        style = scrollbarStyle,
                    ) {
                        LazyColumn(modifier = Modifier.testTag("lazyColumn"), state = scrollState) {
                            items(3) {
                                Text("Item $it", modifier = Modifier.fillMaxWidth().testTag("item-$it").padding(20.dp))
                            }
                        }
                    }
                }
            }

            assertFalse(scrollState.canScrollForward)

            onNodeWithTag("container").assertWidthIsEqualTo(200.dp)
            onNodeWithTag("lazyColumn").assertWidthIsEqualTo(200.dp)
            onNodeWithTag("item-0").assertWidthIsEqualTo(200.dp)
        }
    }

    @Test
    fun `content should leave room for vScrollbar when scrollbar is always visible and content can scroll (lazy) (macOS only)`() {
        runComposeUiTest {
            assumeTrue(hostOs == OS.MacOS, "The lanes are only reserved on macOS")

            val scrollState = LazyListState()
            setContent {
                IntUiTheme {
                    val scrollbarStyle by rememberScrollbarStyle(alwaysVisible = true)

                    VerticallyScrollableContainer(
                        modifier = Modifier.size(width = 200.dp, height = 300.dp).testTag("container"),
                        scrollState = scrollState,
                        style = scrollbarStyle,
                    ) {
                        LazyColumn(modifier = Modifier.testTag("lazyColumn"), state = scrollState) {
                            items(50) {
                                Text("Item $it", modifier = Modifier.fillMaxWidth().testTag("item-$it").padding(20.dp))
                            }
                        }
                    }
                }
            }

            assertTrue(scrollState.canScrollForward)

            onNodeWithTag("container").assertWidthIsEqualTo(200.dp)

            val scrollbarWidth = ScrollbarVisibility.AlwaysVisible.default().trackThicknessExpanded
            onNodeWithTag("lazyColumn").assertWidthIsEqualTo(200.dp - scrollbarWidth)
            onNodeWithTag("item-0").assertWidthIsEqualTo(200.dp - scrollbarWidth)
        }
    }

    @Test
    fun `content should not leave room for vScrollbar when scrollbar is always visible and content can scroll (lazy) (Win+Linux)`() {
        runComposeUiTest {
            if (hostOs == OS.MacOS) return@runComposeUiTest

            val scrollState = LazyListState()
            setContent {
                IntUiTheme {
                    val scrollbarStyle by rememberScrollbarStyle(alwaysVisible = true)

                    VerticallyScrollableContainer(
                        modifier = Modifier.size(width = 200.dp, height = 300.dp).testTag("container"),
                        scrollState = scrollState,
                        style = scrollbarStyle,
                    ) {
                        LazyColumn(modifier = Modifier.testTag("lazyColumn"), state = scrollState) {
                            items(50) {
                                Text("Item $it", modifier = Modifier.fillMaxWidth().testTag("item-$it").padding(20.dp))
                            }
                        }
                    }
                }
            }

            assertTrue(scrollState.canScrollForward)

            onNodeWithTag("container").assertWidthIsEqualTo(200.dp)
            onNodeWithTag("lazyColumn").assertWidthIsEqualTo(200.dp)
            onNodeWithTag("item-0").assertWidthIsEqualTo(200.dp)
        }
    }

    @Test
    fun `content should be as tall as container when scrollbar is always visible and content is too narrow to scroll (non-lazy)`() {
        runComposeUiTest {
            val scrollState = ScrollState(0)
            setContent {
                IntUiTheme {
                    val scrollbarStyle by rememberScrollbarStyle(alwaysVisible = true)

                    HorizontallyScrollableContainer(
                        modifier = Modifier.width(300.dp).testTag("container"),
                        scrollState = scrollState,
                        style = scrollbarStyle,
                    ) {
                        Text("Banana", modifier = Modifier.height(20.dp).testTag("text"), maxLines = 1)
                    }
                }
            }

            assertFalse(scrollState.canScrollForward)

            onNodeWithTag("container").assertHeightIsEqualTo(20.dp)
            onNodeWithTag("text").assertHeightIsEqualTo(20.dp)
        }
    }

    @Test
    fun `content should leave room for hScrollbar when scrollbar is always visible and content can scroll (non-lazy) (macOS only)`() {
        runComposeUiTest {
            assumeTrue(hostOs == OS.MacOS, "The lanes are only reserved on macOS")

            val scrollState = ScrollState(0)
            setContent {
                IntUiTheme {
                    val scrollbarStyle by rememberScrollbarStyle(alwaysVisible = true)

                    HorizontallyScrollableContainer(
                        modifier = Modifier.width(300.dp).testTag("container"),
                        scrollState = scrollState,
                        style = scrollbarStyle,
                    ) {
                        Text("banana".repeat(100), modifier = Modifier.height(20.dp).testTag("text"), maxLines = 1)
                    }
                }
            }

            assertTrue(scrollState.canScrollForward)

            val scrollbarHeight = ScrollbarVisibility.AlwaysVisible.default().trackThicknessExpanded
            onNodeWithTag("container").assertHeightIsEqualTo(20.dp + scrollbarHeight)
            onNodeWithTag("text").assertHeightIsEqualTo(20.dp)
        }
    }

    @Test
    fun `content should not leave room for hScrollbar when scrollbar is always visible and content can scroll (non-lazy) (Win+Linux)`() {
        runComposeUiTest {
            if (hostOs == OS.MacOS) return@runComposeUiTest

            val scrollState = ScrollState(0)
            setContent {
                IntUiTheme {
                    val scrollbarStyle by rememberScrollbarStyle(alwaysVisible = true)

                    HorizontallyScrollableContainer(
                        modifier = Modifier.width(300.dp).testTag("container"),
                        scrollState = scrollState,
                        style = scrollbarStyle,
                    ) {
                        Text("banana".repeat(100), modifier = Modifier.height(20.dp).testTag("text"), maxLines = 1)
                    }
                }
            }

            assertTrue(scrollState.canScrollForward)

            onNodeWithTag("container").assertHeightIsEqualTo(20.dp)
            onNodeWithTag("text").assertHeightIsEqualTo(20.dp)
        }
    }

    @Test
    fun `content should be as tall as container when scrollbar is always visible and content is too narrow to scroll (lazy)`() {
        runComposeUiTest {
            val scrollState = LazyListState()
            val words = loremIpsum.split(' ').filter { it.isNotBlank() }.take(3)

            setContent {
                IntUiTheme {
                    val scrollbarStyle by rememberScrollbarStyle(alwaysVisible = true)

                    HorizontallyScrollableContainer(
                        scrollState = scrollState,
                        modifier =
                            Modifier.fillMaxWidth()
                                .border(Stroke.Alignment.Outside, 1.dp, JewelTheme.globalColors.borders.normal)
                                .testTag("container"),
                        style = scrollbarStyle,
                    ) {
                        LazyRow(
                            state = scrollState,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            modifier = Modifier.testTag("lazyRow"),
                        ) {
                            itemsIndexed(words) { i, word ->
                                Text(word, Modifier.height(20.dp).padding(horizontal = 8.dp).testTag("item-$i"))
                            }
                        }
                    }
                }
            }

            assertFalse(scrollState.canScrollForward)

            onNodeWithTag("container").assertHeightIsEqualTo(20.dp)
            onNodeWithTag("lazyRow").assertHeightIsEqualTo(20.dp)
            onNodeWithTag("item-0").assertHeightIsEqualTo(20.dp)
        }
    }

    @Test
    fun `content should leave room for hScrollbar when scrollbar is always visible and content can scroll (lazy) (macOS only)`() {
        runComposeUiTest {
            assumeTrue(hostOs == OS.MacOS, "The lanes are only reserved on macOS")

            val scrollState = LazyListState()
            val words = loremIpsum.split(' ').filter { it.isNotBlank() }

            setContent {
                IntUiTheme {
                    val scrollbarStyle by rememberScrollbarStyle(alwaysVisible = true)

                    HorizontallyScrollableContainer(
                        scrollState = scrollState,
                        modifier =
                            Modifier.fillMaxWidth()
                                .border(Stroke.Alignment.Outside, 1.dp, JewelTheme.globalColors.borders.normal)
                                .testTag("container"),
                        style = scrollbarStyle,
                    ) {
                        LazyRow(
                            state = scrollState,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            modifier = Modifier.testTag("lazyRow"),
                        ) {
                            itemsIndexed(words) { i, word ->
                                Text(word, Modifier.height(20.dp).padding(horizontal = 8.dp).testTag("item-$i"))
                            }
                        }
                    }
                }
            }

            assertTrue(scrollState.canScrollForward)

            val scrollbarHeight = ScrollbarVisibility.AlwaysVisible.default().trackThicknessExpanded
            onNodeWithTag("container").assertHeightIsEqualTo(20.dp + scrollbarHeight)
            onNodeWithTag("lazyRow").assertHeightIsEqualTo(20.dp)
            onNodeWithTag("item-0").assertHeightIsEqualTo(20.dp)
        }
    }

    @Test
    fun `content should not leave room for hScrollbar when scrollbar is always visible and content can scroll (lazy) (Win+Linux)`() {
        runComposeUiTest {
            if (hostOs == OS.MacOS) return@runComposeUiTest

            val scrollState = LazyListState()
            val words = loremIpsum.split(' ').filter { it.isNotBlank() }

            setContent {
                IntUiTheme {
                    val scrollbarStyle by rememberScrollbarStyle(alwaysVisible = true)

                    HorizontallyScrollableContainer(
                        scrollState = scrollState,
                        modifier =
                            Modifier.fillMaxWidth()
                                .border(Stroke.Alignment.Outside, 1.dp, JewelTheme.globalColors.borders.normal)
                                .testTag("container"),
                        style = scrollbarStyle,
                    ) {
                        LazyRow(
                            state = scrollState,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            modifier = Modifier.testTag("lazyRow"),
                        ) {
                            itemsIndexed(words) { i, word ->
                                Text(word, Modifier.height(20.dp).padding(horizontal = 8.dp).testTag("item-$i"))
                            }
                        }
                    }
                }
            }

            assertTrue(scrollState.canScrollForward)

            onNodeWithTag("container").assertHeightIsEqualTo(20.dp)
            onNodeWithTag("lazyRow").assertHeightIsEqualTo(20.dp)
            onNodeWithTag("item-0").assertHeightIsEqualTo(20.dp)
        }
    }

    @Test
    fun `vertical container should make room for the scrollbar when is AlwaysVisible and width is not constrained (macOS only)`() {
        runComposeUiTest {
            assumeTrue(hostOs == OS.MacOS, "The lanes are only reserved on macOS")

            val scrollState = ScrollState(0)
            val count = mutableIntStateOf(3)
            setContent {
                IntUiTheme {
                    val scrollbarStyle by rememberScrollbarStyle(alwaysVisible = true)

                    VerticallyScrollableContainer(
                        modifier = Modifier.testTag("container").height(200.dp),
                        scrollState = scrollState,
                        style = scrollbarStyle,
                    ) {
                        Column(modifier = Modifier.testTag("column")) {
                            repeat(count.value) {
                                Text("Item $it", modifier = Modifier.size(50.dp, 20.dp).testTag("item-$it"))
                            }
                        }
                    }
                }
            }

            // Check when not scrollable first
            assertFalse(scrollState.canScrollForward)

            onNodeWithTag("container").assertWidthIsEqualTo(50.dp)
            onNodeWithTag("column").assertWidthIsEqualTo(50.dp)
            onNodeWithTag("item-0").assertWidthIsEqualTo(50.dp)

            // Then add items to ensure it's scrollable and check again
            count.value = 100
            mainClock.advanceTimeByFrame()
            assertTrue(scrollState.canScrollForward)

            val scrollbarWidth = ScrollbarVisibility.AlwaysVisible.default().trackThicknessExpanded
            onNodeWithTag("container").assertWidthIsEqualTo(50.dp + scrollbarWidth)
            onNodeWithTag("column").assertWidthIsEqualTo(50.dp)
            onNodeWithTag("item-0").assertWidthIsEqualTo(50.dp)
        }
    }

    @Test
    fun `vertical container should not make room for the scrollbar when is AlwaysVisible and width is not constrained (Win+Linux)`() {
        runComposeUiTest {
            if (hostOs == OS.MacOS) return@runComposeUiTest

            val scrollState = ScrollState(0)
            val count = mutableIntStateOf(3)
            setContent {
                IntUiTheme {
                    val scrollbarStyle by rememberScrollbarStyle(alwaysVisible = true)

                    VerticallyScrollableContainer(
                        modifier = Modifier.testTag("container").height(200.dp),
                        scrollState = scrollState,
                        style = scrollbarStyle,
                    ) {
                        Column(modifier = Modifier.testTag("column")) {
                            repeat(count.value) {
                                Text("Item $it", modifier = Modifier.size(50.dp, 20.dp).testTag("item-$it"))
                            }
                        }
                    }
                }
            }

            // Check when not scrollable first
            assertFalse(scrollState.canScrollForward)

            onNodeWithTag("container").assertWidthIsEqualTo(50.dp)
            onNodeWithTag("column").assertWidthIsEqualTo(50.dp)
            onNodeWithTag("item-0").assertWidthIsEqualTo(50.dp)

            // Then add items to ensure it's scrollable and check again
            count.value = 100
            mainClock.advanceTimeByFrame()
            assertTrue(scrollState.canScrollForward)

            onNodeWithTag("container").assertWidthIsEqualTo(50.dp)
            onNodeWithTag("column").assertWidthIsEqualTo(50.dp)
            onNodeWithTag("item-0").assertWidthIsEqualTo(50.dp)
        }
    }

    @Test
    fun `vertical container should not make room for the scrollbar when is WhenScrolling and width is not constrained`() {
        runComposeUiTest {
            val scrollState = ScrollState(0)
            val count = mutableIntStateOf(3)
            setContent {
                IntUiTheme {
                    val scrollbarStyle by rememberScrollbarStyle(alwaysVisible = false)

                    VerticallyScrollableContainer(
                        modifier = Modifier.testTag("container").height(200.dp),
                        scrollState = scrollState,
                        style = scrollbarStyle,
                    ) {
                        Column(modifier = Modifier.testTag("column")) {
                            repeat(count.value) {
                                Text("Item $it", modifier = Modifier.size(50.dp, 20.dp).testTag("item-$it"))
                            }
                        }
                    }
                }
            }

            // Check when not scrollable first
            assertFalse(scrollState.canScrollForward)

            onNodeWithTag("container").assertWidthIsEqualTo(50.dp)
            onNodeWithTag("column").assertWidthIsEqualTo(50.dp)
            onNodeWithTag("item-0").assertWidthIsEqualTo(50.dp)

            // Then add items to ensure it's scrollable and check again
            count.value = 100
            mainClock.advanceTimeByFrame()
            assertTrue(scrollState.canScrollForward)

            onNodeWithTag("container").assertWidthIsEqualTo(50.dp)
            onNodeWithTag("column").assertWidthIsEqualTo(50.dp)
            onNodeWithTag("item-0").assertWidthIsEqualTo(50.dp)
        }
    }

    @Test
    fun `horizontal container should make room for the scrollbar when is AlwaysVisible and height is not constrained (macOS only)`() {
        runComposeUiTest {
            assumeTrue(hostOs == OS.MacOS, "The lanes are only reserved on macOS")

            val scrollState = ScrollState(0)
            val count = mutableIntStateOf(3)
            setContent {
                IntUiTheme {
                    val scrollbarStyle by rememberScrollbarStyle(alwaysVisible = true)

                    HorizontallyScrollableContainer(
                        modifier = Modifier.testTag("container").width(200.dp),
                        scrollState = scrollState,
                        style = scrollbarStyle,
                    ) {
                        Row(modifier = Modifier.testTag("column")) {
                            repeat(count.value) {
                                Text("Item $it", modifier = Modifier.size(50.dp, 20.dp).testTag("item-$it"))
                            }
                        }
                    }
                }
            }

            // Check when not scrollable first
            assertFalse(scrollState.canScrollForward)

            onNodeWithTag("container").assertHeightIsEqualTo(20.dp)
            onNodeWithTag("column").assertHeightIsEqualTo(20.dp)
            onNodeWithTag("item-0").assertHeightIsEqualTo(20.dp)

            // Then add items to ensure it's scrollable and check again
            count.value = 100
            mainClock.advanceTimeByFrame()
            assertTrue(scrollState.canScrollForward)

            val scrollbarHeight = ScrollbarVisibility.AlwaysVisible.default().trackThicknessExpanded
            onNodeWithTag("container").assertHeightIsEqualTo(20.dp + scrollbarHeight)
            onNodeWithTag("column").assertHeightIsEqualTo(20.dp)
            onNodeWithTag("item-0").assertHeightIsEqualTo(20.dp)
        }
    }

    @Test
    fun `horizontal container should not make room for the scrollbar when is AlwaysVisible and height is not constrained (Win+Linux)`() {
        runComposeUiTest {
            if (hostOs == OS.MacOS) return@runComposeUiTest

            val scrollState = ScrollState(0)
            val count = mutableIntStateOf(3)
            setContent {
                IntUiTheme {
                    val scrollbarStyle by rememberScrollbarStyle(alwaysVisible = true)

                    HorizontallyScrollableContainer(
                        modifier = Modifier.testTag("container").width(200.dp),
                        scrollState = scrollState,
                        style = scrollbarStyle,
                    ) {
                        Row(modifier = Modifier.testTag("column")) {
                            repeat(count.value) {
                                Text("Item $it", modifier = Modifier.size(50.dp, 20.dp).testTag("item-$it"))
                            }
                        }
                    }
                }
            }

            // Check when not scrollable first
            assertFalse(scrollState.canScrollForward)

            onNodeWithTag("container").assertHeightIsEqualTo(20.dp)
            onNodeWithTag("column").assertHeightIsEqualTo(20.dp)
            onNodeWithTag("item-0").assertHeightIsEqualTo(20.dp)

            // Then add items to ensure it's scrollable and check again
            count.value = 100
            mainClock.advanceTimeByFrame()
            assertTrue(scrollState.canScrollForward)

            onNodeWithTag("container").assertHeightIsEqualTo(20.dp)
            onNodeWithTag("column").assertHeightIsEqualTo(20.dp)
            onNodeWithTag("item-0").assertHeightIsEqualTo(20.dp)
        }
    }

    @Test
    fun `horizontal container should not make room for the scrollbar when is WhenScrolling and height is not constrained`() {
        runComposeUiTest {
            val scrollState = ScrollState(0)
            val count = mutableIntStateOf(3)
            setContent {
                IntUiTheme {
                    val scrollbarStyle by rememberScrollbarStyle(alwaysVisible = false)

                    HorizontallyScrollableContainer(
                        modifier = Modifier.testTag("container").width(200.dp),
                        scrollState = scrollState,
                        style = scrollbarStyle,
                    ) {
                        Row(modifier = Modifier.testTag("column")) {
                            repeat(count.value) {
                                Text("Item $it", modifier = Modifier.size(50.dp, 20.dp).testTag("item-$it"))
                            }
                        }
                    }
                }
            }

            // Check when not scrollable first
            assertFalse(scrollState.canScrollForward)

            onNodeWithTag("container").assertHeightIsEqualTo(20.dp)
            onNodeWithTag("column").assertHeightIsEqualTo(20.dp)
            onNodeWithTag("item-0").assertHeightIsEqualTo(20.dp)

            // Then add items to ensure it's scrollable and check again
            count.value = 100
            mainClock.advanceTimeByFrame()
            assertTrue(scrollState.canScrollForward)

            onNodeWithTag("container").assertHeightIsEqualTo(20.dp)
            onNodeWithTag("column").assertHeightIsEqualTo(20.dp)
            onNodeWithTag("item-0").assertHeightIsEqualTo(20.dp)
        }
    }

    @Test
    fun `non-scrolling vertical container should respect width constraints when is AlwaysVisible`() {
        runComposeUiTest {
            val scrollState = ScrollState(0)
            val itemWidth = mutableIntStateOf(20)
            setContent {
                IntUiTheme {
                    val scrollbarStyle by rememberScrollbarStyle(alwaysVisible = true)

                    VerticallyScrollableContainer(
                        modifier = Modifier.testTag("container").widthIn(min = 30.dp, max = 50.dp).height(200.dp),
                        scrollState = scrollState,
                        style = scrollbarStyle,
                    ) {
                        Column(modifier = Modifier.testTag("column")) {
                            repeat(3) {
                                Text(
                                    "Item $it",
                                    modifier = Modifier.size(itemWidth.value.dp, 20.dp).testTag("item-$it"),
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }
            }

            assertFalse(scrollState.canScrollForward)

            // Start with an item narrower than the minWidth of 30.dp
            onNodeWithTag("container").assertWidthIsEqualTo(30.dp)
            onNodeWithTag("column").assertWidthIsEqualTo(20.dp)
            onNodeWithTag("item-0").assertWidthIsEqualTo(20.dp)

            // Then make the item exactly as wide as the minWidth of 30.dp
            itemWidth.value = 30
            mainClock.advanceTimeByFrame()
            assertFalse(scrollState.canScrollForward)

            onNodeWithTag("container").assertWidthIsEqualTo(30.dp)
            onNodeWithTag("column").assertWidthIsEqualTo(30.dp)
            onNodeWithTag("item-0").assertWidthIsEqualTo(30.dp)

            // Then make the item exactly as wide as the maxWidth of 50.dp
            itemWidth.value = 50
            mainClock.advanceTimeByFrame()
            assertFalse(scrollState.canScrollForward)

            onNodeWithTag("container").assertWidthIsEqualTo(50.dp)
            onNodeWithTag("column").assertWidthIsEqualTo(50.dp)
            onNodeWithTag("item-0").assertWidthIsEqualTo(50.dp)

            // Lastly, make the item wider than the maxWidth of 50.dp
            itemWidth.value = 60
            mainClock.advanceTimeByFrame()
            assertFalse(scrollState.canScrollForward)

            onNodeWithTag("container").assertWidthIsEqualTo(50.dp)
            onNodeWithTag("column").assertWidthIsEqualTo(50.dp)
            onNodeWithTag("item-0").assertWidthIsEqualTo(50.dp)
        }
    }

    @Test
    fun `scrolling vertical container should respect width constraints when is AlwaysVisible (macOS only)`() {
        runComposeUiTest {
            assumeTrue(hostOs == OS.MacOS, "The lanes are only reserved on macOS")

            val scrollState = ScrollState(0)
            val itemWidth = mutableIntStateOf(20)
            setContent {
                IntUiTheme {
                    val scrollbarStyle by rememberScrollbarStyle(alwaysVisible = true)

                    VerticallyScrollableContainer(
                        modifier = Modifier.testTag("container").widthIn(min = 50.dp, max = 150.dp).height(200.dp),
                        scrollState = scrollState,
                        style = scrollbarStyle,
                    ) {
                        Column(modifier = Modifier.testTag("column")) {
                            repeat(100) {
                                Text(
                                    "Item $it",
                                    modifier = Modifier.size(itemWidth.value.dp, 20.dp).testTag("item-$it"),
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }
            }

            assertTrue(scrollState.canScrollForward)

            // Start with an item narrower than the minWidth of 50.dp
            onNodeWithTag("container").assertWidthIsEqualTo(50.dp)
            onNodeWithTag("column").assertWidthIsEqualTo(20.dp)
            onNodeWithTag("item-0").assertWidthIsEqualTo(20.dp)

            // Then make the item exactly as wide as the minWidth of 50.dp
            itemWidth.value = 50
            mainClock.advanceTimeByFrame()
            assertTrue(scrollState.canScrollForward)

            val scrollbarWidth = ScrollbarVisibility.AlwaysVisible.default().trackThicknessExpanded
            onNodeWithTag("container").assertWidthIsEqualTo(50.dp + scrollbarWidth)
            onNodeWithTag("column").assertWidthIsEqualTo(50.dp)
            onNodeWithTag("item-0").assertWidthIsEqualTo(50.dp)

            // Then make the item exactly as wide as the maxWidth of 150.dp
            itemWidth.value = 150
            mainClock.advanceTimeByFrame()
            assertTrue(scrollState.canScrollForward)

            onNodeWithTag("container").assertWidthIsEqualTo(150.dp)
            onNodeWithTag("column").assertWidthIsEqualTo(150.dp - scrollbarWidth)
            onNodeWithTag("item-0").assertWidthIsEqualTo(150.dp - scrollbarWidth)

            // Lastly, make the item wider than the maxWidth of 150.dp
            itemWidth.value = 160
            mainClock.advanceTimeByFrame()
            assertTrue(scrollState.canScrollForward)

            onNodeWithTag("container").assertWidthIsEqualTo(150.dp)
            onNodeWithTag("column").assertWidthIsEqualTo(150.dp - scrollbarWidth)
            onNodeWithTag("item-0").assertWidthIsEqualTo(150.dp - scrollbarWidth)
        }
    }

    @Test
    fun `scrolling vertical container should respect width constraints when is AlwaysVisible (Win+Linux)`() {
        runComposeUiTest {
            if (hostOs == OS.MacOS) return@runComposeUiTest

            val scrollState = ScrollState(0)
            val itemWidth = mutableIntStateOf(20)
            setContent {
                IntUiTheme {
                    val scrollbarStyle by rememberScrollbarStyle(alwaysVisible = true)

                    VerticallyScrollableContainer(
                        modifier = Modifier.testTag("container").widthIn(min = 50.dp, max = 150.dp).height(200.dp),
                        scrollState = scrollState,
                        style = scrollbarStyle,
                    ) {
                        Column(modifier = Modifier.testTag("column")) {
                            repeat(100) {
                                Text(
                                    "Item $it",
                                    modifier = Modifier.size(itemWidth.value.dp, 20.dp).testTag("item-$it"),
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }
            }

            assertTrue(scrollState.canScrollForward)

            // Start with an item narrower than the minWidth of 50.dp
            onNodeWithTag("container").assertWidthIsEqualTo(50.dp)
            onNodeWithTag("column").assertWidthIsEqualTo(20.dp)
            onNodeWithTag("item-0").assertWidthIsEqualTo(20.dp)

            // Then make the item exactly as wide as the minWidth of 50.dp
            itemWidth.value = 50
            mainClock.advanceTimeByFrame()
            assertTrue(scrollState.canScrollForward)

            onNodeWithTag("container").assertWidthIsEqualTo(50.dp)
            onNodeWithTag("column").assertWidthIsEqualTo(50.dp)
            onNodeWithTag("item-0").assertWidthIsEqualTo(50.dp)

            // Then make the item exactly as wide as the maxWidth of 150.dp
            itemWidth.value = 150
            mainClock.advanceTimeByFrame()
            assertTrue(scrollState.canScrollForward)

            onNodeWithTag("container").assertWidthIsEqualTo(150.dp)
            onNodeWithTag("column").assertWidthIsEqualTo(150.dp)
            onNodeWithTag("item-0").assertWidthIsEqualTo(150.dp)

            // Lastly, make the item wider than the maxWidth of 150.dp
            itemWidth.value = 160
            mainClock.advanceTimeByFrame()
            assertTrue(scrollState.canScrollForward)

            onNodeWithTag("container").assertWidthIsEqualTo(150.dp)
            onNodeWithTag("column").assertWidthIsEqualTo(150.dp)
            onNodeWithTag("item-0").assertWidthIsEqualTo(150.dp)
        }
    }

    @Test
    fun `non-scrolling vertical container should respect width constraints when is WhenScrolling`() {
        runComposeUiTest {
            val scrollState = ScrollState(0)
            val itemWidth = mutableIntStateOf(20)
            setContent {
                IntUiTheme {
                    val scrollbarStyle by rememberScrollbarStyle(alwaysVisible = false)

                    VerticallyScrollableContainer(
                        modifier = Modifier.testTag("container").widthIn(min = 30.dp, max = 50.dp).height(200.dp),
                        scrollState = scrollState,
                        style = scrollbarStyle,
                    ) {
                        Column(modifier = Modifier.testTag("column")) {
                            repeat(3) {
                                Text(
                                    "Item $it",
                                    modifier = Modifier.size(itemWidth.value.dp, 20.dp).testTag("item-$it"),
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }
            }

            assertFalse(scrollState.canScrollForward)

            // Start with an item narrower than the minWidth of 30.dp
            onNodeWithTag("container").assertWidthIsEqualTo(30.dp)
            onNodeWithTag("column").assertWidthIsEqualTo(20.dp)
            onNodeWithTag("item-0").assertWidthIsEqualTo(20.dp)

            // Then make the item exactly as wide as the minWidth of 30.dp
            itemWidth.value = 30
            mainClock.advanceTimeByFrame()
            assertFalse(scrollState.canScrollForward)

            onNodeWithTag("container").assertWidthIsEqualTo(30.dp)
            onNodeWithTag("column").assertWidthIsEqualTo(30.dp)
            onNodeWithTag("item-0").assertWidthIsEqualTo(30.dp)

            // Then make the item exactly as wide as the maxWidth of 50.dp
            itemWidth.value = 50
            mainClock.advanceTimeByFrame()
            assertFalse(scrollState.canScrollForward)

            onNodeWithTag("container").assertWidthIsEqualTo(50.dp)
            onNodeWithTag("column").assertWidthIsEqualTo(50.dp)
            onNodeWithTag("item-0").assertWidthIsEqualTo(50.dp)

            // Lastly, make the item wider than the maxWidth of 50.dp
            itemWidth.value = 60
            mainClock.advanceTimeByFrame()
            assertFalse(scrollState.canScrollForward)

            onNodeWithTag("container").assertWidthIsEqualTo(50.dp)
            onNodeWithTag("column").assertWidthIsEqualTo(50.dp)
            onNodeWithTag("item-0").assertWidthIsEqualTo(50.dp)
        }
    }

    @Test
    fun `scrolling vertical container should respect width constraints when is WhenScrolling`() {
        runComposeUiTest {
            val scrollState = ScrollState(0)
            val itemWidth = mutableIntStateOf(20)
            setContent {
                IntUiTheme {
                    val scrollbarStyle by rememberScrollbarStyle(alwaysVisible = false)

                    VerticallyScrollableContainer(
                        modifier = Modifier.testTag("container").widthIn(min = 50.dp, max = 150.dp).height(200.dp),
                        scrollState = scrollState,
                        style = scrollbarStyle,
                    ) {
                        Column(modifier = Modifier.testTag("column")) {
                            repeat(100) {
                                Text(
                                    "Item $it",
                                    modifier = Modifier.size(itemWidth.value.dp, 20.dp).testTag("item-$it"),
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }
            }

            assertTrue(scrollState.canScrollForward)

            // Start with an item narrower than the minWidth of 50.dp
            onNodeWithTag("container").assertWidthIsEqualTo(50.dp)
            onNodeWithTag("column").assertWidthIsEqualTo(20.dp)
            onNodeWithTag("item-0").assertWidthIsEqualTo(20.dp)

            // Then make the item exactly as wide as the minWidth of 50.dp
            itemWidth.value = 50
            mainClock.advanceTimeByFrame()
            assertTrue(scrollState.canScrollForward)

            onNodeWithTag("container").assertWidthIsEqualTo(50.dp)
            onNodeWithTag("column").assertWidthIsEqualTo(50.dp)
            onNodeWithTag("item-0").assertWidthIsEqualTo(50.dp)

            // Then make the item exactly as wide as the maxWidth of 150.dp
            itemWidth.value = 150
            mainClock.advanceTimeByFrame()
            assertTrue(scrollState.canScrollForward)

            onNodeWithTag("container").assertWidthIsEqualTo(150.dp)
            onNodeWithTag("column").assertWidthIsEqualTo(150.dp)
            onNodeWithTag("item-0").assertWidthIsEqualTo(150.dp)

            // Lastly, make the item wider than the maxWidth of 150.dp
            itemWidth.value = 160
            mainClock.advanceTimeByFrame()
            assertTrue(scrollState.canScrollForward)

            onNodeWithTag("container").assertWidthIsEqualTo(150.dp)
            onNodeWithTag("column").assertWidthIsEqualTo(150.dp)
            onNodeWithTag("item-0").assertWidthIsEqualTo(150.dp)
        }
    }

    @Test
    fun `non-scrolling horizontal container should respect height constraints when is AlwaysVisible`() {
        runComposeUiTest {
            val scrollState = ScrollState(0)
            val itemHeight = mutableIntStateOf(20)
            setContent {
                IntUiTheme {
                    val scrollbarStyle by rememberScrollbarStyle(alwaysVisible = true)

                    HorizontallyScrollableContainer(
                        modifier = Modifier.testTag("container").width(200.dp).heightIn(min = 30.dp, max = 50.dp),
                        scrollState = scrollState,
                        style = scrollbarStyle,
                    ) {
                        Row(modifier = Modifier.testTag("row")) {
                            repeat(3) {
                                Text(
                                    "Item $it",
                                    modifier = Modifier.size(20.dp, itemHeight.value.dp).testTag("item-$it"),
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }
            }

            assertFalse(scrollState.canScrollForward)

            // Start with an item shorter than the minHeight of 30.dp
            onNodeWithTag("container").assertHeightIsEqualTo(30.dp)
            onNodeWithTag("row").assertHeightIsEqualTo(20.dp)
            onNodeWithTag("item-0").assertHeightIsEqualTo(20.dp)

            // Then make the item exactly as wide as the minHeight of 30.dp
            itemHeight.value = 30
            mainClock.advanceTimeByFrame()
            assertFalse(scrollState.canScrollForward)

            onNodeWithTag("container").assertHeightIsEqualTo(30.dp)
            onNodeWithTag("row").assertHeightIsEqualTo(30.dp)
            onNodeWithTag("item-0").assertHeightIsEqualTo(30.dp)

            // Then make the item exactly as wide as the maxHeight of 50.dp
            itemHeight.value = 50
            mainClock.advanceTimeByFrame()
            assertFalse(scrollState.canScrollForward)

            onNodeWithTag("container").assertHeightIsEqualTo(50.dp)
            onNodeWithTag("row").assertHeightIsEqualTo(50.dp)
            onNodeWithTag("item-0").assertHeightIsEqualTo(50.dp)

            // Lastly, make the item taller than the maxHeight of 50.dp
            itemHeight.value = 60
            mainClock.advanceTimeByFrame()
            assertFalse(scrollState.canScrollForward)

            onNodeWithTag("container").assertHeightIsEqualTo(50.dp)
            onNodeWithTag("row").assertHeightIsEqualTo(50.dp)
            onNodeWithTag("item-0").assertHeightIsEqualTo(50.dp)
        }
    }

    @Test
    fun `scrolling horizontal container should respect height constraints when is AlwaysVisible (macOS only)`() {
        runComposeUiTest {
            assumeTrue(hostOs == OS.MacOS, "The lanes are only reserved on macOS")

            val scrollState = ScrollState(0)
            val itemHeight = mutableIntStateOf(20)
            setContent {
                IntUiTheme {
                    val scrollbarStyle by rememberScrollbarStyle(alwaysVisible = true)

                    HorizontallyScrollableContainer(
                        modifier = Modifier.testTag("container").width(200.dp).heightIn(min = 50.dp, max = 150.dp),
                        scrollState = scrollState,
                        style = scrollbarStyle,
                    ) {
                        Row(modifier = Modifier.testTag("row")) {
                            repeat(100) {
                                Text(
                                    "Item $it",
                                    modifier = Modifier.size(20.dp, itemHeight.value.dp).testTag("item-$it"),
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }
            }

            assertTrue(scrollState.canScrollForward)

            // Start with an item shorter than the minHeight of 50.dp
            onNodeWithTag("container").assertHeightIsEqualTo(50.dp)
            onNodeWithTag("row").assertHeightIsEqualTo(20.dp)
            onNodeWithTag("item-0").assertHeightIsEqualTo(20.dp)

            // Then make the item exactly as wide as the minHeight of 50.dp
            itemHeight.value = 50
            mainClock.advanceTimeByFrame()
            assertTrue(scrollState.canScrollForward)

            val scrollbarHeight = ScrollbarVisibility.AlwaysVisible.default().trackThicknessExpanded
            onNodeWithTag("container").assertHeightIsEqualTo(50.dp + scrollbarHeight)
            onNodeWithTag("row").assertHeightIsEqualTo(50.dp)
            onNodeWithTag("item-0").assertHeightIsEqualTo(50.dp)

            // Then make the item exactly as wide as the maxHeight of 150.dp
            itemHeight.value = 150
            mainClock.advanceTimeByFrame()
            assertTrue(scrollState.canScrollForward)

            onNodeWithTag("container").assertHeightIsEqualTo(150.dp)
            onNodeWithTag("row").assertHeightIsEqualTo(150.dp - scrollbarHeight)
            onNodeWithTag("item-0").assertHeightIsEqualTo(150.dp - scrollbarHeight)

            // Lastly, make the item taller than the maxHeight of 150.dp
            itemHeight.value = 160
            mainClock.advanceTimeByFrame()
            assertTrue(scrollState.canScrollForward)

            onNodeWithTag("container").assertHeightIsEqualTo(150.dp)
            onNodeWithTag("row").assertHeightIsEqualTo(150.dp - scrollbarHeight)
            onNodeWithTag("item-0").assertHeightIsEqualTo(150.dp - scrollbarHeight)
        }
    }

    @Test
    fun `scrolling horizontal container should respect height constraints when is AlwaysVisible (Win+Linux)`() {
        runComposeUiTest {
            if (hostOs == OS.MacOS) return@runComposeUiTest

            val scrollState = ScrollState(0)
            val itemHeight = mutableIntStateOf(20)
            setContent {
                IntUiTheme {
                    val scrollbarStyle by rememberScrollbarStyle(alwaysVisible = true)

                    HorizontallyScrollableContainer(
                        modifier = Modifier.testTag("container").width(200.dp).heightIn(min = 50.dp, max = 150.dp),
                        scrollState = scrollState,
                        style = scrollbarStyle,
                    ) {
                        Row(modifier = Modifier.testTag("row")) {
                            repeat(100) {
                                Text(
                                    "Item $it",
                                    modifier = Modifier.size(20.dp, itemHeight.value.dp).testTag("item-$it"),
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }
            }

            assertTrue(scrollState.canScrollForward)

            // Start with an item shorter than the minHeight of 50.dp
            onNodeWithTag("container").assertHeightIsEqualTo(50.dp)
            onNodeWithTag("row").assertHeightIsEqualTo(20.dp)
            onNodeWithTag("item-0").assertHeightIsEqualTo(20.dp)

            // Then make the item exactly as wide as the minHeight of 50.dp
            itemHeight.value = 50
            mainClock.advanceTimeByFrame()
            assertTrue(scrollState.canScrollForward)

            onNodeWithTag("container").assertHeightIsEqualTo(50.dp)
            onNodeWithTag("row").assertHeightIsEqualTo(50.dp)
            onNodeWithTag("item-0").assertHeightIsEqualTo(50.dp)

            // Then make the item exactly as wide as the maxHeight of 150.dp
            itemHeight.value = 150
            mainClock.advanceTimeByFrame()
            assertTrue(scrollState.canScrollForward)

            onNodeWithTag("container").assertHeightIsEqualTo(150.dp)
            onNodeWithTag("row").assertHeightIsEqualTo(150.dp)
            onNodeWithTag("item-0").assertHeightIsEqualTo(150.dp)

            // Lastly, make the item taller than the maxHeight of 150.dp
            itemHeight.value = 160
            mainClock.advanceTimeByFrame()
            assertTrue(scrollState.canScrollForward)

            onNodeWithTag("container").assertHeightIsEqualTo(150.dp)
            onNodeWithTag("row").assertHeightIsEqualTo(150.dp)
            onNodeWithTag("item-0").assertHeightIsEqualTo(150.dp)
        }
    }

    @Test
    fun `non-scrolling horizontal container should respect height constraints when is WhenScrolling`() {
        runComposeUiTest {
            val scrollState = ScrollState(0)
            val itemHeight = mutableIntStateOf(20)
            setContent {
                IntUiTheme {
                    val scrollbarStyle by rememberScrollbarStyle(alwaysVisible = false)

                    HorizontallyScrollableContainer(
                        modifier = Modifier.testTag("container").width(200.dp).heightIn(min = 30.dp, max = 50.dp),
                        scrollState = scrollState,
                        style = scrollbarStyle,
                    ) {
                        Row(modifier = Modifier.testTag("row")) {
                            repeat(3) {
                                Text(
                                    "Item $it",
                                    modifier = Modifier.size(20.dp, itemHeight.value.dp).testTag("item-$it"),
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }
            }

            assertFalse(scrollState.canScrollForward)

            // Start with an item shorter than the minHeight of 30.dp
            onNodeWithTag("container").assertHeightIsEqualTo(30.dp)
            onNodeWithTag("row").assertHeightIsEqualTo(20.dp)
            onNodeWithTag("item-0").assertHeightIsEqualTo(20.dp)

            // Then make the item exactly as wide as the minHeight of 30.dp
            itemHeight.value = 30
            mainClock.advanceTimeByFrame()
            assertFalse(scrollState.canScrollForward)

            onNodeWithTag("container").assertHeightIsEqualTo(30.dp)
            onNodeWithTag("row").assertHeightIsEqualTo(30.dp)
            onNodeWithTag("item-0").assertHeightIsEqualTo(30.dp)

            // Then make the item exactly as wide as the maxHeight of 50.dp
            itemHeight.value = 50
            mainClock.advanceTimeByFrame()
            assertFalse(scrollState.canScrollForward)

            onNodeWithTag("container").assertHeightIsEqualTo(50.dp)
            onNodeWithTag("row").assertHeightIsEqualTo(50.dp)
            onNodeWithTag("item-0").assertHeightIsEqualTo(50.dp)

            // Lastly, make the item taller than the maxHeight of 50.dp
            itemHeight.value = 60
            mainClock.advanceTimeByFrame()
            assertFalse(scrollState.canScrollForward)

            onNodeWithTag("container").assertHeightIsEqualTo(50.dp)
            onNodeWithTag("row").assertHeightIsEqualTo(50.dp)
            onNodeWithTag("item-0").assertHeightIsEqualTo(50.dp)
        }
    }

    @Test
    fun `scrolling horizontal container should respect height constraints when is WhenScrolling`() {
        runComposeUiTest {
            val scrollState = ScrollState(0)
            val itemHeight = mutableIntStateOf(20)
            setContent {
                IntUiTheme {
                    val scrollbarStyle by rememberScrollbarStyle(alwaysVisible = false)

                    HorizontallyScrollableContainer(
                        modifier = Modifier.testTag("container").width(200.dp).heightIn(min = 50.dp, max = 150.dp),
                        scrollState = scrollState,
                        style = scrollbarStyle,
                    ) {
                        Row(modifier = Modifier.testTag("row")) {
                            repeat(100) {
                                Text(
                                    "Item $it",
                                    modifier = Modifier.size(20.dp, itemHeight.value.dp).testTag("item-$it"),
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }
            }

            assertTrue(scrollState.canScrollForward)

            // Start with an item shorter than the minHeight of 50.dp
            onNodeWithTag("container").assertHeightIsEqualTo(50.dp)
            onNodeWithTag("row").assertHeightIsEqualTo(20.dp)
            onNodeWithTag("item-0").assertHeightIsEqualTo(20.dp)

            // Then make the item exactly as wide as the minHeight of 50.dp
            itemHeight.value = 50
            mainClock.advanceTimeByFrame()
            assertTrue(scrollState.canScrollForward)

            onNodeWithTag("container").assertHeightIsEqualTo(50.dp)
            onNodeWithTag("row").assertHeightIsEqualTo(50.dp)
            onNodeWithTag("item-0").assertHeightIsEqualTo(50.dp)

            // Then make the item exactly as wide as the maxHeight of 150.dp
            itemHeight.value = 150
            mainClock.advanceTimeByFrame()
            assertTrue(scrollState.canScrollForward)

            onNodeWithTag("container").assertHeightIsEqualTo(150.dp)
            onNodeWithTag("row").assertHeightIsEqualTo(150.dp)
            onNodeWithTag("item-0").assertHeightIsEqualTo(150.dp)

            // Lastly, make the item taller than the maxHeight of 150.dp
            itemHeight.value = 160
            mainClock.advanceTimeByFrame()
            assertTrue(scrollState.canScrollForward)

            onNodeWithTag("container").assertHeightIsEqualTo(150.dp)
            onNodeWithTag("row").assertHeightIsEqualTo(150.dp)
            onNodeWithTag("item-0").assertHeightIsEqualTo(150.dp)
        }
    }

    @Test
    fun `minWidth smaller than scrollbar width should not crash`() {
        runComposeUiTest {
            setContent {
                IntUiTheme {
                    ForceConstraints(
                        Constraints(
                            minWidth = 8, // minWidth = 8px < scrollbarWidth (14px)
                            maxWidth = 36,
                            minHeight = 0,
                            maxHeight = 300,
                        ),
                        content = {
                            VerticallyScrollableContainer(style = alwaysVisibleScrollbarStyle()) {
                                Text("minWidth: 8px < scrollbar ~14px")
                            }
                        },
                    )
                }
            }

            waitForIdle()
        }
    }

    @Test
    fun `minHeight smaller than scrollbar height should not crash`() {
        runComposeUiTest {
            setContent {
                IntUiTheme {
                    ForceConstraints(
                        Constraints(
                            minWidth = 0,
                            maxWidth = 600,
                            minHeight = 8, // minHeight = 8px < scrollbarHeight
                            maxHeight = 36,
                        ),
                        content = {
                            HorizontallyScrollableContainer(style = alwaysVisibleScrollbarStyle()) {
                                Text("minHeight: 8px < scrollbar ~14px")
                            }
                        },
                    )
                }
            }

            waitForIdle()
        }
    }

    @Test
    fun `maxWidth smaller than scrollbar width should not crash`() {
        runComposeUiTest {
            setContent {
                IntUiTheme {
                    // Use Layout to explicitly force minWidth > 0
                    ForceConstraints(
                        Constraints(
                            minWidth = 1,
                            maxWidth = 8, // maxWidth = 8px < scrollbarWidth (14px)
                            minHeight = 0,
                            maxHeight = 300,
                        ),
                        content = {
                            VerticallyScrollableContainer(style = alwaysVisibleScrollbarStyle()) {
                                Text("minWidth: 8px < scrollbar ~14px")
                            }
                        },
                    )
                }
            }

            waitForIdle()
        }
    }

    @Test
    fun `maxHeight smaller than scrollbar height should not crash`() {
        runComposeUiTest {
            setContent {
                IntUiTheme {
                    ForceConstraints(
                        Constraints(
                            minWidth = 0,
                            maxWidth = 600,
                            minHeight = 3,
                            maxHeight = 8, // maxHeight = 8px < scrollbarHeight
                        ),
                        content = {
                            HorizontallyScrollableContainer(style = alwaysVisibleScrollbarStyle()) {
                                Text("minHeight: 8px < scrollbar ~14px")
                            }
                        },
                    )
                }
            }

            waitForIdle()
        }
    }

    @Test
    fun `both minWidth and minHeight smaller than scrollbar should not crash`() {
        runComposeUiTest {
            setContent {
                IntUiTheme {
                    ForceConstraints(
                        Constraints(
                            minWidth = 8, // minWidth = 8px < scrollbarWidth (14px)
                            maxWidth = 36,
                            minHeight = 8, // minHeight = 8px < scrollbarHeight
                            maxHeight = 36,
                        ),
                        content = {
                            VerticallyScrollableContainer(style = alwaysVisibleScrollbarStyle()) {
                                Text("Both min dimensions < scrollbar")
                            }
                        },
                    )
                }
            }

            waitForIdle()
        }
    }

    @Test
    fun `both maxWidth and maxHeight smaller than scrollbar should not crash`() {
        runComposeUiTest {
            setContent {
                IntUiTheme {
                    ForceConstraints(
                        Constraints(
                            minWidth = 2,
                            maxWidth = 8, // maxWidth = 8px < scrollbarWidth (14px)
                            minHeight = 2,
                            maxHeight = 8, // maxHeight = 8px < scrollbarHeight
                        ),
                        content = {
                            VerticallyScrollableContainer(style = alwaysVisibleScrollbarStyle()) {
                                Text("Both min dimensions < scrollbar")
                            }
                        },
                    )
                }
            }

            waitForIdle()
        }
    }

    @Test
    fun `zero-size constraints should not crash`() {
        runComposeUiTest {
            setContent {
                IntUiTheme {
                    ForceConstraints(
                        Constraints(minWidth = 0, maxWidth = 0, minHeight = 0, maxHeight = 0),
                        content = {
                            VerticallyScrollableContainer(style = alwaysVisibleScrollbarStyle()) {
                                Text("Both min dimensions < scrollbar")
                            }
                        },
                    )
                }
            }

            waitForIdle()
        }
    }

    @Test
    fun `forced tiny constraints through custom layout should not crash`() {
        runComposeUiTest {
            setContent {
                IntUiTheme {
                    ForceConstraints(
                        Constraints(minWidth = 5, maxWidth = 12, minHeight = 5, maxHeight = 12),
                        content = {
                            VerticallyScrollableContainer(style = alwaysVisibleScrollbarStyle()) {
                                Text("Forced tiny constraints")
                            }
                        },
                    )
                }
            }

            waitForIdle()
        }
    }

    @Test
    fun `normal size constraints should still work correctly`() {
        runComposeUiTest {
            setContent {
                IntUiTheme {
                    ForceConstraints(
                        Constraints(minWidth = 200, maxWidth = 400, minHeight = 200, maxHeight = 300),
                        content = {
                            VerticallyScrollableContainer(style = alwaysVisibleScrollbarStyle()) {
                                Text("Both min dimensions < scrollbar")
                            }
                        },
                    )
                }
            }

            waitForIdle()
        }
    }

    @Test
    fun `vertical container inside column with IntrinsicSize Max does not crash`() {
        runComposeUiTest {
            setContent {
                IntUiTheme {
                    Column(Modifier.width(IntrinsicSize.Max).height(300.dp)) {
                        VerticallyScrollableContainer { Column { repeat(50) { Text("Item $it") } } }
                    }
                }
            }
            waitForIdle()
        }
    }

    @Test
    fun `horizontal container inside row with IntrinsicSize Max does not crash`() {
        runComposeUiTest {
            setContent {
                IntUiTheme {
                    Row(Modifier.height(IntrinsicSize.Max).width(300.dp)) {
                        HorizontallyScrollableContainer(scrollState = rememberScrollState()) {
                            Row { repeat(50) { Text("Item $it") } }
                        }
                    }
                }
            }
            waitForIdle()
        }
    }

    @Test
    fun `vertical container reports content intrinsic width inside IntrinsicSize Max column`() {
        runComposeUiTest {
            setContent {
                IntUiTheme {
                    val style by rememberScrollbarStyle(alwaysVisible = false)
                    Column(Modifier.width(IntrinsicSize.Max)) {
                        VerticallyScrollableContainer(
                            modifier = Modifier.height(300.dp).testTag("container"),
                            style = style,
                        ) {
                            Spacer(Modifier.requiredWidth(100.dp).height(1.dp))
                        }
                    }
                }
            }
            onNodeWithTag("container").assertWidthIsEqualTo(100.dp)
        }
    }

    @Test
    fun `IntrinsicSize Max column is wide enough to fit vertical container with AlwaysVisible scrollbar(macOs only)`() {
        runComposeUiTest {
            assumeTrue(hostOs == OS.MacOS, "The lanes are only reserved on macOS")

            setContent {
                IntUiTheme {
                    val style = alwaysVisibleScrollbarStyle()
                    // Tag the Column: its width is what IntrinsicSize.Max resolves to. The container's
                    // own layout width may be smaller (content only) when canScroll = false, but the
                    // column must still reserve space for the scrollbar track.
                    Column(Modifier.width(IntrinsicSize.Max).testTag("column")) {
                        VerticallyScrollableContainer(modifier = Modifier.height(300.dp), style = style) {
                            Spacer(Modifier.requiredWidth(100.dp).height(1.dp))
                        }
                    }
                }
            }
            val scrollbarWidth = ScrollbarVisibility.AlwaysVisible.default().trackThicknessExpanded
            onNodeWithTag("column").assertWidthIsEqualTo(100.dp + scrollbarWidth)
        }
    }

    @Test
    fun `horizontal container reports content intrinsic height inside IntrinsicSize Max row`() {
        runComposeUiTest {
            setContent {
                IntUiTheme {
                    val style by rememberScrollbarStyle(alwaysVisible = false)
                    Row(Modifier.height(IntrinsicSize.Max)) {
                        HorizontallyScrollableContainer(
                            scrollState = rememberScrollState(),
                            modifier = Modifier.width(300.dp).testTag("container"),
                            style = style,
                        ) {
                            Spacer(Modifier.width(1.dp).height(100.dp))
                        }
                    }
                }
            }
            onNodeWithTag("container").assertHeightIsEqualTo(100.dp)
        }
    }

    @Test
    fun `vertical container inside IntrinsicSize Max column with bounded height still allows scrolling`() {
        runComposeUiTest {
            val scrollState = ScrollState(0)
            setContent {
                IntUiTheme {
                    Column(Modifier.width(IntrinsicSize.Max).height(300.dp)) {
                        VerticallyScrollableContainer(scrollState = scrollState) {
                            Column { repeat(100) { Text("Item $it") } }
                        }
                    }
                }
            }
            assertTrue(scrollState.canScrollForward)
        }
    }

    @Test
    fun `horizontal container inside IntrinsicSize Max row with bounded width still allows scrolling`() {
        runComposeUiTest {
            val scrollState = ScrollState(0)
            setContent {
                IntUiTheme {
                    Row(Modifier.height(IntrinsicSize.Max).width(300.dp)) {
                        HorizontallyScrollableContainer(scrollState = scrollState) {
                            Row { repeat(100) { Text("Item $it") } }
                        }
                    }
                }
            }
            assertTrue(scrollState.canScrollForward)
        }
    }

    @Test
    fun `vertical container inside column with IntrinsicSize Min does not crash`() {
        runComposeUiTest {
            setContent {
                IntUiTheme {
                    Column(Modifier.width(IntrinsicSize.Min).height(300.dp)) {
                        VerticallyScrollableContainer { Column { repeat(50) { Text("Item $it") } } }
                    }
                }
            }
            waitForIdle()
        }
    }

    @Test
    fun `horizontal container inside row with IntrinsicSize Min does not crash`() {
        runComposeUiTest {
            setContent {
                IntUiTheme {
                    Row(Modifier.height(IntrinsicSize.Min).width(300.dp)) {
                        HorizontallyScrollableContainer(scrollState = rememberScrollState()) {
                            Row { repeat(50) { Text("Item $it") } }
                        }
                    }
                }
            }
            waitForIdle()
        }
    }

    @Test
    fun `vertical container reports content intrinsic width inside IntrinsicSize Min column`() {
        runComposeUiTest {
            setContent {
                IntUiTheme {
                    val style by rememberScrollbarStyle(alwaysVisible = false)
                    Column(Modifier.width(IntrinsicSize.Min)) {
                        VerticallyScrollableContainer(
                            modifier = Modifier.height(300.dp).testTag("container"),
                            style = style,
                        ) {
                            Spacer(Modifier.requiredWidth(100.dp).height(1.dp))
                        }
                    }
                }
            }
            onNodeWithTag("container").assertWidthIsEqualTo(100.dp)
        }
    }

    @Test
    fun `IntrinsicSize Min column is wide enough to fit vertical container with AlwaysVisible scrollbar (macOs only)`() {
        runComposeUiTest {
            assumeTrue(hostOs == OS.MacOS, "The lanes are only reserved on macOS")

            setContent {
                IntUiTheme {
                    val style = alwaysVisibleScrollbarStyle()
                    Column(Modifier.width(IntrinsicSize.Min).testTag("column")) {
                        VerticallyScrollableContainer(modifier = Modifier.height(300.dp), style = style) {
                            Spacer(Modifier.requiredWidth(100.dp).height(1.dp))
                        }
                    }
                }
            }
            val scrollbarWidth = ScrollbarVisibility.AlwaysVisible.default().trackThicknessExpanded
            onNodeWithTag("column").assertWidthIsEqualTo(100.dp + scrollbarWidth)
        }
    }

    @Test
    fun `horizontal container reports content intrinsic height inside IntrinsicSize Min row`() {
        runComposeUiTest {
            setContent {
                IntUiTheme {
                    val style by rememberScrollbarStyle(alwaysVisible = false)
                    Row(Modifier.height(IntrinsicSize.Min)) {
                        HorizontallyScrollableContainer(
                            scrollState = rememberScrollState(),
                            modifier = Modifier.width(300.dp).testTag("container"),
                            style = style,
                        ) {
                            Spacer(Modifier.width(1.dp).height(100.dp))
                        }
                    }
                }
            }
            onNodeWithTag("container").assertHeightIsEqualTo(100.dp)
        }
    }

    @Test
    fun `horizontal container reports no intrinsic width inside IntrinsicSize Max column`() {
        runComposeUiTest {
            setContent {
                IntUiTheme {
                    val style by rememberScrollbarStyle(alwaysVisible = false)
                    Column(Modifier.width(IntrinsicSize.Max).testTag("column")) {
                        Spacer(Modifier.width(50.dp).height(1.dp))
                        HorizontallyScrollableContainer(
                            scrollState = rememberScrollState(),
                            modifier = Modifier.height(100.dp),
                            style = style,
                        ) {
                            Spacer(Modifier.requiredWidth(300.dp).height(1.dp))
                        }
                    }
                }
            }
            onNodeWithTag("column").assertWidthIsEqualTo(50.dp)
        }
    }

    @Test
    fun `horizontal container reports no intrinsic width inside IntrinsicSize Min column`() {
        runComposeUiTest {
            setContent {
                IntUiTheme {
                    val style by rememberScrollbarStyle(alwaysVisible = false)
                    Column(Modifier.width(IntrinsicSize.Min).testTag("column")) {
                        Spacer(Modifier.width(50.dp).height(1.dp))
                        HorizontallyScrollableContainer(
                            scrollState = rememberScrollState(),
                            modifier = Modifier.height(100.dp),
                            style = style,
                        ) {
                            Spacer(Modifier.requiredWidth(300.dp).height(1.dp))
                        }
                    }
                }
            }
            onNodeWithTag("column").assertWidthIsEqualTo(50.dp)
        }
    }

    @Test
    fun `IntrinsicSize Min row is tall enough to fit horizontal container with AlwaysVisible scrollbar (macOs only)`() {
        runComposeUiTest {
            assumeTrue(hostOs == OS.MacOS, "The lanes are only reserved on macOS")

            setContent {
                IntUiTheme {
                    val style = alwaysVisibleScrollbarStyle()
                    Row(Modifier.height(IntrinsicSize.Min).testTag("row")) {
                        HorizontallyScrollableContainer(
                            scrollState = rememberScrollState(),
                            modifier = Modifier.width(300.dp),
                            style = style,
                        ) {
                            Spacer(Modifier.width(1.dp).height(100.dp))
                        }
                    }
                }
            }
            val scrollbarHeight = ScrollbarVisibility.AlwaysVisible.default().trackThicknessExpanded
            onNodeWithTag("row").assertHeightIsEqualTo(100.dp + scrollbarHeight)
        }
    }

    @Test
    fun `vertical container throws when nested inside vertically scrollable parent`() {
        runComposeUiTest {
            assertFailsWith<IllegalStateException> {
                setContent {
                    IntUiTheme {
                        Box(Modifier.verticalScroll(rememberScrollState())) {
                            VerticallyScrollableContainer(modifier = Modifier.fillMaxWidth()) { Text("content") }
                        }
                    }
                }
                waitForIdle()
            }
        }
    }

    @Test
    fun `horizontal container throws when nested inside horizontally scrollable parent`() {
        runComposeUiTest {
            assertFailsWith<IllegalStateException> {
                setContent {
                    IntUiTheme {
                        Box(Modifier.horizontalScroll(rememberScrollState())) {
                            HorizontallyScrollableContainer(
                                scrollState = rememberScrollState(),
                                modifier = Modifier.fillMaxHeight(),
                            ) {
                                Text("content")
                            }
                        }
                    }
                }
                waitForIdle()
            }
        }
    }

    @Test
    fun `vertical container throws when height is unbounded via ForceConstraints`() {
        runComposeUiTest {
            assertFailsWith<IllegalStateException> {
                setContent {
                    IntUiTheme {
                        ForceConstraints(Constraints(maxWidth = 400, maxHeight = Constraints.Infinity)) {
                            VerticallyScrollableContainer { Text("content") }
                        }
                    }
                }
                waitForIdle()
            }
        }
    }

    @Test
    fun `horizontal container throws when width is unbounded via ForceConstraints`() {
        runComposeUiTest {
            assertFailsWith<IllegalStateException> {
                setContent {
                    IntUiTheme {
                        ForceConstraints(Constraints(maxWidth = Constraints.Infinity, maxHeight = 400)) {
                            HorizontallyScrollableContainer(scrollState = rememberScrollState()) { Text("content") }
                        }
                    }
                }
                waitForIdle()
            }
        }
    }

    @Test
    fun `vertical container exception message mentions component name and cause`() {
        runComposeUiTest {
            val exception =
                assertFailsWith<IllegalStateException> {
                    setContent {
                        IntUiTheme {
                            ForceConstraints(Constraints(maxWidth = 400, maxHeight = Constraints.Infinity)) {
                                VerticallyScrollableContainer { Text("content") }
                            }
                        }
                    }
                    waitForIdle()
                }
            assertTrue(exception.message!!.contains("VerticallyScrollableContainer"))
            assertTrue(exception.message!!.contains("unbounded"))
        }
    }

    @Test
    fun `horizontal container exception message mentions component name and cause`() {
        runComposeUiTest {
            val exception =
                assertFailsWith<IllegalStateException> {
                    setContent {
                        IntUiTheme {
                            ForceConstraints(Constraints(maxWidth = Constraints.Infinity, maxHeight = 400)) {
                                HorizontallyScrollableContainer(scrollState = rememberScrollState()) { Text("content") }
                            }
                        }
                    }
                    waitForIdle()
                }
            assertTrue(exception.message!!.contains("HorizontallyScrollableContainer"))
            assertTrue(exception.message!!.contains("unbounded"))
        }
    }

    @Composable
    private fun rememberScrollbarStyle(
        alwaysVisible: Boolean,
        baseStyle: ScrollbarStyle = JewelTheme.scrollbarStyle,
        clickBehavior: TrackClickBehavior = baseStyle.trackClickBehavior,
        alwaysVisibleScrollbarVisibility: ScrollbarVisibility = ScrollbarVisibility.AlwaysVisible.default(),
        whenScrollingScrollbarVisibility: ScrollbarVisibility = ScrollbarVisibility.WhenScrolling.default(),
    ) =
        rememberUpdatedState(
            if (alwaysVisible) {
                ScrollbarStyle(
                    colors = baseStyle.colors,
                    metrics = baseStyle.metrics,
                    trackClickBehavior = clickBehavior,
                    scrollbarVisibility = alwaysVisibleScrollbarVisibility,
                )
            } else {
                ScrollbarStyle(
                    colors = baseStyle.colors,
                    metrics = baseStyle.metrics,
                    trackClickBehavior = clickBehavior,
                    scrollbarVisibility = whenScrollingScrollbarVisibility,
                )
            }
        )

    @Suppress("SpellCheckingInspection")
    private val loremIpsum =
        """
        Lorem ipsum dolor sit amet, consectetur adipiscing elit.
        Sed auctor, neque in accumsan vehicula, enim purus vestibulum odio, non tristique dolor quam vel ipsum. 
        Proin egestas, orci id hendrerit bibendum, nisl neque imperdiet nisl, a euismod nibh diam nec lectus. 
        Duis euismod, quam nec aliquam iaculis, dolor lorem bibendum turpis, vel malesuada augue sapien vel mi. 
        Quisque ut facilisis nibh. Maecenas euismod hendrerit sem, ac scelerisque odio auctor nec. 
        Sed sit amet consequat eros. Donec nisl tellus, accumsan nec ligula in, eleifend sodales sem. 
        Sed malesuada, nulla ac eleifend fermentum, nibh mi consequat quam, quis convallis lacus nunc eu dui. 
        Pellentesque eget enim quis orci porttitor consequat sed sed quam. 
        Sed aliquam, nisl et lacinia lacinia, diam nunc laoreet nisi, sit amet consectetur dolor lorem et sem. 
        Duis ultricies, mauris in aliquam interdum, orci nulla finibus massa, a tristique urna sapien vel quam. 
        Sed nec sapien nec dui rhoncus bibendum. Sed blandit bibendum libero.
        """
            .trimIndent()

    @Composable
    fun ForceConstraints(constraints: Constraints, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
        // Use Layout to explicitly force minWidth/minHeight > 0
        Layout(content, modifier) { measurables, _ ->
            val placeable = measurables.first().measure(constraints)
            layout(placeable.width, placeable.height) { placeable.place(0, 0) }
        }
    }

    @Composable
    private fun alwaysVisibleScrollbarStyle(): ScrollbarStyle {
        val alwaysVisibleConfig =
            ScrollbarVisibility.AlwaysVisible(
                trackThickness = 14.dp, // Important!
                trackPadding = PaddingValues(2.dp),
                trackPaddingWithBorder = PaddingValues(2.dp),
                thumbColorAnimationDuration = Duration.ZERO,
                trackColorAnimationDuration = Duration.ZERO,
                scrollbarBackgroundColorLight = Color.Transparent,
                scrollbarBackgroundColorDark = Color.Transparent,
            )

        return ScrollbarStyle(
            colors = JewelTheme.scrollbarStyle.colors,
            metrics = JewelTheme.scrollbarStyle.metrics,
            trackClickBehavior = JewelTheme.scrollbarStyle.trackClickBehavior,
            scrollbarVisibility = alwaysVisibleConfig,
        )
    }
}
