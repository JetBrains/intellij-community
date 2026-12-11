// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.settings.v2.impl

// @spec ../../../../../../../../spec/settings-sync.spec.md

import com.intellij.platform.settings.v2.SettingsKey
import com.intellij.platform.settings.v2.SettingsMapKey
import com.intellij.platform.settings.v2.SettingsValue
import com.intellij.platform.settings.v2.SettingsValue.MapValue
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import org.jetbrains.annotations.ApiStatus.Internal

/**
 * Addresses one stored value in a layer of the application.
 *
 * The path of a plain key is its identity. The path of a child key of a slotted storage has, before the identity of
 * the child key, the identity of each map key and its slot, the outermost first. An example is
 * `@platform.perOs`, `macos`, `myFeature.keymapName`.
 *
 * @property segments the parts of the path, the outermost first
 */
@Internal
data class SettingsValuePath(val segments: List<String>) : Comparable<SettingsValuePath> {
  constructor(vararg segments: String) : this(segments.toList())

  /** Orders the paths by their segments, one by one. A path comes after each path that it starts with. */
  override fun compareTo(other: SettingsValuePath): Int {
    for (index in 0 until minOf(segments.size, other.segments.size)) {
      val result = segments[index].compareTo(other.segments[index])
      if (result != 0) return result
    }
    return segments.size.compareTo(other.segments.size)
  }
}

/**
 * Converts the stored values of a layer of the application for a transfer to another device or to another config
 * directory. Settings Sync uses it to carry the values of the team layer (ADR 00R09K).
 *
 * A layer is a tree: a slotted storage holds its slots, and a slot holds the values of the child keys. A transfer
 * works with one value at a time, so this object addresses each stored value by its [SettingsValuePath].
 */
@Internal
object AppSettingsTransfer {
  private val json = Json

  /**
   * Returns each stored value of [layer] by its path. The entry of a slotted storage gives one value per child key
   * of each slot, at any depth. A storage entry or a slot that is no map is one value, as it is.
   */
  fun flatten(layer: MapValue): Map<SettingsValuePath, SettingsValue> {
    val result = LinkedHashMap<SettingsValuePath, SettingsValue>()
    collectValues(layer, emptyList(), result)
    return result
  }

  private fun collectValues(map: MapValue, prefix: List<String>, result: MutableMap<SettingsValuePath, SettingsValue>) {
    for ((identity, value) in map.values) {
      if (!isStorageIdentity(identity) || value !is MapValue) {
        result[SettingsValuePath(prefix + identity)] = value
        continue
      }
      for ((slot, slotValue) in value.values) {
        if (slotValue is MapValue) collectValues(slotValue, prefix + identity + slot, result)
        else result[SettingsValuePath(prefix + identity + slot)] = slotValue
      }
    }
  }

  /** Returns the value that [layer] stores at [path], or `null` when it stores none. */
  fun valueAt(layer: MapValue, path: SettingsValuePath): SettingsValue? {
    var current: SettingsValue = layer
    for (segment in path.segments) {
      current = (current as? MapValue)?.get(segment) ?: return null
    }
    return current
  }

  /**
   * Returns a copy of [layer] that stores [value] at [path]. It creates each missing storage entry and slot, and it
   * keeps every other value.
   */
  fun withValue(layer: MapValue, path: SettingsValuePath, value: SettingsValue): MapValue {
    require(path.segments.isNotEmpty()) { "A value path must have a segment" }
    return put(layer, path.segments, value)
  }

  private fun put(map: MapValue, segments: List<String>, value: SettingsValue): MapValue {
    val head = segments.first()
    if (segments.size == 1) return MapValue.wrapOwned(map.values + (head to value))
    val child = map[head] as? MapValue ?: SettingsValue.EMPTY_MAP
    return MapValue.wrapOwned(map.values + (head to put(child, segments.drop(1), value)))
  }

  /**
   * Returns a copy of [layer] with no value at [path]. A slot and a storage entry that lose their last value go too,
   * as after a drop of a slot. It returns [layer] itself when it stores no value at [path].
   */
  fun withoutValue(layer: MapValue, path: SettingsValuePath): MapValue {
    if (valueAt(layer, path) == null) return layer
    return remove(layer, path.segments)
  }

  private fun remove(map: MapValue, segments: List<String>): MapValue {
    val head = segments.first()
    if (segments.size == 1) return MapValue.wrapOwned(map.values - head)
    val child = remove(map[head] as MapValue, segments.drop(1))
    return if (child.isEmpty) MapValue.wrapOwned(map.values - head) else MapValue.wrapOwned(map.values + (head to child))
  }

  /**
   * Returns the loaded key that stores its value at [path], or `null` when no loaded key does. The registry must hold
   * a key with the identity that [path] ends with, and the storage chain of that key must be the map keys of [path].
   * So a value of a key of a plugin that is not loaded has no key, and a path of an unknown shape has none either.
   *
   * The caller waits for the key registry first ([SettingsKeyRegistry.awaitReady]).
   */
  fun keyAt(path: SettingsValuePath): SettingsKey<*>? {
    val segments = path.segments
    if (segments.size % 2 == 0) return null
    val key = SettingsKeyRegistry.getInstance()[segments.last()] ?: return null
    if (key is SettingsMapKey) return null
    val storageIdentities = key.storageChain().toList().asReversed().map { it.identity }
    val pathStorageIdentities = segments.dropLast(1).filterIndexed { index, _ -> index % 2 == 0 }
    return if (storageIdentities == pathStorageIdentities) key else null
  }

  /**
   * Returns the JSON text of [value] in one line. Two values that are equal for a key give the same text: a number
   * has one form whatever its wrapper is, and the entries of a map go in the order of their keys.
   */
  fun encodeValue(value: SettingsValue): String =
    json.encodeToString(JsonElement.serializer(), canonical(SettingsValueJson.toElement(value)))

  private fun canonical(element: JsonElement): JsonElement = when (element) {
    is JsonObject -> JsonObject(element.toSortedMap().mapValues { canonical(it.value) })
    is JsonArray -> JsonArray(element.map(::canonical))
    else -> element
  }

  /** Returns the value of the JSON text [text], or `null` when [text] is no JSON. */
  fun decodeValue(text: String): SettingsValue? =
    try {
      SettingsValueJson.fromElement(json.parseToJsonElement(text))
    }
    catch (_: SerializationException) {
      null
    }

  private fun isStorageIdentity(identity: String): Boolean = identity.startsWith(SettingsKey.STORAGE_IDENTITY_PREFIX)
}
