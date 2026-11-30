// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.util.messages.impl

import com.intellij.util.messages.Topic
import java.lang.ref.WeakReference
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue

private val isComputationIncomplete = ThreadLocal.withInitial { false }

/**
 * Marks the computation of the subscribers that runs in this thread as incomplete, so that [SubscriberCache.getOrCompute]
 * delivers with its result but does not cache it.
 */
internal fun markSubscriberComputationIncomplete() {
  isComputationIncomplete.set(true)
}

/**
 * The arrays of an immediate delivery topic that computations delivered with and did not cache.
 * [SubscriberCache.removeAndForEachDelivered] visits them, so that a disposed handler can be marked in them too.
 * The references are weak: an array is needed only while its delivery goes on.
 */
private class UncachedArrays {
  private val references = ConcurrentLinkedQueue<WeakReference<Array<Any?>>>()

  fun add(array: Array<Any?>) {
    references.removeIf { it.get() == null }
    references.add(WeakReference(array))
  }

  fun forEachLive(action: (Array<Any?>) -> Unit) {
    for (reference in references) {
      reference.get()?.let(action)
    }
  }
}

/**
 * A value of the map of [SubscriberCache].
 * [uncached] is shared by a [PendingComputation] and the [CachedSubscribers] that replaces it, and is `null` for a topic
 * without immediate delivery.
 */
private sealed class CacheEntry(@JvmField val uncached: UncachedArrays?)

/** Stands in the map for the computations that run now. An invalidation removes it, so a computation cannot put a stale value. */
private class PendingComputation(uncached: UncachedArrays?) : CacheEntry(uncached)

private class CachedSubscribers(@JvmField val array: Array<Any?>, uncached: UncachedArrays?) : CacheEntry(uncached)

/**
 * Caches the subscribers of each topic of one bus.
 *
 * [getOrCompute] computes the subscribers outside of the map, not in `ConcurrentHashMap.computeIfAbsent`.
 * The computation creates the lazy listeners, and a listener constructor can subscribe or publish to the same bus.
 *
 * Before the computation, the map holds a [PendingComputation] for the topic, and the computation replaces exactly that one.
 * An invalidation removes it, so the replace fails, and the computation delivers with its array without caching it.
 * For an immediate delivery topic, [removeAndForEachDelivered] must visit every array that a delivery goes on with.
 * So such an uncached array goes to [UncachedArrays], and a computation that overlaps an invalidation runs again.
 */
internal class SubscriberCache {
  private val map = ConcurrentHashMap<Topic<*>, CacheEntry>()

  fun getOrCompute(topic: Topic<*>, compute: (Topic<*>) -> Array<Any?>): Array<Any?> {
    while (true) {
      val observed = when (val entry = map.get(topic) ?: newPendingComputation(topic).let { map.putIfAbsent(topic, it) ?: it }) {
        is CachedSubscribers -> return entry.array
        is PendingComputation -> entry
      }

      val outerIsIncomplete = isComputationIncomplete.get()
      isComputationIncomplete.set(false)
      val computed: Array<Any?>
      val isIncomplete: Boolean
      try {
        computed = compute(topic)
        isIncomplete = isComputationIncomplete.get()
      }
      finally {
        isComputationIncomplete.set(outerIsIncomplete)
      }

      if (!isIncomplete) {
        if (map.replace(topic, observed, CachedSubscribers(computed, observed.uncached))) {
          return computed
        }
        (map.get(topic) as? CachedSubscribers)?.let {
          return it.array
        }
      }

      val uncached = observed.uncached
      // an empty array holds no handler to mark
      if (uncached == null || computed.isEmpty()) {
        return computed
      }

      uncached.add(computed)
      // an invalidation after the start of the computation can be a disposed handler that the array still holds
      if (map.get(topic)?.uncached === uncached) {
        return computed
      }
    }
  }

  /** Returns `false` when the map held nothing for [topic]. */
  fun remove(topic: Topic<*>): Boolean = map.remove(topic) != null

  /**
   * Removes the subscribers of [topic] and calls [action] for each array that a delivery of [topic] can go on with:
   * the cached one and, for an immediate delivery topic, the uncached ones.
   * Returns `false` when the map held nothing for [topic].
   */
  fun removeAndForEachDelivered(topic: Topic<*>, action: (Array<Any?>) -> Unit): Boolean {
    val removed = map.remove(topic) ?: return false
    if (removed is CachedSubscribers) {
      action(removed.array)
    }
    removed.uncached?.forEachLive(action)
    return true
  }

  fun removeIf(predicate: (Topic<*>) -> Boolean) {
    map.keys.removeIf(predicate)
  }

  fun clear() {
    map.clear()
  }
}

private fun newPendingComputation(topic: Topic<*>): PendingComputation {
  return PendingComputation(if (topic.isImmediateDelivery) UncachedArrays() else null)
}
