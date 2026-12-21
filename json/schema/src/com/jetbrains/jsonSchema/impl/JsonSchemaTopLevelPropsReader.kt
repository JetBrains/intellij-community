// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.jsonSchema.impl

import com.intellij.json.JsonFileType
import com.intellij.json.json5.Json5FileType
import com.intellij.json.syntax.JsonSyntaxElementTypes
import com.intellij.json.syntax.JsonSyntaxLexer
import com.intellij.json.syntax.json5.Json5SyntaxLexer
import com.intellij.openapi.fileTypes.FileType
import com.intellij.platform.syntax.SyntaxElementType
import com.intellij.platform.syntax.element.SyntaxTokenTypes
import com.intellij.platform.syntax.lexer.Lexer
import org.jetbrains.annotations.ApiStatus

/**
 * Reads the root-level `$id`, `id` and `$schema` string properties of a JSON file with the lexer.
 * It does not use an index.
 */
@ApiStatus.Internal
object JsonSchemaTopLevelPropsReader {
  const val NULL: String = $$"$NULL$"
  const val SCHEMA_PROPERTY_NAME: String = $$"$schema"

  @JvmStatic
  fun readTopLevelProps(fileType: FileType, content: CharSequence): Map<String, String> {
    val map = HashMap<String, String>()
    if (fileType !is JsonFileType) return map

    val lexer: Lexer = if (fileType === Json5FileType.INSTANCE) Json5SyntaxLexer() else JsonSyntaxLexer()
    lexer.start(content)

    var nesting = 0
    var idFound = false
    var obsoleteIdFound = false
    var schemaFound = false
    while (!(idFound && schemaFound && obsoleteIdFound) && lexer.getTokenStart() < lexer.getBufferEnd()) {
      val token = lexer.getTokenType()
      if (token == JsonSyntaxElementTypes.L_CURLY) {
        nesting++
      }
      else if (token == JsonSyntaxElementTypes.R_CURLY) {
        nesting--
      }
      else if (nesting == 1 &&
               (token == JsonSyntaxElementTypes.DOUBLE_QUOTED_STRING ||
                token == JsonSyntaxElementTypes.SINGLE_QUOTED_STRING ||
                token == JsonSyntaxElementTypes.IDENTIFIER)) {
        when (lexer.getTokenText()) {
          $$"$id", $$"\"$id\"", $$"'$id'" ->
            idFound = captureValueIfString(lexer, map, JsonCachedValues.ID_CACHE_KEY) || idFound
          "id", "\"id\"", "'id'" ->
            obsoleteIdFound = captureValueIfString(lexer, map, JsonCachedValues.OBSOLETE_ID_CACHE_KEY) || obsoleteIdFound
          SCHEMA_PROPERTY_NAME, $$"\"$schema\"", $$"'$schema'" ->
            schemaFound = captureValueIfString(lexer, map, JsonCachedValues.URL_CACHE_KEY) || schemaFound
        }
      }
      lexer.advance()
    }
    map.putIfAbsent(JsonCachedValues.ID_CACHE_KEY, NULL)
    map.putIfAbsent(JsonCachedValues.OBSOLETE_ID_CACHE_KEY, NULL)
    map.putIfAbsent(JsonCachedValues.URL_CACHE_KEY, NULL)
    return map
  }

  private fun captureValueIfString(lexer: Lexer, destMap: MutableMap<String, String>, key: String): Boolean {
    lexer.advance()
    if (skipWhitespacesAndGetTokenType(lexer) != JsonSyntaxElementTypes.COLON) return false
    lexer.advance()
    val token = skipWhitespacesAndGetTokenType(lexer)
    if (token != JsonSyntaxElementTypes.DOUBLE_QUOTED_STRING && token != JsonSyntaxElementTypes.SINGLE_QUOTED_STRING) return false
    val text = lexer.getTokenText()
    destMap[key] = if (text.length <= 1) "" else text.substring(1, text.length - 1)
    return true
  }

  private fun skipWhitespacesAndGetTokenType(lexer: Lexer): SyntaxElementType? {
    while (lexer.getTokenType() == SyntaxTokenTypes.WHITE_SPACE ||
           lexer.getTokenType() == JsonSyntaxElementTypes.LINE_COMMENT ||
           lexer.getTokenType() == JsonSyntaxElementTypes.BLOCK_COMMENT) {
      lexer.advance()
    }
    return lexer.getTokenType()
  }
}
