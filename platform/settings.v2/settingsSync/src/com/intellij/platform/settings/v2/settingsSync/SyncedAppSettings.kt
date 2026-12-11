// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.settings.v2.settingsSync

// @spec ../../../../../../../../spec/settings-sync.spec.md

import com.intellij.platform.settings.v2.impl.AppSettingsTransfer
import com.intellij.platform.settings.v2.impl.SettingsValuePath
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.jetbrains.annotations.ApiStatus.Internal
import java.util.SortedMap
import java.util.TreeMap

/**
 * Holds the application values of settings v2 that Settings Sync carries. It is the state that the settings log and
 * the cloud store for the provider.
 *
 * @property entries the JSON text of each value by its path, in the order of the paths. The text is the one that
 *   [AppSettingsTransfer.encodeValue] gives, so two equal values have the same text.
 * @property unknownLines each line of the state file that this version cannot read, as it is, in the order of the
 *   texts. Another version of the IDE can write such a line, so the state keeps it.
 */
@Internal
data class SyncedAppSettings(
  val entries: SortedMap<SettingsValuePath, String>,
  val unknownLines: List<String> = emptyList(),
) {
  /** Is `true` when the state holds no entry and no unknown line. */
  val isEmpty: Boolean get() = entries.isEmpty() && unknownLines.isEmpty()

  companion object {
    /** Holds the state with no entry. */
    val EMPTY: SyncedAppSettings = SyncedAppSettings(TreeMap())

    /** Holds the id of the Settings Sync provider that carries this state. */
    const val PROVIDER_ID: String = "settingsV2"
  }
}

/**
 * Converts a [SyncedAppSettings] to and from the text of its file.
 *
 * The file has one line per entry, in the order of the paths. A line is a JSON object with the `path` and the
 * `value` of the entry. The settings log merges the file as text before it asks the provider. With one entry per
 * line, each text merge with no conflict gives a file that this codec reads, and it is a merge per entry.
 */
@Internal
object SyncedAppSettingsCodec {
  private const val PATH = "path"
  private const val VALUE = "value"

  /** Returns the text of the file for [settings]: its entries in order, then its unknown lines. */
  fun serialize(settings: SyncedAppSettings): String = buildString {
    for ((path, value) in settings.entries) {
      append("{\"").append(PATH).append("\":")
      append(JsonArray(path.segments.map(::JsonPrimitive)).toString())
      append(",\"").append(VALUE).append("\":").append(value).append("}\n")
    }
    for (line in settings.unknownLines) append(line).append('\n')
  }

  /**
   * Returns the state that [text] holds. It never fails: a line that is no entry goes to
   * [SyncedAppSettings.unknownLines]. A blank line is skipped. For a path that several lines hold, the last line wins.
   */
  fun deserialize(text: String): SyncedAppSettings {
    val entries = TreeMap<SettingsValuePath, String>()
    val unknownLines = LinkedHashSet<String>()
    for (line in text.lineSequence()) {
      if (line.isBlank()) continue
      val entry = parseEntry(line)
      if (entry == null) unknownLines.add(line) else entries[entry.first] = entry.second
    }
    return SyncedAppSettings(entries, unknownLines.sorted())
  }

  /** Returns the path and the value text of the entry in [line], or `null` when [line] is no entry of this version. */
  private fun parseEntry(line: String): Pair<SettingsValuePath, String>? {
    val element = try {
      Json.parseToJsonElement(line)
    }
    catch (_: SerializationException) {
      return null
    }
    if (element !is JsonObject || element.keys != setOf(PATH, VALUE)) return null
    val segments = (element[PATH] as? JsonArray)?.map { segment ->
      (segment as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.content ?: return null
    }
    if (segments.isNullOrEmpty()) return null
    val value = AppSettingsTransfer.decodeValue(element.getValue(VALUE).toString()) ?: return null
    return SettingsValuePath(segments) to AppSettingsTransfer.encodeValue(value)
  }
}

/**
 * Merges two states that changed at the same time, entry by entry.
 *
 * For each path, the side that differs from [base] gives the value. When both sides differ from [base], [newer]
 * gives it. A side that has no entry where [base] has one removed the entry. An unknown line follows the same rule.
 *
 * @param base the state before the two changes, or `null` when it is not known. Then each side added its entries.
 * @param older the state of the side that changed first
 * @param newer the state of the side that changed last, which wins a conflict
 */
@Internal
fun mergeSyncedAppSettings(base: SyncedAppSettings?, older: SyncedAppSettings, newer: SyncedAppSettings): SyncedAppSettings {
  val baseEntries: Map<SettingsValuePath, String> = base?.entries ?: emptyMap()
  val entries = TreeMap<SettingsValuePath, String>()
  for (path in baseEntries.keys + older.entries.keys + newer.entries.keys) {
    val newerValue = newer.entries[path]
    val value = if (newerValue == baseEntries[path]) older.entries[path] else newerValue
    if (value != null) entries[path] = value
  }
  val baseLines = base?.unknownLines?.toSet() ?: emptySet()
  val olderLines = older.unknownLines.toSet()
  val newerLines = newer.unknownLines.toSet()
  val unknownLines = (baseLines + olderLines + newerLines).filter { line ->
    val inNewer = line in newerLines
    if (inNewer == (line in baseLines)) line in olderLines else inNewer
  }
  return SyncedAppSettings(entries, unknownLines.sorted())
}
