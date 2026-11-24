// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.icons.impl.rendering

import com.intellij.platform.icons.rendering.MutableIconUpdateFlow
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.MutableSharedFlow
import org.jetbrains.annotations.ApiStatus

private const val NEVER: Long = Long.MIN_VALUE
private const val NANOS_IN_MILLI: Long = 1_000_000L

/**
 * The value of `trailingUpdateId` when no trailing update is scheduled. The update ids start at 1, so a delayed update
 * gets this id only after the counter wraps.
 */
private const val NO_UPDATE: Int = 0

/**
 * An update flow that limits its updates to one in [minimalUpdateMillis]. A [triggerUpdate] in that time is not lost: one
 * trailing update comes at the end of that time, so the last update always reaches the collectors. A
 * [triggerDelayedUpdate] that wakes in that time is dropped, because the update of that time covers it. So the delayed
 * updates of an animation that paints in many places give one update. The limit uses a monotonic clock, so a coarse or
 * a changed wall clock does not drop an update.
 */
abstract class MutableIconUpdateFlowBase : MutableIconUpdateFlow {
    private val updateCounter = AtomicInteger()

    /**
     * The updates. The flow keeps the last update, so an update does not wait for a collector, and a collector that
     * starts later still gets it. For example, a Compose icon starts to collect after its first measure.
     */
    private val underlyingFlow = MutableSharedFlow<Int>(replay = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** The [nanoTime] of the last update, or [NEVER]. The first update is not limited. */
    private val lastUpdateNanos = AtomicLong(NEVER)

    /**
     * The id of the scheduled trailing update, or [NO_UPDATE]. The updates in one limit share it. If the coroutine of
     * the trailing update is cancelled during its delay, the id stays, and a [triggerUpdate] in a limit is lost after
     * that.
     */
    private val trailingUpdateId = AtomicInteger(NO_UPDATE)

    /** The [lastUpdateNanos] when the trailing update was scheduled. A later update covers the trailing update. */
    @Volatile
    private var trailingUpdateAfter: Long = NEVER

    /** The wall clock time of the last update in milliseconds. The limit does not use it. */
    @Volatile
    protected var stopwatch: Long = 0L
    protected val minimalUpdateMillis: Long = 1000L / 60L // Use actual fps?

    /** The monotonic clock of the limit, in nanoseconds. A test can replace it. */
    @ApiStatus.Internal
    protected open fun nanoTime(): Long = System.nanoTime()

    /** Returns `true` if the limit does not allow an update now. Else it starts an update and returns `false`. */
    protected fun handleRateLimiting(): Boolean {
        while (true) {
            val now = nanoTime()
            val last = lastUpdateNanos.get()
            if (last != NEVER && now - last < minimalUpdateMillis * NANOS_IN_MILLI) return true
            if (lastUpdateNanos.compareAndSet(last, now)) {
                stopwatch = System.currentTimeMillis()
                return false
            }
        }
    }

    /**
     * Returns `true` if the delayed update [updateId] can emit now. An implementation of [emitDelayed] calls it after the
     * delay, and drops the update for `false`.
     *
     * The trailing update of [triggerUpdate] waits until the limit allows it, so it is not lost. It is dropped only when
     * an update started after it was scheduled, because that update covers it. Any other delayed update is dropped when
     * it wakes in the limit.
     */
    @ApiStatus.Internal
    protected suspend fun admitDelayedUpdate(updateId: Int): Boolean {
        if (updateId == NO_UPDATE || updateId != trailingUpdateId.get()) return !handleRateLimiting()
        try {
            while (true) {
                if (lastUpdateNanos.get() != trailingUpdateAfter) return false
                if (!handleRateLimiting()) return true
                delay(remainingLimitMillis())
            }
        } finally {
            // after the update started, so that a triggerUpdate before this point does not schedule a second update
            trailingUpdateId.compareAndSet(updateId, NO_UPDATE)
        }
    }

    /** The time in milliseconds until the limit allows an update, from 1 to [minimalUpdateMillis]. */
    private fun remainingLimitMillis(): Long {
        val elapsed = nanoTime() - lastUpdateNanos.get()
        val remaining = minimalUpdateMillis * NANOS_IN_MILLI - elapsed
        return ((remaining + NANOS_IN_MILLI - 1) / NANOS_IN_MILLI).coerceIn(1L, minimalUpdateMillis)
    }

    override fun triggerUpdate() {
        if (handleRateLimiting()) {
            // one trailing update at the end of the limit covers all the updates in it
            if (trailingUpdateId.get() != NO_UPDATE) return
            val after = lastUpdateNanos.get()
            val updateId = updateCounter.incrementAndGet()
            if (trailingUpdateId.compareAndSet(NO_UPDATE, updateId)) {
                trailingUpdateAfter = after
                underlyingFlow.emitDelayed(remainingLimitMillis(), updateId)
            }
            return
        }
        val updateId = updateCounter.incrementAndGet()
        underlyingFlow.tryEmit(updateId)
    }

    override fun triggerDelayedUpdate(delay: Long) {
        underlyingFlow.emitDelayed(delay, updateCounter.incrementAndGet())
    }

    /**
     * Emits [value] after [delay] milliseconds. For a [delay] other than 0, the implementation calls [admitDelayedUpdate]
     * after the delay, and does not emit for `false`.
     */
    protected abstract fun MutableSharedFlow<Int>.emitDelayed(delay: Long, value: Int)

    override suspend fun collect(collector: FlowCollector<Int>) {
        underlyingFlow.collect(collector)
    }
}
