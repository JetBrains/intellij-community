// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.buildScripts.distGenerator

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.TreeMap

/**
 * The catalog of the third-party libraries of the installer products and the table of each product.
 *
 * [catalog] is the text of a JSON object that holds each entry of the tables once, by its key, see [thirdPartyLibraryKey].
 * [tables] holds the text of the table of each product, by its relative path: a JSON array of the keys of its entries,
 * in the order of its entries.
 */
internal class ThirdPartyLibrariesCatalog(
  @JvmField val catalog: String,
  @JvmField val tables: Map<String, String>,
  @JvmField val keysByKey: Map<String, List<String>>,
)

@OptIn(ExperimentalSerializationApi::class)
private val catalogJson = Json {
  prettyPrint = true
  prettyPrintIndent = "  "
}

/**
 * The key of an entry of a table: its name, then ` | ` and its `library` or its `version` when the entry states one.
 * Entries of one name name different libraries, so the name alone is not a key.
 */
internal fun thirdPartyLibraryKey(entry: JsonObject): String {
  val name = entry.getValue("name").jsonPrimitive.content
  val detail = (entry.get("library") ?: entry.get("version"))?.takeUnless { it is JsonNull }?.jsonPrimitive?.content
  return if (detail == null) name else "$name | $detail"
}

/**
 * The catalog of [tables], the JSON text of the table of each product by its relative path, see
 * `LibraryLicensesListGenerator.writeJson`. The catalog keeps the fields of an entry in their order. The run fails when
 * two different entries have one key.
 */
internal fun thirdPartyLibrariesCatalog(tables: Map<String, String>): ThirdPartyLibrariesCatalog {
  val entries = TreeMap<String, JsonObject>()
  val keyTables = LinkedHashMap<String, String>()
  val keysByKey = LinkedHashMap<String, List<String>>()
  for ((relativePath, table) in tables) {
    val keys = ArrayList<JsonPrimitive>()
    val keyStrings = ArrayList<String>()
    for (element in Json.parseToJsonElement(table).jsonArray) {
      val entry = element.jsonObject
      val key = thirdPartyLibraryKey(entry)
      val known = entries.putIfAbsent(key, entry)
      check(known == null || known == entry) { "The third-party libraries have two entries with the key '$key': $known and $entry" }
      keys.add(JsonPrimitive(key))
      keyStrings.add(key)
    }
    keyTables.put(relativePath, catalogJson.encodeToString(JsonArray.serializer(), JsonArray(keys)) + "\n")
    keysByKey.put(relativePath, keyStrings)
  }
  return ThirdPartyLibrariesCatalog(
    catalog = catalogJson.encodeToString(JsonObject.serializer(), JsonObject(entries)) + "\n",
    tables = keyTables,
    keysByKey = keysByKey,
  )
}
