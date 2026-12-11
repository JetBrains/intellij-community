// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.settings.v2.settingsSync

// @spec ../../../../../../../../spec/settings-sync.spec.md

import com.intellij.platform.settings.v2.SettingsContext
import com.intellij.platform.settings.v2.SettingsKey
import com.intellij.platform.settings.v2.SettingsSyncCategory
import com.intellij.platform.settings.v2.SettingsValue
import com.intellij.platform.settings.v2.SettingsValue.MapValue
import com.intellij.platform.settings.v2.impl.AppSettingsTransfer
import com.intellij.platform.settings.v2.impl.SettingsValuePath
import org.jetbrains.annotations.ApiStatus.Internal
import java.util.TreeMap

/**
 * Holds what a collect of the team layer gives.
 *
 * @property settings the state for Settings Sync
 * @property installs the recorded values that the layer does not hold and must get, by their paths
 * @property activePaths the paths of [settings] and of the layer whose key is active now
 */
@Internal
class CollectedAppSettings(
  val settings: SyncedAppSettings,
  val installs: Map<SettingsValuePath, String>,
  val activePaths: Set<SettingsValuePath>,
)

/**
 * Returns whether Settings Sync carries the application value of [key] now. The key is active when it declares a
 * sync category that is on, and it accepts the application context. A key of a plugin that is not loaded is not known,
 * so it is never active.
 *
 * @param isCategoryOn tells whether the user syncs a category. It is never asked for [SettingsSyncCategory.NONE].
 */
@Internal
fun isActiveKey(key: SettingsKey<*>?, isCategoryOn: (SettingsSyncCategory) -> Boolean): Boolean =
  key != null &&
  key.syncCategory != SettingsSyncCategory.NONE &&
  isCategoryOn(key.syncCategory) &&
  key.contextFilter(SettingsContext.app())

/**
 * Computes the state that Settings Sync gets for the team layer [layer] of the application.
 *
 * An entry of a key that is not active comes from [recorded] as it is: the IDE neither reads nor changes it. An entry
 * of an active key follows the layer:
 * - A stored value goes to the state as it is, also when it equals the default of its key.
 * - With no stored value, the entry is removed when the key was active at the collect before. So a reset to the
 *   default removes the entry. Otherwise the layer never had the chance to get the recorded value, so the recorded
 *   value stays, and the layer must get it.
 *
 * The caller waits for the key registry first.
 *
 * @param recorded the state that the settings log holds
 * @param previouslyActive the [active paths][CollectedAppSettings.activePaths] of the collect before, or `null` for
 *   the first collect of an IDE session
 */
@Internal
fun collectAppSettings(
  layer: MapValue,
  recorded: SyncedAppSettings,
  previouslyActive: Set<SettingsValuePath>?,
  isCategoryOn: (SettingsSyncCategory) -> Boolean,
): CollectedAppSettings {
  val stored = AppSettingsTransfer.flatten(layer)
  val entries = TreeMap<SettingsValuePath, String>()
  val installs = LinkedHashMap<SettingsValuePath, String>()
  val activePaths = HashSet<SettingsValuePath>()
  for (path in stored.keys + recorded.entries.keys) {
    val key = AppSettingsTransfer.keyAt(path)
    val recordedValue = recorded.entries[path]
    if (key == null || !isActiveKey(key, isCategoryOn)) {
      if (recordedValue != null) entries[path] = recordedValue
      continue
    }
    activePaths.add(path)
    val storedValue = stored[path]
    if (storedValue != null) {
      entries[path] = AppSettingsTransfer.encodeValue(storedValue)
    }
    else if (recordedValue != null && (previouslyActive == null || path !in previouslyActive)) {
      entries[path] = recordedValue
      installs[path] = recordedValue
    }
  }
  return CollectedAppSettings(SyncedAppSettings(entries, recorded.unknownLines), installs, activePaths)
}

/**
 * Returns [layer] with the [installs] of a collect. A path that got a value meanwhile keeps that value.
 */
@Internal
fun installAppSettings(layer: MapValue, installs: Map<SettingsValuePath, String>): MapValue {
  var result = layer
  for ((path, text) in installs) {
    if (AppSettingsTransfer.valueAt(result, path) != null) continue
    val value = AppSettingsTransfer.decodeValue(text) ?: continue
    result = AppSettingsTransfer.withValue(result, path, value)
  }
  return result
}

/**
 * Returns [layer] with the changes of [incoming], the state that Settings Sync applies to the IDE.
 *
 * The state is one unit, as the file of a `PersistentStateComponent` is. So an active key with no entry in
 * [incoming] has no stored value on the account, and the layer loses its value. This also holds when the sync
 * starts with the settings of the account, and the account never held the value of this device.
 * An apply keeps the entry order of each map in the layer and appends new entries in the decoded map's order.
 *
 * The layer takes the value of an entry, or loses its value when [incoming] has no entry, only when both of these
 * are true:
 * - The key of the path is active.
 * - The entry differs from [reported]. Otherwise the layer has the value already, or it has a newer local change.
 *
 * The caller waits for the key registry first.
 *
 * @param reported the state that the settings log holds for this IDE: the last state that this IDE gave to Settings
 *   Sync, or the state that Settings Sync applied after it. It is `null` when the log holds none.
 */
@Internal
fun applyAppSettings(
  layer: MapValue,
  incoming: SyncedAppSettings,
  reported: SyncedAppSettings?,
  isCategoryOn: (SettingsSyncCategory) -> Boolean,
): MapValue {
  val reportedEntries: Map<SettingsValuePath, String> = reported?.entries ?: emptyMap()
  var result = layer
  for (path in incoming.entries.keys + reportedEntries.keys) {
    val incomingValue = incoming.entries[path]
    if (incomingValue == reportedEntries[path]) continue
    if (!isActiveKey(AppSettingsTransfer.keyAt(path), isCategoryOn)) continue
    if (incomingValue == null) {
      result = AppSettingsTransfer.withoutValue(result, path)
    }
    else {
      val value = AppSettingsTransfer.decodeValue(incomingValue) ?: continue
      val currentValue = AppSettingsTransfer.valueAt(result, path)
      result = AppSettingsTransfer.withValue(result, path, keepMapEntryOrder(currentValue, value))
    }
  }
  return result
}

private fun keepMapEntryOrder(current: SettingsValue?, incoming: SettingsValue): SettingsValue {
  if (current !is MapValue || incoming !is MapValue) return incoming

  val values = LinkedHashMap<String, SettingsValue>(incoming.values.size)
  for ([key, currentValue] in current.values) {
    val incomingValue = incoming.values[key] ?: continue
    values[key] = keepMapEntryOrder(currentValue, incomingValue)
  }
  for ([key, incomingValue] in incoming.values) {
    values.putIfAbsent(key, incomingValue)
  }
  return MapValue.wrapOwned(values)
}
