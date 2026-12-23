// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.json.polySymbols.context

import com.intellij.json.polySymbols.JsonPolySymbolsBundle
import com.intellij.polySymbols.PolyContextName
import com.intellij.polySymbols.context.PolyContext
import com.intellij.polySymbols.context.impl.PolyContextFileVocabulary
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * A key with an object value is always a path pattern, also if the key is equal to a context kind.
 * A key with another value must be a known context kind or a known package.
 */
internal fun buildPolyContextJsonSchema(vocabulary: PolyContextFileVocabulary): String =
  buildJsonObject {
    put("\$schema", "http://json-schema.org/draft-07/schema#")
    put("type", "object")
    putJsonObject("properties") {
      vocabulary.names.forEach { (kind, names) -> put(kind, buildKindSchema(names)) }
      vocabulary.packageKeys.forEach { key ->
        putJsonObject(key) {
          put("description", JsonPolySymbolsBundle.message("context.file.package.version.description"))
          putJsonArray("type") {
            add(JsonPrimitive("string"))
            add(JsonPrimitive("null"))
          }
        }
      }
    }
    // With `else: false`, the message for an unknown key is "Property is not allowed", and not an incompatible type.
    putJsonObject("additionalProperties") {
      putJsonObject("if") { put("type", "object") }
      putJsonObject("then") { put("\$ref", "#") }
      put("else", false)
    }
  }.toString()

private fun buildKindSchema(names: Set<PolyContextName>): JsonObject =
  buildJsonObject {
    putJsonArray("anyOf") {
      addJsonObject {
        put("type", "string")
        if (names.isNotEmpty()) {
          putJsonArray("enum") { getAllowedValues(names).forEach { add(JsonPrimitive(it)) } }
        }
      }
      addJsonObject { put("type", "null") }
      addJsonObject { put("\$ref", "#") }
    }
  }

/**
 * A kind with the name `true` is a flag. The value `false` turns it off, like [PolyContext.VALUE_NONE].
 */
private fun getAllowedValues(names: Set<PolyContextName>): Set<PolyContextName> =
  buildSet {
    addAll(names)
    if ("true" in names) add("false")
    add(PolyContext.VALUE_NONE)
  }
