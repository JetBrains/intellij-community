// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.jewel.ui.component

import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.gestures.Scrollable2DState
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.awtEventOrNull
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import java.awt.event.MouseWheelEvent
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.skiko.OS
import org.jetbrains.skiko.hostOs

/**
 * Scrolls the content of a 2D container with the mouse wheel and the trackpad over one of its scrollbars, as over the
 * content and as in Swing's `JBScrollPane`. The wheel picks the axis, and the distance follows the size of the
 * container, not the thickness of the scrollbar. A notched wheel scrolls smoothly, and a trackpad applies its deltas at
 * once. The event goes on to a parent when the content cannot scroll in its direction.
 *
 * When [contentScrollState] is not null, it scrolls both axes. Otherwise each axis scrolls its own state.
 * [containerSize] gives the distance of one wheel step.
 */
internal fun Modifier.scrollbarWheel(
    horizontalScrollState: ScrollableState,
    verticalScrollState: ScrollableState,
    contentScrollState: Scrollable2DState?,
    layoutDirection: LayoutDirection,
    containerSize: () -> IntSize,
): Modifier =
    pointerInput(horizontalScrollState, verticalScrollState, contentScrollState, layoutDirection) {
        val isRtl = layoutDirection == LayoutDirection.Rtl
        coroutineScope {
            val scrollers =
                if (contentScrollState != null) {
                    listOf(WheelScroller(TwoAxisWheelTarget(contentScrollState), this, this@pointerInput))
                } else {
                    listOf(
                        WheelScroller(OneAxisWheelTarget(horizontalScrollState, false, isRtl), this, this@pointerInput),
                        WheelScroller(OneAxisWheelTarget(verticalScrollState, true, isRtl), this, this@pointerInput),
                    )
                }
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent()
                    if (event.type != PointerEventType.Scroll) continue
                    val changes = event.changes.filter { !it.isConsumed }
                    if (changes.isEmpty()) continue

                    val wheel = changes.fold(Offset.Zero) { total, change -> total + change.scrollDelta }
                    val size = containerSize()
                    val delta =
                        Offset(
                            event.wheelDeltaToPixels(wheel.x, size.width, this),
                            event.wheelDeltaToPixels(wheel.y, size.height, this),
                        )
                    val isPrecise = event.isPreciseWheel
                    var scrolls = false
                    for (scroller in scrollers) scrolls = scroller.offer(delta, isPrecise) || scrolls
                    if (scrolls) changes.forEach { it.consume() }
                }
            }
        }
    }

/**
 * The state that a [WheelScroller] scrolls. Deltas are in wheel space: a positive `y` scrolls down, and a positive `x`
 * scrolls toward the right.
 */
private interface WheelTarget {
    /** The part of [delta] that this target scrolls. */
    fun project(delta: Offset): Offset

    fun canScroll(delta: Offset): Boolean

    /** Runs [block] in one scroll of the state, at the priority of user input. */
    suspend fun scroll(block: suspend (scrollBy: (Offset) -> Offset) -> Unit)
}

private class OneAxisWheelTarget(
    private val state: ScrollableState,
    private val isVertical: Boolean,
    private val isRtl: Boolean,
) : WheelTarget {
    // A horizontal scroll goes toward the start edge when the wheel turns to the right in a right-to-left layout.
    private fun toState(delta: Offset): Float = if (isVertical) delta.y else if (isRtl) -delta.x else delta.x

    private fun toWheel(distance: Float): Offset =
        if (isVertical) Offset(0f, distance) else Offset(if (isRtl) -distance else distance, 0f)

    override fun project(delta: Offset): Offset = toWheel(toState(delta))

    override fun canScroll(delta: Offset): Boolean {
        val distance = toState(delta)
        return (distance > 0f && state.canScrollForward) || (distance < 0f && state.canScrollBackward)
    }

    override suspend fun scroll(block: suspend (scrollBy: (Offset) -> Offset) -> Unit) {
        state.scroll(MutatePriority.UserInput) {
            val scope = this
            block { delta -> toWheel(scope.scrollBy(toState(delta))) }
        }
    }
}

/**
 * The deltas of [Scrollable2DState] tell how far the content moves, which is the opposite of the wheel. The state
 * applies the right-to-left layout itself.
 */
private class TwoAxisWheelTarget(private val state: Scrollable2DState) : WheelTarget {
    override fun project(delta: Offset): Offset = delta

    override fun canScroll(delta: Offset): Boolean = state.canScroll(-delta)

    override suspend fun scroll(block: suspend (scrollBy: (Offset) -> Offset) -> Unit) {
        state.scroll(MutatePriority.UserInput) {
            val scope = this
            block { delta -> -scope.scrollBy(-delta) }
        }
    }
}

private class WheelDelta(val delta: Offset, val isPrecise: Boolean)

/**
 * Scrolls a [WheelTarget] as Compose scrolls content with the wheel: one scroll of the state serves the events that
 * arrive less than [SESSION_TIMEOUT_MILLIS] apart, a precise delta applies at once, and a notched one animates.
 */
private class WheelScroller(
    private val target: WheelTarget,
    private val scope: CoroutineScope,
    private val density: Density,
) {
    private val pending = Channel<WheelDelta>(Channel.UNLIMITED)
    private var session: Job? = null

    /** Scrolls by [delta] when the target can scroll in its direction, and returns whether it does. */
    fun offer(delta: Offset, isPrecise: Boolean): Boolean {
        val own = target.project(delta)
        if (own == Offset.Zero || !target.canScroll(own)) return false
        pending.trySend(WheelDelta(own, isPrecise))
        if (session?.isActive != true) session = scope.launch { target.scroll { scrollBy -> runSession(scrollBy) } }
        return true
    }

    private suspend fun runSession(scrollBy: (Offset) -> Offset) {
        val threshold = with(density) { ANIMATION_THRESHOLD.toPx() }
        var next = pending.tryReceive().getOrNull()
        while (next != null) {
            var delta = next.delta
            var isPrecise = next.isPrecise
            while (true) {
                val more = pending.tryReceive().getOrNull() ?: break
                delta += more.delta
                isPrecise = isPrecise && more.isPrecise
            }
            if (isPrecise || delta.getDistance() < threshold) scrollBy(delta) else animate(delta, scrollBy)
            next = pending.tryReceive().getOrNull() ?: withTimeoutOrNull(SESSION_TIMEOUT_MILLIS) { pending.receive() }
        }
    }

    /**
     * Moves by [distance] at a constant speed, and adds the notches that come in the meantime to the rest of the
     * distance. Stops at the end of the range.
     */
    private suspend fun animate(distance: Offset, scrollBy: (Offset) -> Offset) {
        val speed = with(density) { ANIMATION_SPEED.toPx() }
        var remaining = distance
        var timeLeftMillis = durationMillis(remaining, speed)
        var lastFrameMillis = withFrameMillis { it }
        while (remaining.getDistance() > MIN_DELTA_PX) {
            val frameMillis = withFrameMillis { it }
            val elapsedMillis = (frameMillis - lastFrameMillis).toFloat()
            lastFrameMillis = frameMillis

            var more = pending.tryReceive().getOrNull()
            if (more != null) {
                while (more != null) {
                    remaining += more.delta
                    more = pending.tryReceive().getOrNull()
                }
                timeLeftMillis = durationMillis(remaining, speed)
            }

            val step = remaining * (elapsedMillis / timeLeftMillis).coerceAtMost(1f)
            timeLeftMillis = (timeLeftMillis - elapsedMillis).coerceAtLeast(1f)
            val consumed = scrollBy(step)
            remaining -= step
            if ((step - consumed).getDistance() > MIN_DELTA_PX) return
        }
    }

    private fun durationMillis(distance: Offset, speed: Float): Float =
        (distance.getDistance() / speed).coerceIn(1f, MAX_ANIMATION_DURATION_MILLIS.toFloat())
}

/** Whether the wheel event comes from a trackpad or a free wheel, by the rule of Compose for desktop. */
private val PointerEvent.isPreciseWheel: Boolean
    get() {
        val awtEvent = awtEventOrNull as? MouseWheelEvent ?: return false
        return hostOs != OS.Windows && abs(awtEvent.preciseWheelRotation - awtEvent.wheelRotation) > 0.001
    }

// The values of the wheel animation of Compose for desktop.
private val ANIMATION_THRESHOLD = 6.dp
private val ANIMATION_SPEED = 1.dp // per millisecond
private const val MAX_ANIMATION_DURATION_MILLIS = 100
private const val SESSION_TIMEOUT_MILLIS = 50L
private const val MIN_DELTA_PX = 0.5f
