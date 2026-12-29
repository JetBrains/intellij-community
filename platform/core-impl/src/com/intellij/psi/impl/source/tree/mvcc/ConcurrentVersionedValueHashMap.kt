// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.psi.impl.source.tree.mvcc

import org.jetbrains.annotations.ApiStatus
import java.lang.ref.ReferenceQueue
import java.lang.ref.WeakReference
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentMap
import java.util.function.BiConsumer
import java.util.function.BiFunction
import java.util.function.Function

/**
 * A concurrent map that stores [strong][java.lang.ref] keys and [versioned][VersionedPsiReference] values.
 * [ValueStrength] selects how the map refers to the values.
 *
 * Each write records a mapping for the current PSI version.
 * Older snapshots and forked timelines keep their own view of the map until cleanup removes stale versions.
 *
 * ## Lifecycle of values
 *
 * Imagine that the map contains a value `A` for key `X` at version 4 and a value `B` for the same key at version 6.
 * We can graphically represent such map as `['X' => [4 => 'A', 6 => 'B']]`.
 *
 * ### Overwrite with new value
 *
 * Assume the original map `['X' => [4 => 'A']]`. Now assume that we set a new value `B` for `X` at version `6`.
 * The new representation will be `['X' => [4 => 'A', 6 => 'B']]`. `A` remains in the map as long as version `4` might be needed by someone.
 *
 * If version `4` is no longer needed, the map will remove all entries for version `4`.
 * I.e., if the globally published version advances to `6`, the map will be updated to `['X' => [6 => 'B']]`.
 *
 * ### Weakly reachable value
 *
 * This case applies only to [ValueStrength.WEAK].
 * Assume the original map `['X' => [4 => 'A']]`. Now assume that the value `A` becomes weakly reachable.
 * After the JVM collects `A`, the next access to the map removes its entry, and as a result the map will be empty (i.e., `[]`).
 */
@ApiStatus.Internal
class ConcurrentVersionedValueHashMap<K : Any, V : Any> private constructor(
  valueStrength: ValueStrength,
  // K -> Long -> V or WeakValueReference<K, V>.
  // We could have a map K -> VersionedPsiReference<V>,
  // but it is more optimal to track and cleanup the entire map instead of each versioned reference.
  private val actualMap: ConcurrentMap<K, VersionedPayloadMap>,
) : ConcurrentMap<K, V>, PsiVersionCleanable {

  enum class ValueStrength {
    /**
     * The map retains a value as long as a live PSI version can observe it.
     */
    STRONG,

    /**
     * The map refers to a value through a [WeakReference], so the owner of the value controls its lifetime.
     *
     * The intended use-case is lifecycle management of objects that are outside of one's control
     * (like Platform's handling of major IDE entities, e.g. [com.intellij.openapi.editor.Document] or [com.intellij.psi.FileViewProvider])
     * where at the same time these objects should be fixed for older PSI version snapshots.
     */
    WEAK,
  }

  /**
   * The queue of the collected values, or `null` if the values are [strong][ValueStrength.STRONG].
   */
  private val referenceQueue: ReferenceQueue<V>? = when (valueStrength) {
    ValueStrength.STRONG -> null
    ValueStrength.WEAK -> ReferenceQueue()
  }

  constructor(valueStrength: ValueStrength) : this(valueStrength, ConcurrentHashMap())

  constructor(valueStrength: ValueStrength, initialCapacity: Int, loadFactor: Float, concurrencyLevel: Int) :
    this(valueStrength, ConcurrentHashMap(initialCapacity, loadFactor, concurrencyLevel))

  override val entries: MutableSet<MutableMap.MutableEntry<K, V>>
    get() = EntrySet()

  override fun isEmpty(): Boolean = size == 0

  override fun containsKey(key: K): Boolean = get(key) != null

  override fun containsValue(value: V?): Boolean {
    return value != null && entrySnapshotForCurrentVersion().any { it.second == value }
  }

  override fun get(key: K): V? {
    processQueue()
    return actualMap[key]?.getValue()
  }

  override fun put(key: K, value: V): V? {
    processQueue()
    val version = InternalPsiVersioning.getCurrentPsiVersion()
    var previousValue: V? = null
    actualMap.compute(key) { _, payloadMap ->
      val actualPayloadMap = payloadMap ?: VersionedPayloadMap.empty()
      previousValue = actualPayloadMap.getVersionedValue(version)
      actualPayloadMap.withValue(version, key, value)
    }
    return previousValue
  }

  override fun remove(key: K): V? {
    processQueue()
    val version = InternalPsiVersioning.getCurrentPsiVersion()
    var removedValue: V? = null
    actualMap.computeIfPresent(key) { _, payloadMap ->
      removedValue = payloadMap.getVersionedValue(version)
      if (removedValue == null) {
        return@computeIfPresent keepPayloadMapIfNeeded(payloadMap)
      }
      keepPayloadMapIfNeeded(payloadMap.withValue(version, key, null))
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
    processQueue()
    val version = InternalPsiVersioning.getCurrentPsiVersion()
    var previousValue: V? = null
    actualMap.compute(key) { _, payloadMap ->
      val currentValue = payloadMap?.getVersionedValue(version)
      if (currentValue != null) {
        previousValue = currentValue
        return@compute payloadMap
      }

      val actualPayloadMap = payloadMap ?: VersionedPayloadMap.empty()
      actualPayloadMap.withValue(version, key, value)
    }
    return previousValue
  }

  override fun remove(key: K, value: V): Boolean {
    processQueue()
    val version = InternalPsiVersioning.getCurrentPsiVersion()
    var removed = false
    actualMap.computeIfPresent(key) { _, payloadMap ->
      val currentValue = payloadMap.getVersionedValue(version)
      if (currentValue == value) {
        removed = true
        return@computeIfPresent keepPayloadMapIfNeeded(payloadMap.withValue(version, key, null))
      }
      keepPayloadMapIfNeeded(payloadMap)
    }
    return removed
  }

  // todo: atomicity is broken
  override fun putAll(from: Map<out K, V>) {
    for ((key, value) in from) {
      put(key, value)
    }
  }

  override fun clear() {
    // this implementation retains behavior where `clear` does not perform compaction of the internal map.
    for (key in actualMap.keys) {
      remove(key)
    }
  }

  override fun replace(key: K, oldValue: V, newValue: V): Boolean {
    processQueue()
    val version = InternalPsiVersioning.getCurrentPsiVersion()
    var replaced = false
    actualMap.computeIfPresent(key) { _, payloadMap ->
      val currentValue = payloadMap.getVersionedValue(version)
      if (currentValue == oldValue) {
        replaced = true
        return@computeIfPresent keepPayloadMapIfNeeded(payloadMap.withValue(version, key, newValue))
      }
      keepPayloadMapIfNeeded(payloadMap)
    }
    return replaced
  }

  override fun replace(key: K, value: V): V? {
    processQueue()
    val version = InternalPsiVersioning.getCurrentPsiVersion()
    var previousValue: V? = null
    actualMap.computeIfPresent(key) { _, payloadMap ->
      val currentValue = payloadMap.getVersionedValue(version)
      if (currentValue == null) {
        return@computeIfPresent keepPayloadMapIfNeeded(payloadMap)
      }
      previousValue = currentValue
      keepPayloadMapIfNeeded(payloadMap.withValue(version, key, value))
    }
    return previousValue
  }

  // todo: atomicity is broken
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
    processQueue()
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
      actualPayloadMap.withValue(version, key, newValue)
    }
    return result
  }

  override fun computeIfPresent(key: K, remappingFunction: BiFunction<in K, in V, out V?>): V? {
    processQueue()
    val version = InternalPsiVersioning.getCurrentPsiVersion()
    var result: V? = null
    actualMap.computeIfPresent(key) { _, payloadMap ->
      val currentValue = payloadMap.getVersionedValue(version)
      if (currentValue == null) {
        return@computeIfPresent keepPayloadMapIfNeeded(payloadMap)
      }

      val newValue = remappingFunction.apply(key, currentValue)
      val newPayloadMap = if (newValue == null) {
        payloadMap.withValue(version, key, null)
      }
      else {
        result = newValue
        payloadMap.withValue(version, key, newValue)
      }
      keepPayloadMapIfNeeded(newPayloadMap)
    }
    return result
  }

  override fun compute(key: K, remappingFunction: BiFunction<in K, in V?, out V?>): V? {
    processQueue()
    val version = InternalPsiVersioning.getCurrentPsiVersion()
    var result: V? = null
    actualMap.compute(key) { _, payloadMap ->
      val currentValue = payloadMap?.getVersionedValue(version)
      val newValue = remappingFunction.apply(key, currentValue)
      if (newValue == null) {
        if (currentValue == null) {
          return@compute payloadMap?.let { keepPayloadMapIfNeeded(it) }
        }
        return@compute keepPayloadMapIfNeeded(payloadMap.withValue(version, key, null))
      }

      val actualPayloadMap = payloadMap ?: VersionedPayloadMap.empty()
      result = newValue
      actualPayloadMap.withValue(version, key, newValue)
    }
    return result
  }

  override fun merge(key: K, value: V, remappingFunction: BiFunction<in V, in V, out V?>): V? {
    processQueue()
    val version = InternalPsiVersioning.getCurrentPsiVersion()
    var result: V? = null
    actualMap.compute(key) { _, payloadMap ->
      val currentValue = payloadMap?.getVersionedValue(version)
      if (currentValue == null) {
        val actualPayloadMap = payloadMap ?: VersionedPayloadMap.empty()
        result = value
        return@compute actualPayloadMap.withValue(version, key, value)
      }

      val newValue = remappingFunction.apply(currentValue, value)
      val newPayloadMap = if (newValue == null) {
        payloadMap.withValue(version, key, null)
      }
      else {
        result = newValue
        payloadMap.withValue(version, key, newValue)
      }
      keepPayloadMapIfNeeded(newPayloadMap)
    }
    return result
  }

  /**
   * Slice of values for the currently used PSI version
   */
  private fun entrySnapshotForCurrentVersion(): List<Pair<K, V>> {
    processQueue()
    val version = InternalPsiVersioning.getCurrentPsiVersion()
    val result = ArrayList<Pair<K, V>>()
    for ((key, payloadMap) in actualMap) {
      val value = payloadMap.getVersionedValue(version)
      if (value != null) {
        result.add(key to value)
      }
      else if (referenceQueue != null) {
        // the JVM can clear a reference before it puts the reference into the queue
        replaceIfUnchanged(key, payloadMap, payloadMap)
      }
    }
    return result
  }

  /**
   * Cleanup all collected values. An entry gets removed if no live version can observe a value in it.
   */
  private fun processQueue() {
    if (referenceQueue == null) {
      return
    }
    while (true) {
      val reference = referenceQueue.poll() ?: return
      @Suppress("UNCHECKED_CAST")
      actualMap.computeIfPresent((reference as WeakValueReference<K, V>).key) { _, payloadMap ->
        keepPayloadMapIfNeeded(payloadMap)
      }
    }
  }

  /**
   * Stores [newPayloadMap] for [key], or removes the entry if [newPayloadMap] is not needed.
   * Does nothing if another thread has already replaced [payloadMap].
   */
  private fun replaceIfUnchanged(key: K, payloadMap: VersionedPayloadMap, newPayloadMap: VersionedPayloadMap) {
    actualMap.computeIfPresent(key) { _, currentPayloadMap ->
      if (currentPayloadMap === payloadMap) keepPayloadMapIfNeeded(newPayloadMap) else currentPayloadMap
    }
  }

  /**
   * Checks whether it makes sense to retain the existing payload map
   */
  private fun keepPayloadMapIfNeeded(payloadMap: VersionedPayloadMap): VersionedPayloadMap? {
    if (payloadMap.size() == 0) {
      return null
    }
    val registry = InternalPsiVersioning.PsiVersionRegistry.instance
    return if (payloadMap.getValue() != null ||
               // a live view: a copy such as `toList` can throw if another thread changes the keys
               payloadMap.isVisibleInAnyVersion(registry.getFrozenKeys()) ||
               // a publication during the scan can hide both the old and the new version from it
               payloadMap.getVersionedValue(registry.latestPublishedVersion) != null) {
      payloadMap
    }
    else {
      null
    }
  }

  /**
   * Inserts [value] to [this]. A `null` value removes the mapping of [key] for [version].
   */
  private fun VersionedPayloadMap.withValue(version: Long, key: K, value: V?): VersionedPayloadMap {
    val payload = if (value == null || referenceQueue == null) value else WeakValueReference(key, value, referenceQueue)
    val result = insert(version, payload) ?: return this
    // a single value of a forked timeline also needs the cleanup, because the timeline can end without another write
    if (result.size() > 1 || version % 2 != 0L) {
      InternalPsiVersioning.recordVersionedChange(this@ConcurrentVersionedValueHashMap)
    }
    return result
  }

  private fun VersionedPayloadMap.getValue(): V? {
    return getVersionedValue(InternalPsiVersioning.getCurrentPsiVersion())
  }

  private fun VersionedPayloadMap.getVersionedValue(version: Long): V? {
    val payload = lowerBound(version)
    @Suppress("UNCHECKED_CAST")
    return (if (payload is WeakValueReference<*, *>) payload.get() else payload) as V?
  }

  private fun VersionedPayloadMap.isVisibleInAnyVersion(versions: Collection<Long>): Boolean {
    return versions.any { getVersionedValue(it) != null }
  }

  override fun liveVersionChanged(minVersion: Long) {
    for ((key, payloadMap) in actualMap) {
      replaceIfUnchanged(key, payloadMap, payloadMap.cleanupStaleVersions(minVersion) ?: payloadMap)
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

  private class WeakValueReference<K : Any, V : Any>(
    val key: K,
    value: V,
    queue: ReferenceQueue<V>,
  ) : WeakReference<V>(value, queue)
}
