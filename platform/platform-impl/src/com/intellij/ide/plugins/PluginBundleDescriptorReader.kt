// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.plugins

import com.intellij.openapi.extensions.PluginId
import com.intellij.util.DataUrl
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromStream
import java.io.InputStream

// @spec platform/platform-impl/spec/plugin-manager/plugin-bundles.spec.md
internal object PluginBundleDescriptorReader {
  @OptIn(ExperimentalSerializationApi::class)
  fun read(input: InputStream): PluginBundleDescriptor {
    val descriptor = Json.decodeFromStream(JsonElement.serializer(), input)
    require(descriptor is JsonObject) { "A bundle descriptor must be a JSON object" }

    val pluginIds = HashSet<PluginId>()
    return PluginBundleDescriptor(
      id = PluginBundleId(descriptor.requireString("id")),
      name = descriptor.requireString("name"),
      vendor = descriptor.requireString("vendor"),
      version = descriptor.requireString("version"),
      description = descriptor.requireString("description", allowBlank = true),
      buildRange = PluginBundleBuildRange.parse(descriptor.readString("since"), descriptor.readString("until")),
      included = descriptor.readPluginIds("included", pluginIds),
      recommended = descriptor.readPluginIds("recommended", pluginIds),
      icon = descriptor.readString("icon")?.let(::validateIcon),
      productCode = descriptor.readString("productCode"),
      replaces = descriptor.readString("replaces"),
    )
  }

  private fun JsonObject.readString(field: String): String? {
    val value = get(field)
    if (value == null || value === JsonNull) return null
    require(value is JsonPrimitive && value.isString) { "Bundle field '$field' must be a string" }
    return value.content
  }

  private fun JsonObject.requireString(field: String, allowBlank: Boolean = false): String {
    val value = requireNotNull(readString(field)) { "Missing bundle field '$field'" }
    require(allowBlank || value.isNotBlank()) { "Bundle field '$field' must contain text" }
    return value
  }

  private fun JsonObject.readPluginIds(field: String, seen: MutableSet<PluginId>): List<PluginId> {
    val entries = get(field) ?: return emptyList()
    require(entries is JsonArray) { "Bundle field '$field' must be an array of plugin IDs" }
    return entries.mapIndexed { index, entry ->
      require(entry is JsonPrimitive && entry.isString) { "Expected a string at $field[$index]" }
      readBundlePluginId(entry.content, field, index, seen)
    }
  }

  private fun validateIcon(value: String): String {
    val message = "Bundle field 'icon' must contain an embedded image"
    val icon = try {
      DataUrl.parse(value)
    }
    catch (_: IllegalArgumentException) {
      throw IllegalArgumentException(message)
    }
    require(icon.contentType.startsWith("image/", ignoreCase = true) && icon.data.isNotEmpty()) { message }
    return value
  }
}
