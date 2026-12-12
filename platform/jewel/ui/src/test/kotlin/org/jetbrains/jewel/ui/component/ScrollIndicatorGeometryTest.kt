// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.jewel.ui.component

import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.time.Duration
import org.jetbrains.jewel.ui.component.styling.ScrollbarColors
import org.jetbrains.jewel.ui.component.styling.ScrollbarMetrics
import org.jetbrains.jewel.ui.component.styling.ScrollbarStyle
import org.jetbrains.jewel.ui.component.styling.ScrollbarVisibility
import org.jetbrains.jewel.ui.component.styling.TrackClickBehavior
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

public class ScrollIndicatorGeometryTest {
    @Test
    public fun `reserves a lane only for always-visible scrollbars on macOS`() {
        val style = scrollbarStyle(alwaysVisible(trackThicknessExpanded = 14.dp))

        assertEquals(14.dp, scrollIndicatorReservedThickness(style, isMacOs = true, canScroll = true))
        assertEquals(0.dp, scrollIndicatorReservedThickness(style, isMacOs = true, canScroll = false))
        // Windows and Linux always overlay, so there is nothing to reserve there.
        assertEquals(0.dp, scrollIndicatorReservedThickness(style, isMacOs = false, canScroll = true))
    }

    @Test
    public fun `horizontal main-axis padding follows start and end in RTL`() {
        val padding = PaddingValues(start = 4.dp, top = 1.dp, end = 10.dp, bottom = 2.dp)

        assertEquals(4.dp, padding.mainAxisStartPadding(Orientation.Horizontal, LayoutDirection.Ltr))
        assertEquals(10.dp, padding.mainAxisEndPadding(Orientation.Horizontal, LayoutDirection.Ltr))
        assertEquals(4.dp, padding.mainAxisStartPadding(Orientation.Horizontal, LayoutDirection.Rtl))
        assertEquals(10.dp, padding.mainAxisEndPadding(Orientation.Horizontal, LayoutDirection.Rtl))
    }

    @Test
    public fun `reserves nothing for scrollbars that only show while scrolling`() {
        val style = scrollbarStyle(whenScrolling())

        assertEquals(0.dp, scrollIndicatorReservedThickness(style, isMacOs = true))
        assertEquals(0.dp, scrollIndicatorReservedThickness(style, isMacOs = false))
    }

    @Test
    public fun `maps scroll position to a proportional thumb`() {
        val geometry = ScrollIndicatorGeometry(contentSizePx = 1_000, viewportSizePx = 200, scrollOffsetPx = 200)

        assertEquals(40, geometry.thumbSizePx(trackLengthPx = 200, minThumbLengthPx = 16))
        assertEquals(40, geometry.thumbOffsetPx(trackLengthPx = 200, minThumbLengthPx = 16))
    }

    @Test
    public fun `places the thumb at the track start when not scrolled`() {
        val geometry = ScrollIndicatorGeometry(contentSizePx = 1_000, viewportSizePx = 200, scrollOffsetPx = 0)

        assertEquals(0, geometry.thumbOffsetPx(trackLengthPx = 200, minThumbLengthPx = 16))
    }

    @Test
    public fun `places the thumb at the track end when fully scrolled`() {
        val geometry = ScrollIndicatorGeometry(contentSizePx = 1_000, viewportSizePx = 200, scrollOffsetPx = 800)

        assertEquals(160, geometry.thumbOffsetPx(trackLengthPx = 200, minThumbLengthPx = 16))
    }

    @Test
    public fun `clamps a scroll offset beyond the scrollable range`() {
        val geometry = ScrollIndicatorGeometry(contentSizePx = 1_000, viewportSizePx = 200, scrollOffsetPx = 5_000)

        assertEquals(160, geometry.thumbOffsetPx(trackLengthPx = 200, minThumbLengthPx = 16))
    }

    @Test
    public fun `clamps a negative scroll offset`() {
        val geometry = ScrollIndicatorGeometry(contentSizePx = 1_000, viewportSizePx = 200, scrollOffsetPx = -500)

        assertEquals(0, geometry.thumbOffsetPx(trackLengthPx = 200, minThumbLengthPx = 16))
    }

    @Test
    public fun `enforces the minimum thumb length for very long content`() {
        val geometry = ScrollIndicatorGeometry(contentSizePx = 100_000, viewportSizePx = 200, scrollOffsetPx = 0)

        assertEquals(16, geometry.thumbSizePx(trackLengthPx = 200, minThumbLengthPx = 16))
    }

    @Test
    public fun `never grows the thumb past the track length`() {
        val geometry = ScrollIndicatorGeometry(contentSizePx = 1_000, viewportSizePx = 200, scrollOffsetPx = 0)

        assertEquals(20, geometry.thumbSizePx(trackLengthPx = 20, minThumbLengthPx = 500))
    }

    @Test
    public fun `fills the track when the content fits in the viewport`() {
        val geometry = ScrollIndicatorGeometry(contentSizePx = 200, viewportSizePx = 200, scrollOffsetPx = 0)

        assertEquals(200, geometry.thumbSizePx(trackLengthPx = 200, minThumbLengthPx = 16))
        assertEquals(0, geometry.thumbOffsetPx(trackLengthPx = 200, minThumbLengthPx = 16))
    }

    @Test
    public fun `reports no thumb when the track has no length`() {
        val geometry = ScrollIndicatorGeometry(contentSizePx = 1_000, viewportSizePx = 200, scrollOffsetPx = 200)

        assertEquals(0, geometry.thumbSizePx(trackLengthPx = 0, minThumbLengthPx = 16))
        assertEquals(0, geometry.thumbOffsetPx(trackLengthPx = 0, minThumbLengthPx = 16))
    }

    @Test
    public fun `fills the track when the metrics are the unknown sentinel`() {
        val unknown = Int.MAX_VALUE
        val geometry = ScrollIndicatorGeometry(contentSizePx = unknown, viewportSizePx = unknown, scrollOffsetPx = 0)

        assertEquals(200, geometry.thumbSizePx(trackLengthPx = 200, minThumbLengthPx = 16))
        assertEquals(0, geometry.thumbOffsetPx(trackLengthPx = 200, minThumbLengthPx = 16))
    }

    @Test
    public fun `reports no thumb when the viewport has not been measured`() {
        val geometry = ScrollIndicatorGeometry(contentSizePx = 1_000, viewportSizePx = 0, scrollOffsetPx = 0)

        assertEquals(0, geometry.thumbSizePx(trackLengthPx = 200, minThumbLengthPx = 16))
        assertEquals(0, geometry.thumbOffsetPx(trackLengthPx = 200, minThumbLengthPx = 16))
    }

    private fun scrollbarStyle(visibility: ScrollbarVisibility): ScrollbarStyle =
        ScrollbarStyle(
            colors =
                ScrollbarColors(
                    Color.Unspecified,
                    Color.Unspecified,
                    Color.Unspecified,
                    Color.Unspecified,
                    Color.Unspecified,
                    Color.Unspecified,
                    Color.Unspecified,
                    Color.Unspecified,
                    Color.Unspecified,
                    Color.Unspecified,
                    Color.Unspecified,
                    Color.Unspecified,
                ),
            metrics = ScrollbarMetrics(thumbCornerSize = CornerSize(0.dp), minThumbLength = 16.dp),
            trackClickBehavior = TrackClickBehavior.JumpToSpot,
            scrollbarVisibility = visibility,
        )

    private fun alwaysVisible(trackThicknessExpanded: Dp): ScrollbarVisibility =
        ScrollbarVisibility.AlwaysVisible(
            trackThickness = trackThicknessExpanded,
            trackPadding = PaddingValues(),
            trackPaddingWithBorder = PaddingValues(),
            thumbColorAnimationDuration = Duration.ZERO,
            trackColorAnimationDuration = Duration.ZERO,
            scrollbarBackgroundColorLight = Color.Unspecified,
            scrollbarBackgroundColorDark = Color.Unspecified,
            trackThicknessExpanded = trackThicknessExpanded,
        )

    private fun whenScrolling(): ScrollbarVisibility =
        ScrollbarVisibility.WhenScrolling(
            trackThickness = 8.dp,
            trackThicknessExpanded = 14.dp,
            trackPadding = PaddingValues(),
            trackPaddingWithBorder = PaddingValues(),
            trackColorAnimationDuration = Duration.ZERO,
            expandAnimationDuration = Duration.ZERO,
            thumbColorAnimationDuration = Duration.ZERO,
            lingerDuration = Duration.ZERO,
        )

    @Test
    public fun `thumb start targets clamp to the travel range`() {
        // Track 200, thumb 40 -> travel 160, scrollable 800.
        assertEquals(
            0f,
            targetScrollOffsetForThumbStart(-50f, trackLengthPx = 200, thumbSizePx = 40, maxScrollOffsetPx = 800),
        )
        assertEquals(
            0f,
            targetScrollOffsetForThumbStart(0f, trackLengthPx = 200, thumbSizePx = 40, maxScrollOffsetPx = 800),
        )
        assertEquals(
            400f,
            targetScrollOffsetForThumbStart(80f, trackLengthPx = 200, thumbSizePx = 40, maxScrollOffsetPx = 800),
        )
        assertEquals(
            800f,
            targetScrollOffsetForThumbStart(160f, trackLengthPx = 200, thumbSizePx = 40, maxScrollOffsetPx = 800),
        )
        assertEquals(
            800f,
            targetScrollOffsetForThumbStart(999f, trackLengthPx = 200, thumbSizePx = 40, maxScrollOffsetPx = 800),
        )
    }

    @Test
    public fun `thumb targets are zero without travel or scroll range`() {
        assertEquals(
            0f,
            targetScrollOffsetForThumbStart(80f, trackLengthPx = 40, thumbSizePx = 40, maxScrollOffsetPx = 800),
        )
        assertEquals(
            0f,
            targetScrollOffsetForThumbStart(80f, trackLengthPx = 200, thumbSizePx = 40, maxScrollOffsetPx = 0),
        )
    }

    @Test
    public fun `centre targets offset by half the thumb`() {
        assertEquals(
            400f,
            targetScrollOffsetForThumbCenter(100f, trackLengthPx = 200, thumbSizePx = 40, maxScrollOffsetPx = 800),
        )
    }

    @Test
    public fun `page direction splits before, on, and after the thumb`() {
        assertEquals(-1, pageDirectionTowardPointer(pointerOffsetPx = 9f, thumbOffsetPx = 10, thumbSizePx = 40))
        assertEquals(0, pageDirectionTowardPointer(pointerOffsetPx = 10f, thumbOffsetPx = 10, thumbSizePx = 40))
        assertEquals(0, pageDirectionTowardPointer(pointerOffsetPx = 30f, thumbOffsetPx = 10, thumbSizePx = 40))
        assertEquals(0, pageDirectionTowardPointer(pointerOffsetPx = 50f, thumbOffsetPx = 10, thumbSizePx = 40))
        assertEquals(1, pageDirectionTowardPointer(pointerOffsetPx = 50.5f, thumbOffsetPx = 10, thumbSizePx = 40))
        assertEquals(1, pageDirectionTowardPointer(pointerOffsetPx = 99f, thumbOffsetPx = 10, thumbSizePx = 40))
    }

    @Test
    public fun `the paging latch stops only on a crossed press`() {
        assertEquals(false, pagesBackPastPress(pagingDirection = 0, direction = -1))
        assertEquals(false, pagesBackPastPress(pagingDirection = 1, direction = 1))
        assertEquals(false, pagesBackPastPress(pagingDirection = -1, direction = -1))
        assertEquals(true, pagesBackPastPress(pagingDirection = 1, direction = -1))
        assertEquals(true, pagesBackPastPress(pagingDirection = -1, direction = 1))
    }

    @Test
    public fun `the reserved lane covers only its own strip`() {
        assertFalse(
            isInReservedLane(
                crossAxisPositionPx = 2f,
                crossAxisSizePx = 200,
                laneThicknessPx = 14f,
                laneAtStart = false,
            )
        )
        assertTrue(
            isInReservedLane(
                crossAxisPositionPx = 195f,
                crossAxisSizePx = 200,
                laneThicknessPx = 14f,
                laneAtStart = false,
            )
        )
        assertFalse(
            isInReservedLane(
                crossAxisPositionPx = 180f,
                crossAxisSizePx = 200,
                laneThicknessPx = 14f,
                laneAtStart = false,
            )
        )
        assertTrue(
            isInReservedLane(crossAxisPositionPx = 2f, crossAxisSizePx = 200, laneThicknessPx = 14f, laneAtStart = true)
        )
        assertFalse(
            isInReservedLane(
                crossAxisPositionPx = 20f,
                crossAxisSizePx = 200,
                laneThicknessPx = 14f,
                laneAtStart = true,
            )
        )
    }

    @Test
    public fun `an oversized lane stops at the cross axis start`() {
        // Without the clamp the range would be -100..200 and accept negative positions.
        assertFalse(
            isInReservedLane(
                crossAxisPositionPx = -10f,
                crossAxisSizePx = 200,
                laneThicknessPx = 300f,
                laneAtStart = false,
            )
        )
        assertFalse(
            isInReservedLane(
                crossAxisPositionPx = 250f,
                crossAxisSizePx = 200,
                laneThicknessPx = 300f,
                laneAtStart = false,
            )
        )
        // With the clamp the range is 0..200, so the start of the axis is inside an oversized lane.
        assertTrue(
            isInReservedLane(
                crossAxisPositionPx = 0f,
                crossAxisSizePx = 200,
                laneThicknessPx = 300f,
                laneAtStart = false,
            )
        )
    }

    @Test
    public fun `thumb geometry insets usable track and offsets thumb by start inset`() {
        val geometry = ScrollIndicatorGeometry(contentSizePx = 1_000, viewportSizePx = 200, scrollOffsetPx = 200)
        val thumb =
            geometry.thumbGeometry(trackLengthPx = 200, startInsetPx = 10, endInsetPx = 30, minThumbLengthPx = 16)
        assertEquals(10, thumb.trackStartPx)
        assertEquals(160, thumb.trackLengthPx)
        assertEquals(32, thumb.sizePx)
        assertEquals(42, thumb.offsetPx)
        assertTrue(thumb.contains(42f))
        assertTrue(thumb.contains(74f))
        assertFalse(thumb.contains(41.9f))
        assertFalse(thumb.contains(74.1f))
    }

    @Test
    public fun `thumb geometry clamps oversized insets`() {
        val geometry = ScrollIndicatorGeometry(contentSizePx = 1_000, viewportSizePx = 200, scrollOffsetPx = 100)
        val thumb =
            geometry.thumbGeometry(trackLengthPx = 100, startInsetPx = 70, endInsetPx = 70, minThumbLengthPx = 16)
        assertEquals(70, thumb.trackStartPx)
        assertEquals(0, thumb.trackLengthPx)
    }

    @Test
    public fun `axis geometry places vertical track on right in LTR and left in RTL`() {
        val ltr = scrollIndicatorAxisGeometry(Size(200f, 100f), 14f, Orientation.Vertical, LayoutDirection.Ltr)
        assertEquals(Rect(186f, 0f, 200f, 100f), ltr.bounds)
        assertFalse(ltr.mirrorMainAxis)
        assertEquals(100, ltr.trackLengthPx)
        assertEquals(25f, ltr.mainAxisOffset(Offset(190f, 25f)))
        assertEquals(Rect(188f, 10f, 197f, 50f), ltr.thumbRect(10f, 40f, startInsetPx = 2f, endInsetPx = 3f))

        val rtl = scrollIndicatorAxisGeometry(Size(200f, 100f), 14f, Orientation.Vertical, LayoutDirection.Rtl)
        assertEquals(Rect(0f, 0f, 14f, 100f), rtl.bounds)
        assertFalse(rtl.mirrorMainAxis)
        assertEquals(25f, rtl.mainAxisOffset(Offset(4f, 25f)))
        assertEquals(Rect(2f, 10f, 11f, 50f), rtl.thumbRect(10f, 40f, startInsetPx = 2f, endInsetPx = 3f))
    }

    @Test
    public fun `axis geometry mirrors horizontal main axis in RTL`() {
        val ltr = scrollIndicatorAxisGeometry(Size(200f, 100f), 14f, Orientation.Horizontal, LayoutDirection.Ltr)
        assertEquals(Rect(0f, 86f, 200f, 100f), ltr.bounds)
        assertFalse(ltr.mirrorMainAxis)
        assertEquals(200, ltr.trackLengthPx)
        assertEquals(30f, ltr.mainAxisOffset(Offset(30f, 92f)))
        assertEquals(Rect(10f, 88f, 50f, 97f), ltr.thumbRect(10f, 40f, startInsetPx = 2f, endInsetPx = 3f))

        val rtl = scrollIndicatorAxisGeometry(Size(200f, 100f), 14f, Orientation.Horizontal, LayoutDirection.Rtl)
        assertEquals(Rect(0f, 86f, 200f, 100f), rtl.bounds)
        assertTrue(rtl.mirrorMainAxis)
        assertEquals(30f, rtl.mainAxisOffset(Offset(170f, 92f)))
        assertEquals(Rect(150f, 88f, 190f, 97f), rtl.thumbRect(10f, 40f, startInsetPx = 2f, endInsetPx = 3f))
    }

    @Test
    public fun `axis geometry shortens the vertical track at the bottom by the main axis end inset`() {
        val ltr =
            scrollIndicatorAxisGeometry(
                Size(200f, 100f),
                14f,
                Orientation.Vertical,
                LayoutDirection.Ltr,
                mainAxisEndInsetPx = 20f,
            )
        assertEquals(Rect(186f, 0f, 200f, 80f), ltr.bounds)
        assertEquals(80, ltr.trackLengthPx)

        val rtl =
            scrollIndicatorAxisGeometry(
                Size(200f, 100f),
                14f,
                Orientation.Vertical,
                LayoutDirection.Rtl,
                mainAxisEndInsetPx = 20f,
            )
        assertEquals(Rect(0f, 0f, 14f, 80f), rtl.bounds)
    }

    @Test
    public fun `axis geometry shortens the horizontal track on the side of the vertical indicator`() {
        val ltr =
            scrollIndicatorAxisGeometry(
                Size(200f, 100f),
                14f,
                Orientation.Horizontal,
                LayoutDirection.Ltr,
                mainAxisEndInsetPx = 20f,
            )
        assertEquals(Rect(0f, 86f, 180f, 100f), ltr.bounds)
        assertEquals(180, ltr.trackLengthPx)
        assertEquals(30f, ltr.mainAxisOffset(Offset(30f, 92f)))

        val rtl =
            scrollIndicatorAxisGeometry(
                Size(200f, 100f),
                14f,
                Orientation.Horizontal,
                LayoutDirection.Rtl,
                mainAxisEndInsetPx = 20f,
            )
        assertEquals(Rect(20f, 86f, 200f, 100f), rtl.bounds)
        assertEquals(180, rtl.trackLengthPx)
        assertEquals(30f, rtl.mainAxisOffset(Offset(170f, 92f)))
    }

    @Test
    public fun `axis geometry keeps an empty track when the main axis end inset is larger than the node`() {
        val vertical =
            scrollIndicatorAxisGeometry(
                Size(200f, 10f),
                14f,
                Orientation.Vertical,
                LayoutDirection.Ltr,
                mainAxisEndInsetPx = 20f,
            )
        assertEquals(0, vertical.trackLengthPx)
    }

    @Test
    public fun `the lanes of a 2D scrollable follow the Swing scroll pane layout`() {
        // A 240 x 160 px node with lanes of 14 px. The node is not square, so a swap of the two axes fails.
        val cases =
            listOf(
                LaneCase(width = 236, height = 156, vertical = false, horizontal = false),
                // The horizontal lane leaves 146 px of height, so the vertical axis needs its lane too.
                LaneCase(width = 600, height = 155, vertical = true, horizontal = true),
                LaneCase(width = 600, height = 100, vertical = false, horizontal = true),
                // The vertical lane leaves 226 px of width, and 220 px still fit.
                LaneCase(width = 220, height = 600, vertical = true, horizontal = false),
                LaneCase(width = 230, height = 600, vertical = true, horizontal = true),
            )

        for (case in cases) {
            // The vertical reservation sees the full node. The horizontal one sees the width that the vertical lane
            // leaves, as in scrollIndicator2D.
            val vertical = scrollIndicatorNeedsLane(case.height, 160, case.width, 240, crossLanePx = 14)
            val horizontalMax = 240 - if (vertical == true) 14 else 0
            val horizontal = scrollIndicatorNeedsLane(case.width, horizontalMax, case.height, 160, crossLanePx = 0)

            assertEquals(case.vertical, vertical, "Vertical lane for ${case.width} x ${case.height}")
            assertEquals(case.horizontal, horizontal, "Horizontal lane for ${case.width} x ${case.height}")
        }
    }

    @Test
    public fun `the lane of a 2D scrollable is unknown while a size that it needs is unknown`() {
        assertEquals(null, scrollIndicatorNeedsLane(null, 200, 600, 200, crossLanePx = 14))
        // The content fits, and only the other lane can make the lane necessary, but the other size is unknown.
        assertEquals(null, scrollIndicatorNeedsLane(195, 200, null, 200, crossLanePx = 14))
        // The content does not fit, so the other size does not matter.
        assertEquals(true, scrollIndicatorNeedsLane(600, 200, null, 200, crossLanePx = 14))
    }

    private data class LaneCase(val width: Int, val height: Int, val vertical: Boolean, val horizontal: Boolean)

    @Test
    public fun `wheel delta converts block and line scrolls`() {
        val density = Density(2f)
        assertEquals(200f, scrollIndicatorWheelDeltaToPixels(200, isBlockScroll = true, density = density))
        assertTrue(scrollIndicatorWheelDeltaToPixels(200, isBlockScroll = false, density = density) > 0f)
    }
}
