// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.lsp.impl.util

import com.google.gson.Gson
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonSyntaxException
import com.intellij.openapi.diagnostic.fileLogger
import com.intellij.platform.lsp.impl.features.workspaceSymbol.toWorkspaceSymbol
import org.eclipse.lsp4j.DocumentSymbol
import org.eclipse.lsp4j.Location
import org.eclipse.lsp4j.LocationLink
import org.eclipse.lsp4j.ProgressParams
import org.eclipse.lsp4j.SymbolInformation
import org.eclipse.lsp4j.WorkspaceSymbol
import org.eclipse.lsp4j.jsonrpc.json.MessageJsonHandler
import org.eclipse.lsp4j.jsonrpc.messages.Either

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
internal fun decodeLocationLinksChunk(params: ProgressParams): List<LocationLink> =
  decodeChunk(params) { jsonArray, firstItem ->
    when {
      firstItem.has("targetUri") -> lsp4jGson.fromJson(jsonArray, Array<LocationLink>::class.java).toList()
      firstItem.has("uri") && firstItem.has("range") -> lsp4jGson.fromJson(jsonArray, Array<Location>::class.java).map { it.toLocationLink() }
      else -> emptyList()
    }
  }

/**
 * Decodes one `$/progress` chunk whose payload has one shape, `DocumentHighlight[]` for example.
 * Returns an empty list for a payload of another shape.
 */
internal fun <T : Any> decodeTypedChunk(params: ProgressParams, elementArrayClass: Class<Array<T>>): List<T> =
  decodeChunk(params) { jsonArray, _ -> lsp4jGson.fromJson(jsonArray, elementArrayClass).toList() }

/**
 * Decodes one `workspace/symbol` chunk. The LSP specification types it as `SymbolInformation[] | WorkspaceSymbol[]`.
 * The location of the first item decides the shape: a location with a range reads as `SymbolInformation`.
 * The wire cannot distinguish a `WorkspaceSymbol` whose location is a full `Location` from a `SymbolInformation`.
 * Such an item takes the `SymbolInformation` branch and loses its `data` field. The `lsp4j` decoding of the final
 * response has the same blind spot.
 */
internal fun decodeWorkspaceSymbolsChunk(params: ProgressParams): List<WorkspaceSymbol> =
  decodeChunk(params) { jsonArray, firstItem ->
    val location = firstItem.get("location")?.takeIf { it.isJsonObject }?.asJsonObject
    when {
      location == null -> emptyList()
      location.has("range") -> lsp4jGson.fromJson(jsonArray, Array<SymbolInformation>::class.java).map { it.toWorkspaceSymbol() }
      else -> lsp4jGson.fromJson(jsonArray, Array<WorkspaceSymbol>::class.java).toList()
    }
  }

/**
 * Decodes one `textDocument/documentSymbol` chunk. The LSP specification types it as
 * `SymbolInformation[] | DocumentSymbol[]`. The result keeps the raw shape, because `toDocumentSymbols`
 * builds the symbol tree over the whole set, not over one chunk.
 */
internal fun decodeDocumentSymbolsChunk(params: ProgressParams): List<Either<SymbolInformation, DocumentSymbol>> =
  decodeChunk(params) { jsonArray, firstItem ->
    when {
      firstItem.has("selectionRange") -> lsp4jGson.fromJson(jsonArray, Array<DocumentSymbol>::class.java).map { Either.forRight<SymbolInformation, DocumentSymbol>(it) }
      firstItem.has("location") -> lsp4jGson.fromJson(jsonArray, Array<SymbolInformation>::class.java).map { Either.forLeft<SymbolInformation, DocumentSymbol>(it) }
      else -> emptyList()
    }
  }

/**
 * Gives [decode] the payload array of the chunk and the first object of that array, which decides the shape.
 * Returns an empty list for a payload of another form. A left value has the work-done progress shape and
 * carries no results. A decoding failure goes to the log and also returns an empty list.
 */
private inline fun <T> decodeChunk(params: ProgressParams, decode: (jsonArray: JsonElement, firstItem: JsonObject) -> List<T>): List<T> {
  val value = params.value ?: return emptyList()
  if (!value.isRight) return emptyList()
  val jsonElement = value.right as? JsonElement ?: return emptyList()
  if (!jsonElement.isJsonArray) return emptyList()
  val firstItem = jsonElement.asJsonArray.firstOrNull()?.takeIf { it.isJsonObject }?.asJsonObject ?: return emptyList()
  return try {
    decode(jsonElement, firstItem)
  }
  catch (e: JsonSyntaxException) {
    fileLogger().warn("Cannot decode a partial result chunk of the token ${params.token}", e)
    emptyList()
  }
}
