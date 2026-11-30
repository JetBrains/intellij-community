// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.util.messages.impl

import com.intellij.util.messages.Topic
import java.lang.ref.WeakReference
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger

private val isComputationIncomplete = ThreadLocal.withInitial { false }

/**
 * Marks the computation of the subscribers that runs in this thread as incomplete, so that [SubscriberCache.getOrCompute]
 * delivers with its result but does not cache it.
 */
internal fun markSubscriberComputationIncomplete() {
  isComputationIncomplete.set(true)
}

/**
 * The arrays of an immediate delivery topic that a delivery can go on with, but that the cache does not hold:
 * an array that a computation delivered with and did not cache, and a cached array after its invalidation.
 * [SubscriberCache.removeAndForEachDelivered] visits them, so that a disposed handler can be marked in them too.
 * The references are weak: an array is needed only while its delivery goes on.
 *
 * One instance stays with a topic for the life of the cache, so that each later invalidation visits the arrays too.
 */
private class DeliveredArrays {
  private val references = ConcurrentLinkedQueue<WeakReference<Array<Any?>>>()

  /** Grows at each invalidation, so that a computation can see an invalidation that overlaps it. */
  @JvmField
  val invalidationCount: AtomicInteger = AtomicInteger()

  fun add(array: Array<Any?>) {
    // an empty array holds no handler to mark, and the shared empty array is never collected
    if (array.isEmpty()) {
      return
    }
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
 * [delivered] is `null` for a topic without immediate delivery.
 */
private sealed class CacheEntry(@JvmField val delivered: DeliveredArrays?)

/** Stands in the map for the computations that run now. An invalidation replaces it, so a computation cannot put a stale value. */
private class PendingComputation(delivered: DeliveredArrays?) : CacheEntry(delivered)

private class CachedSubscribers(@JvmField val array: Array<Any?>, delivered: DeliveredArrays?) : CacheEntry(delivered)

/**
 * Caches the subscribers of each topic of one bus.
 *
 * [getOrCompute] computes the subscribers outside of the map, not in `ConcurrentHashMap.computeIfAbsent`.
 * The computation creates the lazy listeners, and a listener constructor can subscribe or publish to the same bus.
 *
 * Before the computation, the map holds a [PendingComputation] for the topic, and the computation replaces exactly that one.
 * An invalidation removes it, so the replace fails, and the computation delivers with its array without caching it.
 *
 * For an immediate delivery topic, [removeAndForEachDelivered] must visit every array that a delivery goes on with.
 * So an invalidation replaces the entry with a new [PendingComputation] that keeps the [DeliveredArrays] of the topic.
 * An uncached array goes to [DeliveredArrays], and a computation that overlaps an invalidation runs again.
 */
internal class SubscriberCache {
  private val map = ConcurrentHashMap<Topic<*>, CacheEntry>()

  fun getOrCompute(topic: Topic<*>, compute: (Topic<*>) -> Array<Any?>): Array<Any?> {
    while (true) {
      val observed = when (val entry = map.get(topic) ?: newPendingComputation(topic).let { map.putIfAbsent(topic, it) ?: it }) {
        is CachedSubscribers -> return entry.array
        is PendingComputation -> entry
      }

      val delivered = observed.delivered
      val invalidationCount = delivered?.invalidationCount?.get() ?: 0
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
        if (map.replace(topic, observed, CachedSubscribers(computed, delivered))) {
          return computed
        }
        (map.get(topic) as? CachedSubscribers)?.let {
          return it.array
        }
      }

      if (delivered == null || computed.isEmpty()) {
        return computed
      }

      delivered.add(computed)
      // an invalidation after the start of the computation can be a disposed handler that the array still holds
      if (delivered.invalidationCount.get() == invalidationCount) {
        return computed
      }
    }
  }

  fun remove(topic: Topic<*>) {
    invalidate(topic, action = null)
  }

  /**
   * Removes the subscribers of [topic] and calls [action] for each array that a delivery of [topic] can go on with:
   * the cached one and the ones of [DeliveredArrays]. [topic] must have immediate delivery.
   */
  fun removeAndForEachDelivered(topic: Topic<*>, action: (Array<Any?>) -> Unit) {
    invalidate(topic, action)
  }

  /**
   * Removes the entries of the topics that match [predicate], with their [DeliveredArrays].
   * Unlike [remove], it does not keep an entry: the key would keep the topic and the class loader of its plugin.
   */
  fun removeIf(predicate: (Topic<*>) -> Boolean) {
    map.keys.removeIf(predicate)
  }

  /** Removes all entries, with their [DeliveredArrays], as [removeIf] does. A plugin unload calls it. */
  fun clear() {
    map.clear()
  }

  private fun invalidate(topic: Topic<*>, action: ((Array<Any?>) -> Unit)?) {
    if (!topic.isImmediateDelivery) {
      map.remove(topic)
      return
    }

    while (true) {
      val entry = map.get(topic) ?: return
      val delivered = entry.delivered!!
      // add before the replace, so that an invalidation right after this one visits the array too
      if (entry is CachedSubscribers) {
        delivered.add(entry.array)
      }
      if (map.replace(topic, entry, PendingComputation(delivered))) {
        delivered.invalidationCount.incrementAndGet()
        action?.let { delivered.forEachLive(it) }
        return
      }
    }
  }
}

private fun newPendingComputation(topic: Topic<*>): PendingComputation {
  return PendingComputation(if (topic.isImmediateDelivery) DeliveredArrays() else null)
}
