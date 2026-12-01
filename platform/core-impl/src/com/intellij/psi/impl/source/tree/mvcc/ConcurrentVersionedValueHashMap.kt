// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.psi.impl.source.tree.mvcc

import org.jetbrains.annotations.ApiStatus
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentMap
import java.util.function.BiConsumer
import java.util.function.BiFunction
import java.util.function.Function

/**
 * A concurrent map that stores strong keys and strong [versioned][VersionedPsiReference] values.
 *
 * Semantics is similar to [ConcurrentWeakVersionedValueHashMap]
 *
 * Each write records a mapping for the current PSI version.
 * Older snapshots and forked timelines keep their own view of the map until cleanup removes stale versions.
 */
@ApiStatus.Internal
class ConcurrentVersionedValueHashMap<K : Any, V : Any> private constructor(
  private val actualMap: ConcurrentMap<K, VersionedPayloadMap>,
) : ConcurrentMap<K, V>, PsiVersionCleanable {

  constructor() : this(ConcurrentHashMap())

  constructor(initialCapacity: Int, loadFactor: Float, concurrencyLevel: Int) :
    this(ConcurrentHashMap(initialCapacity, loadFactor, concurrencyLevel))

  override val entries: MutableSet<MutableMap.MutableEntry<K, V>>
    get() = EntrySet()

  override fun isEmpty(): Boolean = size == 0

  override fun containsKey(key: K): Boolean = get(key) != null

  override fun containsValue(value: V?): Boolean {
    return value != null && entrySnapshotForCurrentVersion().any { it.second == value }
  }

  override fun get(key: K): V? {
    return actualMap[key]?.getValue()
  }

  override fun put(key: K, value: V): V? {
    val version = InternalPsiVersioning.getCurrentPsiVersion()
    var previousValue: V? = null
    actualMap.compute(key) { _, payloadMap ->
      val actualPayloadMap = payloadMap ?: VersionedPayloadMap.empty()
      previousValue = actualPayloadMap.getVersionedValue(version)
      actualPayloadMap.withPayload(version, value)
    }
    return previousValue
  }

  override fun remove(key: K): V? {
    val version = InternalPsiVersioning.getCurrentPsiVersion()
    var removedValue: V? = null
    actualMap.computeIfPresent(key) { _, payloadMap ->
      removedValue = payloadMap.getVersionedValue(version)
      if (removedValue == null) {
        return@computeIfPresent keepPayloadMapIfNeeded(payloadMap)
      }
      keepPayloadMapIfNeeded(payloadMap.withPayload(version, null))
    }
    return removedValue
  }

  override val size: Int
    get() = entrySnapshotForCurrentVersion().size

  override val keys: MutableSet<K>
    get() = entrySnapshotForCurrentVersion().mapTo(LinkedHashSet()) { it.first }

  override val values: MutableCollection<V>
    get() = entrySnapshotForCurrentVersion().mapTo(ArrayList()) { it.second }

  override fun forEach(action: BiConsumer<in K, in V>) {
    for ((key, value) in entrySnapshotForCurrentVersion()) {
      action.accept(key, value)
    }
  }

  override fun putIfAbsent(key: K, value: V): V? {
    val version = InternalPsiVersioning.getCurrentPsiVersion()
    var previousValue: V? = null
    actualMap.compute(key) { _, payloadMap ->
      val currentValue = payloadMap?.getVersionedValue(version)
      if (currentValue != null) {
        previousValue = currentValue
        return@compute payloadMap
      }

      val actualPayloadMap = payloadMap ?: VersionedPayloadMap.empty()
      actualPayloadMap.withPayload(version, value)
    }
    return previousValue
  }

  override fun remove(key: K, value: V): Boolean {
    val version = InternalPsiVersioning.getCurrentPsiVersion()
    var removed = false
    actualMap.computeIfPresent(key) { _, payloadMap ->
      val currentValue = payloadMap.getVersionedValue(version)
      if (currentValue == value) {
        removed = true
        return@computeIfPresent keepPayloadMapIfNeeded(payloadMap.withPayload(version, null))
      }
      keepPayloadMapIfNeeded(payloadMap)
    }
    return removed
  }

  override fun putAll(from: Map<out K, V>) {
    for ((key, value) in from) {
      put(key, value)
    }
  }

  override fun clear() {
    for (key in actualMap.keys) {
      remove(key)
    }
  }

  override fun replace(key: K, oldValue: V, newValue: V): Boolean {
    val version = InternalPsiVersioning.getCurrentPsiVersion()
    var replaced = false
    actualMap.computeIfPresent(key) { _, payloadMap ->
      val currentValue = payloadMap.getVersionedValue(version)
      if (currentValue == oldValue) {
        replaced = true
        return@computeIfPresent keepPayloadMapIfNeeded(payloadMap.withPayload(version, newValue))
      }
      keepPayloadMapIfNeeded(payloadMap)
    }
    return replaced
  }

  override fun replace(key: K, value: V): V? {
    val version = InternalPsiVersioning.getCurrentPsiVersion()
    var previousValue: V? = null
    actualMap.computeIfPresent(key) { _, payloadMap ->
      val currentValue = payloadMap.getVersionedValue(version)
      if (currentValue == null) {
        return@computeIfPresent keepPayloadMapIfNeeded(payloadMap)
      }
      previousValue = currentValue
      keepPayloadMapIfNeeded(payloadMap.withPayload(version, value))
    }
    return previousValue
  }

  override fun replaceAll(function: BiFunction<in K, in V, out V?>) {
    for ((key, initialValue) in entrySnapshotForCurrentVersion()) {
      var oldValue = initialValue
      while (true) {
        val newValue = function.apply(key, oldValue)
        val replaced = if (newValue == null) remove(key, oldValue) else replace(key, oldValue, newValue)
        if (replaced) {
          break
        }
        oldValue = get(key) ?: break
      }
    }
  }

  override fun computeIfAbsent(key: K, mappingFunction: Function<in K, out V?>): V? {
    val version = InternalPsiVersioning.getCurrentPsiVersion()
    var result: V? = null
    actualMap.compute(key) { _, payloadMap ->
      val currentValue = payloadMap?.getVersionedValue(version)
      if (currentValue != null) {
        result = currentValue
        return@compute payloadMap
      }

      val newValue = mappingFunction.apply(key)
      if (newValue == null) {
        return@compute payloadMap?.let { keepPayloadMapIfNeeded(it) }
      }

      val actualPayloadMap = payloadMap ?: VersionedPayloadMap.empty()
      result = newValue
      actualPayloadMap.withPayload(version, newValue)
    }
    return result
  }

  override fun computeIfPresent(key: K, remappingFunction: BiFunction<in K, in V, out V?>): V? {
    val version = InternalPsiVersioning.getCurrentPsiVersion()
    var result: V? = null
    actualMap.computeIfPresent(key) { _, payloadMap ->
      val currentValue = payloadMap.getVersionedValue(version)
      if (currentValue == null) {
        return@computeIfPresent keepPayloadMapIfNeeded(payloadMap)
      }

      val newValue = remappingFunction.apply(key, currentValue)
      val newPayloadMap = if (newValue == null) {
        payloadMap.withPayload(version, null)
      }
      else {
        result = newValue
        payloadMap.withPayload(version, newValue)
      }
      keepPayloadMapIfNeeded(newPayloadMap)
    }
    return result
  }

  override fun compute(key: K, remappingFunction: BiFunction<in K, in V?, out V?>): V? {
    val version = InternalPsiVersioning.getCurrentPsiVersion()
    var result: V? = null
    actualMap.compute(key) { _, payloadMap ->
      val currentValue = payloadMap?.getVersionedValue(version)
      val newValue = remappingFunction.apply(key, currentValue)
      if (newValue == null) {
        if (currentValue == null) {
          return@compute payloadMap?.let { keepPayloadMapIfNeeded(it) }
        }
        return@compute keepPayloadMapIfNeeded(payloadMap.withPayload(version, null))
      }

      val actualPayloadMap = payloadMap ?: VersionedPayloadMap.empty()
      result = newValue
      actualPayloadMap.withPayload(version, newValue)
    }
    return result
  }

  override fun merge(key: K, value: V, remappingFunction: BiFunction<in V, in V, out V?>): V? {
    val version = InternalPsiVersioning.getCurrentPsiVersion()
    var result: V? = null
    actualMap.compute(key) { _, payloadMap ->
      val currentValue = payloadMap?.getVersionedValue(version)
      if (currentValue == null) {
        val actualPayloadMap = payloadMap ?: VersionedPayloadMap.empty()
        result = value
        return@compute actualPayloadMap.withPayload(version, value)
      }

      val newValue = remappingFunction.apply(currentValue, value)
      val newPayloadMap = if (newValue == null) {
        payloadMap.withPayload(version, null)
      }
      else {
        result = newValue
        payloadMap.withPayload(version, newValue)
      }
      keepPayloadMapIfNeeded(newPayloadMap)
    }
    return result
  }

  private fun entrySnapshotForCurrentVersion(): List<Pair<K, V>> {
    val version = InternalPsiVersioning.getCurrentPsiVersion()
    val result = ArrayList<Pair<K, V>>()
    for ((key, payloadMap) in actualMap) {
      val value = payloadMap.getVersionedValue(version)
      if (value != null) {
        result.add(key to value)
      }
    }
    return result
  }

  private fun cleanupStaleEntry(key: K, payloadMap: VersionedPayloadMap, minVersion: Long) {
    actualMap.computeIfPresent(key) { _, currentPayloadMap ->
      if (currentPayloadMap !== payloadMap) {
        currentPayloadMap
      }
      else {
        val cleaned = currentPayloadMap.cleanupStaleVersions(minVersion) ?: currentPayloadMap
        keepPayloadMapIfNeeded(cleaned)
      }
    }
  }

  private fun keepPayloadMapIfNeeded(payloadMap: VersionedPayloadMap): VersionedPayloadMap? {
    if (payloadMap.size() == 0) {
      return null
    }
    val activeVersions = InternalPsiVersioning.PsiVersionRegistry.instance.getFrozenKeys().toList()
    return if (payloadMap.getValue() != null || payloadMap.isVisibleInAnyVersion(activeVersions)) {
      payloadMap
    }
    else {
      null
    }
  }

  private fun VersionedPayloadMap.withPayload(version: Long, payload: V?): VersionedPayloadMap {
    val result = insert(version, payload) ?: return this
    if (result.size() > 1 || version % 2 != 0L) {
      InternalPsiVersioning.recordVersionedChange(this@ConcurrentVersionedValueHashMap)
    }
    return result
  }

  private fun VersionedPayloadMap.getValue(): V? {
    return getVersionedValue(InternalPsiVersioning.getCurrentPsiVersion())
  }

  private fun VersionedPayloadMap.getVersionedValue(version: Long): V? {
    @Suppress("UNCHECKED_CAST")
    return lowerBound(version) as V?
  }

  private fun VersionedPayloadMap.isVisibleInAnyVersion(versions: Collection<Long>): Boolean {
    return versions.any { getVersionedValue(it) != null }
  }

  override fun liveVersionChanged(minVersion: Long) {
    for ((key, payloadMap) in actualMap) {
      cleanupStaleEntry(key, payloadMap, minVersion)
    }
  }

  private inner class EntrySet : AbstractMutableSet<MutableMap.MutableEntry<K, V>>() {
    override val size: Int
      get() = this@ConcurrentVersionedValueHashMap.size

    override fun add(element: MutableMap.MutableEntry<K, V>): Boolean {
      throw UnsupportedOperationException()
    }

    override fun contains(element: MutableMap.MutableEntry<K, V>): Boolean {
      return get(element.key) == element.value
    }

    override fun remove(element: MutableMap.MutableEntry<K, V>): Boolean {
      return remove(element.key, element.value)
    }

    override fun clear() {
      this@ConcurrentVersionedValueHashMap.clear()
    }

    override fun iterator(): MutableIterator<MutableMap.MutableEntry<K, V>> {
      val delegate = entrySnapshotForCurrentVersion().iterator()
      return object : MutableIterator<MutableMap.MutableEntry<K, V>> {
        private var lastReturned: Entry? = null

        override fun hasNext(): Boolean = delegate.hasNext()

        override fun next(): MutableMap.MutableEntry<K, V> {
          val (key, value) = delegate.next()
          val entry = Entry(key, value)
          lastReturned = entry
          return entry
        }

        override fun remove() {
          val entry = lastReturned ?: throw IllegalStateException()
          lastReturned = null
          this@ConcurrentVersionedValueHashMap.remove(entry.key, entry.value)
        }
      }
    }
  }

  private inner class Entry(
    override val key: K,
    value: V,
  ) : MutableMap.MutableEntry<K, V> {
    override var value: V = value
      private set

    override fun setValue(newValue: V): V {
      val oldValue = put(key, newValue) ?: value
      value = newValue
      return oldValue
    }

    override fun equals(other: Any?): Boolean {
      return other is Map.Entry<*, *> && key == other.key && value == other.value
    }

    override fun hashCode(): Int {
      return key.hashCode() xor value.hashCode()
    }

    override fun toString(): String {
      return "$key=$value"
    }
  }
}
