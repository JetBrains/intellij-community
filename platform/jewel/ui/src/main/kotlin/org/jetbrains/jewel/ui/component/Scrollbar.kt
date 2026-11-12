package org.jetbrains.jewel.ui.component

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.ScrollIndicatorState
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.Scrollable2DState
import androidx.compose.foundation.gestures.ScrollableDefaults
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalDragOrCancellation
import androidx.compose.foundation.gestures.awaitVerticalDragOrCancellation
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.gestures.scrollable2D
import androidx.compose.foundation.gestures.stopScroll
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.text.TextFieldScrollState
import androidx.compose.foundation.v2.ScrollbarAdapter
import androidx.compose.foundation.v2.maxScrollOffset
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.SuspendingPointerInputModifierNode
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.IntrinsicMeasurable
import androidx.compose.ui.layout.IntrinsicMeasureScope
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasurePolicy
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.node.DelegatingNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.jetbrains.jewel.foundation.modifier.thenIf
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.styling.ScrollbarStyle
import org.jetbrains.jewel.ui.component.styling.ScrollbarVisibility
import org.jetbrains.jewel.ui.component.styling.ScrollbarVisibility.AlwaysVisible
import org.jetbrains.jewel.ui.component.styling.TrackClickBehavior
import org.jetbrains.jewel.ui.component.styling.TrackClickBehavior.JumpToSpot
import org.jetbrains.jewel.ui.component.styling.TrackClickBehavior.NextPage
import org.jetbrains.jewel.ui.theme.scrollbarStyle

/**
 * A vertical scrollbar that can be tied to a [ScrollableState].
 *
 * @param scrollState The [ScrollableState] to control
 * @param modifier The modifier to apply to this layout node
 * @param reverseLayout `true` to reverse the direction of the scrollbar, `false` otherwise.
 * @param enabled `true` to enable the scrollbar, `false` otherwise.
 * @param interactionSource The [MutableInteractionSource] that will be used to dispatch events.
 * @param style The [ScrollbarStyle] to use for this scrollbar.
 * @param keepVisible `true` to keep the scrollbar visible even when not scrolling, `false` otherwise.
 */
@Deprecated("Use the overload with adapter parameter instead.", level = DeprecationLevel.HIDDEN)
@Composable
public fun VerticalScrollbar(
    scrollState: ScrollableState,
    modifier: Modifier = Modifier,
    reverseLayout: Boolean = false,
    enabled: Boolean = true,
    interactionSource: MutableInteractionSource = remember { MutableInteractionSource() },
    style: ScrollbarStyle = JewelTheme.scrollbarStyle,
    keepVisible: Boolean = false,
) {
    BaseScrollbar(
        modifier = modifier,
        scrollState = scrollState,
        reverseLayout = reverseLayout,
        enabled = enabled,
        interactionSource = interactionSource,
        isVertical = true,
        style = style,
        keepVisible = keepVisible,
    )
}

/**
 * A vertical scrollbar that can be tied to a [ScrollableState].
 *
 * @param scrollState The [ScrollableState] to control
 * @param modifier The modifier to apply to this layout node
 * @param reverseLayout `true` to reverse the direction of the scrollbar, `false` otherwise. Use the same value as the
 *   content.
 * @param enabled `true` to enable the scrollbar, `false` otherwise.
 * @param interactionSource The [MutableInteractionSource] that will be used to dispatch events.
 * @param style The [ScrollbarStyle] to use for this scrollbar.
 * @param keepVisible `true` to keep the scrollbar visible even when not scrolling, `false` otherwise.
 * @param adapter The [ScrollbarAdapter] that computes the thumb position and size, and that handles thumb drags and
 *   track clicks. When null, the scrollbar derives a default adapter from [scrollState]. That works for a
 *   [ScrollState], [LazyListState], [LazyGridState], [TextFieldScrollState], and any other [ScrollableState] that
 *   reports a [ScrollableState.scrollIndicatorState], such as a `LazyStaggeredGridState` or an axis view of
 *   `Scroll2DState`. For any other state, pass an adapter. A custom adapter can also replace the default scroll math,
 *   for example to keep the thumb steady in a lazy layout whose items vary a lot in size. The adapter must use the same
 *   [scrollState], because the mouse wheel over the track scrolls [scrollState] directly, without the adapter.
 *   [remember] the adapter, because a new instance on each recomposition recreates internal state for no reason.
 */
@Composable
public fun VerticalScrollbar(
    scrollState: ScrollableState,
    modifier: Modifier = Modifier,
    reverseLayout: Boolean = false,
    enabled: Boolean = true,
    interactionSource: MutableInteractionSource = remember { MutableInteractionSource() },
    style: ScrollbarStyle = JewelTheme.scrollbarStyle,
    keepVisible: Boolean = false,
    adapter: ScrollbarAdapter? = null,
) {
    BaseScrollbar(
        modifier = modifier,
        scrollState = scrollState,
        reverseLayout = reverseLayout,
        enabled = enabled,
        interactionSource = interactionSource,
        isVertical = true,
        style = style,
        keepVisible = keepVisible,
        userAdapter = adapter,
    )
}

/**
 * A horizontal scrollbar that can be tied to a [ScrollableState].
 *
 * @param scrollState The [ScrollableState] to control.
 * @param modifier The modifier to apply to this layout node.
 * @param reverseLayout `true` to reverse the direction of the scrollbar, `false` otherwise.
 * @param enabled `true` to enable the scrollbar, `false` otherwise.
 * @param interactionSource The [MutableInteractionSource] that will be used to dispatch events.
 * @param style The [ScrollbarStyle] to use for this scrollbar.
 * @param keepVisible `true` to keep the scrollbar visible even when not scrolling, `false` otherwise.
 */
@Deprecated("Use the overload with adapter parameter instead.", level = DeprecationLevel.HIDDEN)
@Composable
public fun HorizontalScrollbar(
    scrollState: ScrollableState,
    modifier: Modifier = Modifier,
    reverseLayout: Boolean = false,
    enabled: Boolean = true,
    interactionSource: MutableInteractionSource = remember { MutableInteractionSource() },
    style: ScrollbarStyle = JewelTheme.scrollbarStyle,
    keepVisible: Boolean = false,
) {
    BaseScrollbar(
        modifier = modifier,
        scrollState = scrollState,
        reverseLayout = reverseLayout,
        enabled = enabled,
        interactionSource = interactionSource,
        isVertical = false,
        style = style,
        keepVisible = keepVisible,
    )
}

/**
 * A horizontal scrollbar that can be tied to a [ScrollableState].
 *
 * @param scrollState The [ScrollableState] to control.
 * @param modifier The modifier to apply to this layout node.
 * @param reverseLayout `true` to reverse the direction of the scrollbar, `false` otherwise. Use the same value as the
 *   content. In a right-to-left layout, the scrollbar starts at the right edge, as the content does.
 * @param enabled `true` to enable the scrollbar, `false` otherwise.
 * @param interactionSource The [MutableInteractionSource] that will be used to dispatch events.
 * @param style The [ScrollbarStyle] to use for this scrollbar.
 * @param keepVisible `true` to keep the scrollbar visible even when not scrolling, `false` otherwise.
 * @param adapter The [ScrollbarAdapter] that computes the thumb position and size, and that handles thumb drags and
 *   track clicks. When null, the scrollbar derives a default adapter from [scrollState]. That works for a
 *   [ScrollState], [LazyListState], [LazyGridState], [TextFieldScrollState], and any other [ScrollableState] that
 *   reports a [ScrollableState.scrollIndicatorState], such as a `LazyStaggeredGridState` or an axis view of
 *   `Scroll2DState`. For any other state, pass an adapter. A custom adapter can also replace the default scroll math,
 *   for example to keep the thumb steady in a lazy layout whose items vary a lot in size. The adapter must use the same
 *   [scrollState], because the mouse wheel over the track scrolls [scrollState] directly, without the adapter.
 *   [remember] the adapter, because a new instance on each recomposition recreates internal state for no reason.
 */
@Composable
public fun HorizontalScrollbar(
    scrollState: ScrollableState,
    modifier: Modifier = Modifier,
    reverseLayout: Boolean = false,
    enabled: Boolean = true,
    interactionSource: MutableInteractionSource = remember { MutableInteractionSource() },
    style: ScrollbarStyle = JewelTheme.scrollbarStyle,
    keepVisible: Boolean = false,
    adapter: ScrollbarAdapter? = null,
) {
    BaseScrollbar(
        modifier = modifier,
        scrollState = scrollState,
        reverseLayout = reverseLayout,
        enabled = enabled,
        interactionSource = interactionSource,
        isVertical = false,
        style = style,
        keepVisible = keepVisible,
        userAdapter = adapter,
    )
}

@Composable
internal fun BaseScrollbar(
    scrollState: ScrollableState,
    reverseLayout: Boolean,
    enabled: Boolean,
    interactionSource: MutableInteractionSource,
    isVertical: Boolean,
    style: ScrollbarStyle,
    keepVisible: Boolean,
    modifier: Modifier = Modifier,
    userAdapter: ScrollbarAdapter? = null,
    // When not null, the mouse wheel and the trackpad over the scrollbar scroll this state on the two axes, instead of
    // [scrollState] on the axis of the scrollbar.
    twoAxisScrollState: Scrollable2DState? = null,
) {
    val isHovered by interactionSource.collectIsHoveredAsState()

    val dragInteraction = remember { mutableStateOf<DragInteraction.Start?>(null) }
    var showScrollbar by remember { mutableStateOf(false) }

    DisposableEffect(interactionSource) {
        onDispose {
            dragInteraction.value?.let { interaction ->
                interactionSource.tryEmit(DragInteraction.Cancel(interaction))
                dragInteraction.value = null
            }
        }
    }

    val visibilityStyle by rememberUpdatedState(style.scrollbarVisibility)
    val isOpaque by remember { derivedStateOf { visibilityStyle is AlwaysVisible } }

    val isDragging by remember { derivedStateOf { dragInteraction.value != null } }
    val isExpanded by remember { derivedStateOf { showScrollbar && (isHovered || isDragging) } }
    val isScrolling by remember { derivedStateOf { scrollState.isScrollInProgress || isDragging } }
    val isActive by remember { derivedStateOf { isOpaque || isScrolling || (keepVisible && showScrollbar) } }

    LaunchedEffect(isActive, isHovered, isDragging) {
        if (isActive || isHovered) {
            showScrollbar = true
        } else if (!isDragging) {
            launch {
                delay(visibilityStyle.lingerDuration)
                showScrollbar = false
            }
        }
    }

    val animatedThickness by
        animateDpAsState(
            if (isExpanded) visibilityStyle.trackThicknessExpanded else visibilityStyle.trackThickness,
            tween(visibilityStyle.expandAnimationDuration.inWholeMilliseconds.toInt(), easing = LinearEasing),
            "scrollbar_thickness",
        )

    val adapter =
        userAdapter
            ?: when (scrollState) {
                is LazyListState -> rememberScrollbarAdapter(scrollState)
                is LazyGridState -> rememberScrollbarAdapter(scrollState)
                is ScrollState -> rememberScrollbarAdapter(scrollState)
                is TextFieldScrollState -> rememberScrollbarAdapter(scrollState)
                else -> {
                    val indicatorState =
                        scrollState.scrollIndicatorState
                            ?: error(
                                "Unsupported scroll state type: ${scrollState::class.qualifiedName}. It reports no " +
                                    "scrollIndicatorState, so the scrollbar cannot derive an adapter. Pass an adapter."
                            )
                    remember(scrollState, indicatorState, reverseLayout) {
                        ScrollIndicatorScrollbarAdapter(scrollState, indicatorState, reverseLayout)
                    }
                }
            }

    val layoutDirection = LocalLayoutDirection.current
    val orientation = if (isVertical) Orientation.Vertical else Orientation.Horizontal
    // The adapter reports the offset from the first item. In a right-to-left layout, the first item of a horizontal
    // scroll is at the right edge, so the thumb also starts at the right edge.
    val isThumbReversed = reverseLayout != (!isVertical && layoutDirection == LayoutDirection.Rtl)
    // The mouse wheel over the track scrolls in the same direction as over the content.
    val isTrackScrollReversed = ScrollableDefaults.reverseDirection(layoutDirection, orientation, reverseLayout)

    with(LocalDensity.current) {
        var containerSize by remember { mutableIntStateOf(0) }
        val thumbMinHeight = style.metrics.minThumbLength.toPx()

        val coroutineScope = rememberCoroutineScope()
        val sliderAdapter =
            remember(adapter, containerSize, thumbMinHeight, isThumbReversed, isVertical, coroutineScope, scrollState) {
                SliderAdapter(
                    adapter,
                    containerSize,
                    thumbMinHeight,
                    isThumbReversed,
                    isVertical,
                    coroutineScope,
                    scrollState,
                )
            }

        val thumbBackgroundColor = getThumbBackgroundColor(isOpaque, isHovered, isScrolling, style, showScrollbar)
        val thumbBorderColor = getThumbBorderColor(isOpaque, isHovered, isScrolling, style, showScrollbar)
        val hasVisibleBorder = !areTheSameColor(thumbBackgroundColor, thumbBorderColor)
        val trackPadding by
            rememberUpdatedState(
                when {
                    isExpanded && visibilityStyle.trackPaddingExpanded != visibilityStyle.trackPadding ->
                        visibilityStyle.trackPaddingExpanded
                    hasVisibleBorder -> visibilityStyle.trackPaddingWithBorder
                    isExpanded -> visibilityStyle.trackPaddingExpanded
                    else -> visibilityStyle.trackPadding
                }
            )

        val thumbThicknessPx =
            if (isVertical) {
                    animatedThickness -
                        trackPadding.calculateLeftPadding(layoutDirection) -
                        trackPadding.calculateRightPadding(layoutDirection)
                } else {
                    animatedThickness - trackPadding.calculateTopPadding() - trackPadding.calculateBottomPadding()
                }
                .roundToPx()

        val measurePolicy =
            if (isVertical) {
                remember(sliderAdapter, thumbThicknessPx) {
                    verticalMeasurePolicy(sliderAdapter, { containerSize = it }, thumbThicknessPx)
                }
            } else {
                remember(sliderAdapter, thumbThicknessPx) {
                    horizontalMeasurePolicy(sliderAdapter, { containerSize = it }, thumbThicknessPx)
                }
            }

        val canScroll = sliderAdapter.thumbSize < containerSize

        val trackBackground by
            animateColorAsState(
                targetValue = getTrackColor(isOpaque, isDragging, isHovered, style, isExpanded),
                animationSpec = trackColorTween(visibilityStyle),
                label = "scrollbar_trackBackground",
            )

        Layout(
            content = {
                Thumb(
                    showScrollbar,
                    visibilityStyle,
                    canScroll,
                    enabled,
                    interactionSource,
                    dragInteraction,
                    sliderAdapter,
                    thumbBackgroundColor,
                    thumbBorderColor,
                    hasVisibleBorder,
                    style.metrics.thumbCornerSize,
                )
            },
            modifier =
                modifier
                    .semantics { hideFromAccessibility() }
                    .thenIf(showScrollbar && canScroll && isExpanded) { background(trackBackground) }
                    .then(
                        if (twoAxisScrollState != null) {
                            Modifier.scrollable2D(twoAxisScrollState, enabled = enabled)
                        } else {
                            Modifier.scrollable(
                                state = scrollState,
                                orientation = orientation,
                                enabled = enabled,
                                reverseDirection = isTrackScrollReversed,
                            )
                        }
                    )
                    .padding(trackPadding)
                    .hoverable(interactionSource = interactionSource)
                    .thenIf(enabled && showScrollbar && canScroll) {
                        scrollOnPressTrack(style.trackClickBehavior, isVertical, isThumbReversed, sliderAdapter)
                    },
            measurePolicy = measurePolicy,
        )
    }
}

private fun getTrackColor(
    isOpaque: Boolean,
    isDragging: Boolean,
    isHovered: Boolean,
    style: ScrollbarStyle,
    isExpanded: Boolean,
) =
    if (isOpaque) {
        if (isHovered || isDragging) {
            style.colors.trackOpaqueBackgroundHovered
        } else {
            style.colors.trackOpaqueBackground
        }
    } else {
        if (isExpanded) {
            style.colors.trackBackgroundExpanded
        } else {
            style.colors.trackBackground
        }
    }

private fun getThumbBackgroundColor(
    isOpaque: Boolean,
    isHovered: Boolean,
    isScrolling: Boolean,
    style: ScrollbarStyle,
    showScrollbar: Boolean,
) =
    if (isOpaque) {
        if (isHovered || isScrolling) {
            style.colors.thumbOpaqueBackgroundHovered
        } else {
            style.colors.thumbOpaqueBackground
        }
    } else {
        if (showScrollbar) {
            style.colors.thumbBackgroundActive
        } else {
            style.colors.thumbBackground
        }
    }

private fun getThumbBorderColor(
    isOpaque: Boolean,
    isHovered: Boolean,
    isScrolling: Boolean,
    style: ScrollbarStyle,
    showScrollbar: Boolean,
) =
    if (isOpaque) {
        if (isHovered || isScrolling) {
            style.colors.thumbOpaqueBorderHovered
        } else {
            style.colors.thumbOpaqueBorder
        }
    } else {
        if (showScrollbar) {
            style.colors.thumbBorderActive
        } else {
            style.colors.thumbBorder
        }
    }

private fun areTheSameColor(first: Color, second: Color) = first.toArgb() == second.toArgb()

@Suppress("MutableStateParam") // To fix in JEWEL-923
@Composable
private fun Thumb(
    showScrollbar: Boolean,
    visibilityStyle: ScrollbarVisibility,
    canScroll: Boolean,
    enabled: Boolean,
    interactionSource: MutableInteractionSource,
    dragInteraction: MutableState<DragInteraction.Start?>,
    sliderAdapter: SliderAdapter,
    thumbBackgroundColor: Color,
    thumbBorderColor: Color,
    hasVisibleBorder: Boolean,
    cornerSize: CornerSize,
) {
    val background by
        animateColorAsState(
            targetValue = thumbBackgroundColor,
            animationSpec = thumbColorTween(showScrollbar, visibilityStyle),
            label = "scrollbar_thumbBackground",
        )

    val border by
        animateColorAsState(
            targetValue = thumbBorderColor,
            animationSpec = thumbColorTween(showScrollbar, visibilityStyle),
            label = "scrollbar_thumbBorder",
        )

    val borderWidth = 1.dp
    val density = LocalDensity.current
    Box(
        Modifier.layoutId("thumb")
            .thenIf(canScroll) { drawThumb(background, borderWidth, border, hasVisibleBorder, cornerSize, density) }
            // A thumb that fills the track cannot move, so it does not take the drag.
            .thenIf(enabled && canScroll) { scrollbarDrag(interactionSource, dragInteraction, sliderAdapter) }
    )
}

private fun Modifier.drawThumb(
    backgroundColor: Color,
    borderWidth: Dp,
    borderColor: Color,
    hasVisibleBorder: Boolean,
    cornerSize: CornerSize,
    density: Density,
) = drawBehind {
    val borderWidthPx = if (hasVisibleBorder) borderWidth.toPx() else 0f

    // First, draw the background, leaving room for the border around it
    val bgCornerRadius = CornerRadius((cornerSize.toPx(size, density) - borderWidthPx * 2).coerceAtLeast(0f))
    drawRoundRect(
        color = backgroundColor,
        topLeft = Offset(borderWidthPx, borderWidthPx),
        size = Size(size.width - borderWidthPx * 2, size.height - borderWidthPx * 2f),
        cornerRadius = bgCornerRadius,
    )

    // Then, draw the border itself
    if (hasVisibleBorder) {
        val strokeCornerRadius = CornerRadius(cornerSize.toPx(size, density))
        drawRoundRect(
            color = borderColor,
            topLeft = Offset(borderWidthPx / 2, borderWidthPx / 2),
            size = Size(size.width - borderWidthPx, size.height - borderWidthPx),
            cornerRadius = strokeCornerRadius,
            style = Stroke(borderWidthPx),
        )
    }
}

private fun trackColorTween(visibility: ScrollbarVisibility) =
    tween<Color>(visibility.trackColorAnimationDuration.inWholeMilliseconds.toInt(), easing = LinearEasing)

private fun thumbColorTween(showScrollbar: Boolean, visibility: ScrollbarVisibility) =
    tween<Color>(
        durationMillis =
            when {
                visibility is AlwaysVisible || !showScrollbar ->
                    visibility.thumbColorAnimationDuration.inWholeMilliseconds.toInt()

                else -> 0
            },
        delayMillis =
            when {
                visibility is AlwaysVisible && !showScrollbar -> visibility.lingerDuration.inWholeMilliseconds.toInt()
                else -> 0
            },
        easing = LinearEasing,
    )

// ===========================================================================
// Note: most of the code below is copied and adapted from the stock scrollbar
// ===========================================================================

private val SliderAdapter.thumbPixelRange: IntRange
    get() {
        val start = position.roundToInt()
        val endExclusive = start + thumbSize.roundToInt()

        return (start until endExclusive)
    }

private val IntRange.size
    get() = last + 1 - first

private fun verticalMeasurePolicy(sliderAdapter: SliderAdapter, setContainerSize: (Int) -> Unit, thumbThickness: Int) =
    object : MeasurePolicy {
        override fun MeasureScope.measure(measurables: List<Measurable>, constraints: Constraints): MeasureResult {
            setContainerSize(constraints.maxHeight)
            val pixelRange = sliderAdapter.thumbPixelRange
            val placeable =
                measurables
                    .first()
                    .measure(Constraints.fixed(constraints.constrainWidth(thumbThickness), pixelRange.size))
            return layout(placeable.width, constraints.maxHeight) { placeable.place(0, pixelRange.first) }
        }

        // The scrollbar's cross-axis intrinsic size is simply its track thickness. Returning it
        // here avoids the default fallback that re-runs the measure block with Int.MAX_VALUE as
        // the height, which would crash when trying to call layout(w, Int.MAX_VALUE).
        override fun IntrinsicMeasureScope.maxIntrinsicWidth(measurables: List<IntrinsicMeasurable>, height: Int): Int =
            thumbThickness

        override fun IntrinsicMeasureScope.minIntrinsicWidth(measurables: List<IntrinsicMeasurable>, height: Int): Int =
            thumbThickness

        // The vertical scrollbar has no natural height — it always fills its container. Returning
        // 0 prevents the default fallback from re-running the measure block with Int.MAX_VALUE,
        // which would crash at layout(w, Int.MAX_VALUE) when queried via modifier chains (e.g.
        // padding) that propagate intrinsic measurements.
        override fun IntrinsicMeasureScope.maxIntrinsicHeight(measurables: List<IntrinsicMeasurable>, width: Int): Int =
            0

        override fun IntrinsicMeasureScope.minIntrinsicHeight(measurables: List<IntrinsicMeasurable>, width: Int): Int =
            0
    }

private fun horizontalMeasurePolicy(
    sliderAdapter: SliderAdapter,
    setContainerSize: (Int) -> Unit,
    thumbThickness: Int,
) =
    object : MeasurePolicy {
        override fun MeasureScope.measure(measurables: List<Measurable>, constraints: Constraints): MeasureResult {
            setContainerSize(constraints.maxWidth)
            val pixelRange = sliderAdapter.thumbPixelRange
            val placeable =
                measurables
                    .first()
                    .measure(Constraints.fixed(pixelRange.size, constraints.constrainHeight(thumbThickness)))
            return layout(constraints.maxWidth, placeable.height) { placeable.place(pixelRange.first, 0) }
        }

        // The scrollbar's cross-axis intrinsic size is simply its track thickness.
        override fun IntrinsicMeasureScope.maxIntrinsicHeight(measurables: List<IntrinsicMeasurable>, width: Int): Int =
            thumbThickness

        override fun IntrinsicMeasureScope.minIntrinsicHeight(measurables: List<IntrinsicMeasurable>, width: Int): Int =
            thumbThickness

        // The horizontal scrollbar has no natural width — it always fills its container.
        override fun IntrinsicMeasureScope.maxIntrinsicWidth(measurables: List<IntrinsicMeasurable>, height: Int): Int =
            0

        override fun IntrinsicMeasureScope.minIntrinsicWidth(measurables: List<IntrinsicMeasurable>, height: Int): Int =
            0
    }

private fun Modifier.scrollbarDrag(
    interactionSource: MutableInteractionSource,
    draggedInteraction: MutableState<DragInteraction.Start?>,
    sliderAdapter: SliderAdapter,
): Modifier = this then ScrollbarDragModifier(interactionSource, draggedInteraction, sliderAdapter)

private fun Modifier.scrollOnPressTrack(
    clickBehavior: TrackClickBehavior,
    isVertical: Boolean,
    reverseLayout: Boolean,
    sliderAdapter: SliderAdapter,
) = this then ScrollOnPressTrackModifier(clickBehavior, isVertical, reverseLayout, sliderAdapter)

/** Responsible for scrolling when the scrollbar track is pressed (outside the thumb). */
private class TrackPressScroller(
    private val coroutineScope: CoroutineScope,
    private val sliderAdapter: SliderAdapter,
    private val reverseLayout: Boolean,
    private val clickBehavior: TrackClickBehavior,
) {
    /** The current direction of scroll (1: down/right, -1: up/left, 0: not scrolling) */
    private var direction = 0

    /** The currently pressed location (in pixels) on the scrollable axis. */
    private var offset: Float? = null

    /** The job that keeps scrolling while the track is pressed. */
    private var job: Job? = null

    /** Calculates the direction of scrolling towards the given offset (in pixels). */
    private fun directionOfScrollTowards(offset: Float): Int {
        val pixelRange = sliderAdapter.thumbPixelRange
        return when {
            offset < pixelRange.first -> if (reverseLayout) 1 else -1
            offset > pixelRange.last -> if (reverseLayout) -1 else 1
            else -> 0
        }
    }

    /** Scrolls once towards the current offset, if it matches the direction of the current gesture. */
    private suspend fun scrollTowardsCurrentOffset() {
        offset?.let {
            val currentDirection = directionOfScrollTowards(it)
            if (currentDirection != direction) {
                return
            }
            with(sliderAdapter.adapter) { scrollTo(scrollOffset + currentDirection * viewportSize) }
        }
    }

    /** Starts the job that scrolls continuously towards the current offset. */
    private fun startScrollingByPage() {
        job?.cancel()
        job =
            coroutineScope.launch {
                sliderAdapter.stopScrollInProgress()
                scrollTowardsCurrentOffset()
                delay(DELAY_BEFORE_SECOND_SCROLL_ON_TRACK_PRESS)
                while (true) {
                    scrollTowardsCurrentOffset()
                    delay(DELAY_BETWEEN_SCROLLS_ON_TRACK_PRESS)
                }
            }
    }

    /** Invoked on the first press for a gesture. */
    fun onPress(offset: Float) {
        this.offset = offset
        this.direction = directionOfScrollTowards(offset)

        if (direction == 0) return

        when (clickBehavior) {
            NextPage -> startScrollingByPage()
            JumpToSpot -> scrollToOffset(offset)
        }
    }

    /** Invoked when the pointer moves while pressed during the gesture. */
    fun onMovePressed(offset: Float) {
        this.offset = offset
        if (clickBehavior == JumpToSpot) scrollToOffset(offset)
    }

    /** Cleans up when the gesture finishes. */
    private fun cleanupAfterGesture() {
        job?.cancel()
        direction = 0
        offset = null
    }

    /** Invoked when the button is released. */
    fun onRelease() {
        cleanupAfterGesture()
    }

    private fun scrollToOffset(offset: Float) {
        job?.cancel()
        job =
            coroutineScope.launch {
                sliderAdapter.stopScrollInProgress()
                sliderAdapter.adapter.scrollTo(sliderAdapter.scrollOffsetAt(offset))
            }
    }

    /** Invoked when the gesture is cancelled. */
    fun onGestureCancelled() {
        cleanupAfterGesture()
        // Maybe revert to the initial position?
    }
}

/**
 * Detects the pointer events relevant for the "scroll by pressing on the track outside the thumb" gesture and calls the
 * corresponding methods in the [scroller].
 */
private suspend fun PointerInputScope.detectScrollViaTrackGestures(isVertical: Boolean, scroller: TrackPressScroller) {
    fun Offset.onScrollAxis() = if (isVertical) y else x

    awaitEachGesture {
        val down = awaitFirstDown()
        scroller.onPress(down.position.onScrollAxis())

        while (true) {
            val drag =
                if (isVertical) {
                    awaitVerticalDragOrCancellation(down.id)
                } else {
                    awaitHorizontalDragOrCancellation(down.id)
                }

            if (drag == null) {
                scroller.onGestureCancelled()
                break
            } else if (!drag.pressed) {
                scroller.onRelease()
                break
            } else {
                scroller.onMovePressed(drag.position.onScrollAxis())
            }
        }
    }
}

/**
 * The delay between the 1st and 2nd scroll while the scrollbar track is pressed outside the thumb.
 *
 * Matches the Swing scrollbar, whose repeat timer has a 300 ms initial delay (see `DefaultScrollBarUI`).
 */
internal val DELAY_BEFORE_SECOND_SCROLL_ON_TRACK_PRESS: Duration = 300.milliseconds

/**
 * The delay between each subsequent (after the 2nd) scroll while the scrollbar track is pressed outside the thumb.
 *
 * Matches the Swing scrollbar, whose repeat timer runs at 60 ms (see `DefaultScrollBarUI`).
 */
internal val DELAY_BETWEEN_SCROLLS_ON_TRACK_PRESS: Duration = 60.milliseconds

@Immutable
private data class ScrollbarDragModifier(
    val interactionSource: MutableInteractionSource,
    val draggedInteraction: MutableState<DragInteraction.Start?>,
    val sliderAdapter: SliderAdapter,
) : ModifierNodeElement<ScrollbarDragNode>() {
    override fun create() = ScrollbarDragNode(interactionSource, draggedInteraction, sliderAdapter)

    override fun update(node: ScrollbarDragNode) {
        node.interactionSource = interactionSource
        node.draggedInteraction = draggedInteraction
        node.sliderAdapter = sliderAdapter
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "scrollbarDrag"
        properties["interactionSource"] = interactionSource
        properties["draggedInteraction"] = draggedInteraction
        properties["sliderAdapter"] = sliderAdapter
    }
}

private class ScrollbarDragNode(
    var interactionSource: MutableInteractionSource,
    var draggedInteraction: MutableState<DragInteraction.Start?>,
    var sliderAdapter: SliderAdapter,
) : DelegatingNode() {
    init {
        delegate(
            SuspendingPointerInputModifierNode {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val interaction = DragInteraction.Start()

                    interactionSource.tryEmit(interaction)
                    draggedInteraction.value = interaction
                    sliderAdapter.onDragStarted()

                    var isSuccess = false
                    try {
                        isSuccess =
                            drag(down.id) { change ->
                                sliderAdapter.onDragDelta(change.positionChange())
                                change.consume()
                            }
                    } finally {
                        // This also runs when the node leaves the composition during a drag, for example when the
                        // content stops being scrollable. Otherwise the scrollbar stays in the dragged state.
                        val finishInteraction =
                            if (isSuccess) {
                                DragInteraction.Stop(interaction)
                            } else {
                                DragInteraction.Cancel(interaction)
                            }

                        interactionSource.tryEmit(finishInteraction)
                        draggedInteraction.value = null
                    }
                }
            }
        )
    }
}

@Immutable
private data class ScrollOnPressTrackModifier(
    val clickBehavior: TrackClickBehavior,
    val isVertical: Boolean,
    val reverseLayout: Boolean,
    val sliderAdapter: SliderAdapter,
) : ModifierNodeElement<ScrollOnPressTrackNode>() {
    override fun create() = ScrollOnPressTrackNode(clickBehavior, isVertical, reverseLayout, sliderAdapter)

    override fun update(node: ScrollOnPressTrackNode) {
        node.update(clickBehavior, isVertical, reverseLayout, sliderAdapter)
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "scrollOnPressTrack"
        properties["clickBehavior"] = clickBehavior
        properties["isVertical"] = isVertical
        properties["reverseLayout"] = reverseLayout
        properties["sliderAdapter"] = sliderAdapter
    }
}

private class ScrollOnPressTrackNode(
    var clickBehavior: TrackClickBehavior,
    var isVertical: Boolean,
    var reverseLayout: Boolean,
    var sliderAdapter: SliderAdapter,
) : DelegatingNode() {
    private val pointerInputNode =
        delegate(
            SuspendingPointerInputModifierNode {
                val scroller = TrackPressScroller(coroutineScope, sliderAdapter, reverseLayout, clickBehavior)

                detectScrollViaTrackGestures(isVertical = isVertical, scroller = scroller)
            }
        )

    fun update(
        clickBehavior: TrackClickBehavior,
        isVertical: Boolean,
        reverseLayout: Boolean,
        sliderAdapter: SliderAdapter,
    ) {
        val needsReset =
            this.clickBehavior != clickBehavior ||
                this.isVertical != isVertical ||
                this.reverseLayout != reverseLayout ||
                this.sliderAdapter != sliderAdapter

        if (needsReset) {
            this.clickBehavior = clickBehavior
            this.isVertical = isVertical
            this.reverseLayout = reverseLayout
            this.sliderAdapter = sliderAdapter

            // This cancels the current block and restarts it (recreating the scroller)
            // In other words, this `if` block is the "Key" equivalent
            pointerInputNode.resetPointerInputHandler()
        }
    }
}

internal class SliderAdapter(
    val adapter: ScrollbarAdapter,
    private val trackSize: Int,
    private val minHeight: Float,
    private val reverseLayout: Boolean,
    private val isVertical: Boolean,
    private val coroutineScope: CoroutineScope,
    private val scrollState: ScrollableState,
) {
    private val contentSize
        get() = adapter.contentSize

    private val visiblePart: Double
        get() {
            val contentSize = contentSize
            return if (contentSize == 0.0) {
                1.0
            } else {
                (adapter.viewportSize / contentSize).coerceAtMost(1.0)
            }
        }

    val thumbSize
        get() = (trackSize * visiblePart).coerceAtLeast(minHeight.toDouble())

    private val scrollScale: Double
        get() {
            val extraScrollbarSpace = trackSize - thumbSize
            val extraContentSpace = adapter.maxScrollOffset // == contentSize - viewportSize
            return if (extraContentSpace == 0.0) 1.0 else extraScrollbarSpace / extraContentSpace
        }

    private val rawPosition: Double
        get() = scrollScale * adapter.scrollOffset

    val position: Double
        get() = if (reverseLayout) trackSize - thumbSize - rawPosition else rawPosition

    val bounds
        get() = position..position + thumbSize

    // How much of the current drag was ignored because we've reached the end of the scrollbar area
    private var unscrolledDragDistance = 0.0

    /**
     * Stops a scroll in progress, such as the momentum of a trackpad gesture. A thumb drag and a track press call it
     * before they scroll, because the adapters scroll at [MutatePriority.Default], and that priority cannot cancel a
     * scroll at [MutatePriority.UserInput].
     */
    suspend fun stopScrollInProgress() {
        scrollState.stopScroll(MutatePriority.UserInput)
    }

    /** Called when the thumb dragging starts */
    fun onDragStarted() {
        unscrolledDragDistance = 0.0
        // The drag deltas wait for the same lock, so they apply after the stop.
        coroutineScope.launch(start = CoroutineStart.UNDISPATCHED) { dragMutex.withLock { stopScrollInProgress() } }
    }

    private suspend fun setPosition(value: Double) {
        val rawPosition =
            if (reverseLayout) {
                trackSize - thumbSize - value
            } else {
                value
            }
        adapter.scrollTo(rawPosition / scrollScale)
    }

    /**
     * Returns the scroll offset that moves the thumb to [trackOffset], in pixels from the visual start of the track. A
     * "Jump to spot" track click uses it.
     */
    fun scrollOffsetAt(trackOffset: Float): Double {
        if (trackSize <= 0) return 0.0
        val offsetFromFirstItem = if (reverseLayout) trackSize - trackOffset else trackOffset
        // The track can be shorter than the viewport, for example when it leaves the corner free for the other
        // scrollbar. A click at the end of the track must still reach the end of the content.
        return offsetFromFirstItem / trackSize * adapter.contentSize
    }

    private val dragMutex = Mutex()

    /** Called on every movement while dragging the thumb */
    fun onDragDelta(offset: Offset) {
        // A thumb that fills the track, or is longer than the track, has no room to move.
        if (thumbSize >= trackSize) return

        coroutineScope.launch(start = CoroutineStart.UNDISPATCHED) {
            // Mutex is used to ensure that all earlier drag deltas were applied
            // before calculating a new raw position
            dragMutex.withLock {
                val dragDelta = if (isVertical) offset.y else offset.x
                val maxScrollPosition = adapter.maxScrollOffset * scrollScale
                val currentPosition = position
                val targetPosition =
                    (currentPosition + dragDelta + unscrolledDragDistance).coerceIn(0.0, maxScrollPosition)
                val sliderDelta = targetPosition - currentPosition

                // Have to add to position for smooth content scroll if the items are of different
                // size
                val newPos = position + sliderDelta
                setPosition(newPos)
                unscrolledDragDistance += dragDelta - sliderDelta
            }
        }
    }
}

/**
 * A [ScrollbarAdapter] for a [ScrollableState] that reports its metrics through a [ScrollIndicatorState]. The scrollbar
 * uses it for any state type that has no adapter of its own.
 *
 * A [ScrollbarAdapter] reports the offset from the first item, and the scrollbar reverses the thumb itself.
 * [ScrollIndicatorState.scrollOffset] is the offset from the visual start edge, also in a reversed layout, so this
 * adapter converts it when [reverseLayout] is true.
 *
 * @param scrollState The state that the adapter scrolls.
 * @param indicatorState The metrics of [scrollState].
 * @param reverseLayout The `reverseLayout` value of the scrollbar, without the reversal for a right-to-left layout. In
 *   a right-to-left layout, the scrollbar reverses a horizontal thumb, but [ScrollIndicatorState.scrollOffset] is
 *   already the offset from the right edge.
 */
internal class ScrollIndicatorScrollbarAdapter(
    private val scrollState: ScrollableState,
    private val indicatorState: ScrollIndicatorState,
    private val reverseLayout: Boolean,
) : ScrollbarAdapter {
    override val scrollOffset: Double
        get() {
            val visualOffset = indicatorState.scrollOffset.knownOrZero()
            return if (reverseLayout) (maxScrollOffset - visualOffset).coerceAtLeast(0.0) else visualOffset
        }

    override val contentSize: Double
        get() = indicatorState.contentSize.knownOrZero()

    override val viewportSize: Double
        get() = indicatorState.viewportSize.knownOrZero()

    override suspend fun scrollTo(scrollOffset: Double) {
        // An infinite or NaN target cannot be rounded to a pixel.
        if (!scrollOffset.isFinite()) return
        // The state keeps the sub-pixel part of each delta. A fractional target would add that part twice.
        scrollState.scrollBy((scrollOffset.roundToInt() - this.scrollOffset).toFloat())
    }

    // The state reports Int.MAX_VALUE for a value that it does not know yet.
    private fun Int.knownOrZero(): Double = if (this == Int.MAX_VALUE) 0.0 else toDouble()
}
