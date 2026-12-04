// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.icons.impl.rendering

import com.intellij.platform.icons.rendering.MutableIconUpdateFlow
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.MutableSharedFlow

abstract class MutableIconUpdateFlowBase : MutableIconUpdateFlow {
    private val updateCounter = AtomicInteger()

    /**
     * Keeps the last update for a collector that is busy. Without a buffer, [MutableSharedFlow.tryEmit] fails while a
     * collector handles an update, and the update is lost. Only the last update matters, so an older one is dropped.
     */
    private val underlayingFlow =
        MutableSharedFlow<Int>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /**
     * The time of the last delayed update. It starts at 0, so the first delayed update is never dropped. Delayed
     * updates run in coroutines on several threads, so the time is atomic.
     */
    private val lastDelayedUpdate = AtomicLong(0L)

    protected var stopwatch: Long
        get() = lastDelayedUpdate.get()
        set(value) = lastDelayedUpdate.set(value)

    protected val minimalUpdateMillis: Long = 1000L / 60L // Use actual fps?

    /**
     * Returns `true` if an update came less than [minimalUpdateMillis] ago, so this update is dropped. Otherwise it
     * records the time of this update. When two threads check at the same time, only one of them records its update.
     */
    protected fun handleRateLimiting(): Boolean {
        val now = System.currentTimeMillis()
        val last = lastDelayedUpdate.get()
        if (now - last < minimalUpdateMillis) return true
        return !lastDelayedUpdate.compareAndSet(last, now)
    }

    /**
     * Sends an update at once. It is not rate limited: an update can be the last one, such as a deferred icon that gets
     * done, and the buffer keeps only the last update for a busy collector.
     */
    override fun triggerUpdate() {
        val updateId = updateCounter.incrementAndGet()
        underlayingFlow.tryEmit(updateId)
    }

    override fun triggerDelayedUpdate(delay: Long) {
        underlayingFlow.emitDelayed(delay, updateCounter.incrementAndGet())
    }

    protected abstract fun MutableSharedFlow<Int>.emitDelayed(delay: Long, value: Int)

    override suspend fun collect(collector: FlowCollector<Int>) {
        underlayingFlow.collect(collector)
    }
}
