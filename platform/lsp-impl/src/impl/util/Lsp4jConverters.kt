// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.lsp.impl.util

import com.google.gson.Gson
import com.google.gson.JsonElement
import com.google.gson.JsonSyntaxException
import com.intellij.openapi.diagnostic.fileLogger
import org.eclipse.lsp4j.Location
import org.eclipse.lsp4j.LocationLink
import org.eclipse.lsp4j.ProgressParams
import org.eclipse.lsp4j.jsonrpc.json.MessageJsonHandler

internal fun Location.toLocationLink(): LocationLink = LocationLink(uri, range, range)

/**
 * The [Gson] with the `lsp4j` type adapters. It is thread-safe, so this one instance serves every decoder of the LSP Client.
 * The connection has its own [MessageJsonHandler] with a per-server configuration; this instance only maps detached values.
 */
internal val lsp4jGson: Gson = MessageJsonHandler(emptyMap()).gson

/**
 * Decodes one `$/progress` chunk of a location request, `textDocument/implementation` for example.
 * The LSP specification types the chunk as `Location[] | LocationLink[]`.
 * Returns an empty list for a payload of another shape.
 */
internal fun decodeLocationLinksChunk(params: ProgressParams): List<LocationLink> {
  val value = params.value ?: return emptyList()
  // A left value has the work-done progress shape. It carries no locations.
  if (!value.isRight) return emptyList()
  val jsonElement = value.right as? JsonElement ?: return emptyList()
  if (!jsonElement.isJsonArray) return emptyList()
  val firstItem = jsonElement.asJsonArray.firstOrNull()?.takeIf { it.isJsonObject }?.asJsonObject ?: return emptyList()
  try {
    return when {
      firstItem.has("targetUri") -> lsp4jGson.fromJson(jsonElement, Array<LocationLink>::class.java).toList()
      firstItem.has("uri") && firstItem.has("range") -> lsp4jGson.fromJson(jsonElement, Array<Location>::class.java).map { it.toLocationLink() }
      else -> emptyList()
    }
  }
  catch (e: JsonSyntaxException) {
    fileLogger().warn("Cannot decode a partial result chunk of the token ${params.token}", e)
    return emptyList()
  }
}
