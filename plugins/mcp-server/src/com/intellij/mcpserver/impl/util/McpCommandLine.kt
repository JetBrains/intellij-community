// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.mcpserver.impl.util

import com.intellij.mcpserver.McpExpectedError
import com.intellij.mcpserver.annotations.McpCliArg
import com.intellij.mcpserver.mcpFail
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlin.reflect.KCallable
import kotlin.reflect.KParameter
import kotlin.reflect.full.findAnnotation

internal const val FLAG_PREFIX: String = "--"

/**
 * Splits an `execute_tool` command string into tokens.
 *
 * - Inside single quotes every character is literal, also a backslash.
 * - Inside double quotes only `\"` is an escape.
 * - Outside quotes a backslash is literal, unless whitespace or a quote follows it. An unquoted regex such as `\bFoo\b` stays intact.
 * - An unterminated quote is an error.
 *
 * A command with balanced quotes splits as [com.intellij.util.execution.ParametersListUtil.parse] splits it.
 * This includes `\'` inside single quotes: when the literal reading leaves a quote open, the command is read again with that escape.
 */
internal fun tokenizeCommand(command: String): List<String> {
  return try {
    tokenizeCommand(command, legacySingleQuoteEscape = false)
  }
  catch (unterminated: McpExpectedError) {
    // Only the `\'` escape can close the quote. If it cannot, report the first error.
    if (!command.contains("\\'")) throw unterminated
    runCatching { tokenizeCommand(command, legacySingleQuoteEscape = true) }.getOrElse { throw unterminated }
  }
}

private fun tokenizeCommand(command: String, legacySingleQuoteEscape: Boolean): List<String> {
  val tokens = mutableListOf<String>()
  val token = StringBuilder()
  // Tells an empty token from no token, so that `--q ''` passes an empty value.
  var started = false
  var index = 0

  fun flush() {
    if (started || token.isNotEmpty()) {
      tokens.add(token.toString())
      token.setLength(0)
      started = false
    }
  }

  while (index < command.length) {
    val char = command[index]
    when {
      char.isWhitespace() -> {
        flush()
        index++
      }
      char == '\'' -> {
        started = true
        index++
        index = appendSingleQuoted(command, index, token, legacySingleQuoteEscape)
      }
      char == '"' -> {
        started = true
        index++
        index = appendDoubleQuoted(command, index, token)
      }
      char == '\\' -> {
        val next = command.getOrNull(index + 1)
        when {
          next != null && (next.isWhitespace() || next == '\'' || next == '"') -> {
            token.append(next)
            index += 2
          }
          else -> {
            token.append(char)
            index++
          }
        }
        started = true
      }
      else -> {
        token.append(char)
        started = true
        index++
      }
    }
  }

  flush()
  return tokens
}

/** Reads a single-quoted run from [index]. With [legacyEscape], `\'` does not close the run. */
private fun appendSingleQuoted(command: String, index: Int, token: StringBuilder, legacyEscape: Boolean): Int {
  var cursor = index
  while (cursor < command.length) {
    val char = command[cursor]
    if (char == '\'') return cursor + 1
    if (legacyEscape && char == '\\' && command.getOrNull(cursor + 1) == '\'') {
      token.append('\'')
      cursor += 2
      continue
    }
    token.append(char)
    cursor++
  }
  mcpFail(unterminatedQuote('\'', command.substring(index)))
}

/** Reads a double-quoted run from [index]. Returns the index after the closing quote. */
private fun appendDoubleQuoted(command: String, index: Int, token: StringBuilder): Int {
  var cursor = index
  while (cursor < command.length) {
    val char = command[cursor]
    when (char) {
      '"' -> return cursor + 1
      '\\' -> {
        if (command.getOrNull(cursor + 1) == '"') {
          token.append('"')
          cursor += 2
        }
        else {
          token.append(char)
          cursor++
        }
      }
      else -> {
        token.append(char)
        cursor++
      }
    }
  }
  mcpFail(unterminatedQuote('"', command.substring(index)))
}

private fun unterminatedQuote(quote: Char, rest: String): String =
  "Unterminated $quote quote in command: the rest of the command became one value ($rest). Close the quote."

/** The exact property name, else the only one with the same name in lowercase without `_` and `-`, as V1 does. */
private fun resolveLongFlag(name: String, propertiesSchema: JsonObject): String {
  if (propertiesSchema.containsKey(name)) return name
  val folded = foldFlagName(name)
  return propertiesSchema.keys.singleOrNull { foldFlagName(it) == folded } ?: name
}

private fun foldFlagName(name: String): String = name.lowercase().replace("_", "").replace("-", "")

/**
 * Binds the tokens of a V2 command to the parameters of a tool. Each value gets the JSON type that the schema names.
 *
 * - `--flag value` and `--flag=value`.
 * - A repeated flag appends to an `array` parameter. On a scalar parameter it is an error, unless [McpCliArg.repeatsInto] names a target.
 * - A bare value for an array of strings becomes an array of one element. Another array needs JSON.
 * - A `boolean` flag without a value means `true`.
 * - A value without a flag fills the next free [McpCliArg.positional] slot. A short alias is `-x` or `-xVALUE`.
 * - A bare `--` ends the flags, so that a value can start with a dash.
 */
internal fun parseCommandArgs(args: List<String>, propertiesSchema: JsonObject, spec: McpCliSpec = McpCliSpec.EMPTY): JsonObject {
  val collected = LinkedHashMap<String, MutableList<String>>()
  var positionalCursor = 0
  // The array positional currently taking bare values, once one has started absorbing.
  var absorbing: String? = null
  var flagsEnded = false
  var index = 0

  fun add(name: String, value: String) {
    collected.getOrPut(name) { mutableListOf() }.add(value)
  }

  fun bindPositional(value: String) {
    absorbing?.let {
      add(it, value)
      return
    }
    // Skip a slot that a flag filled: `--q Foo bar` puts `bar` in the next slot.
    while (positionalCursor < spec.positionals.size && spec.positionals[positionalCursor] in collected) {
      positionalCursor++
    }
    val name = spec.positionals.getOrNull(positionalCursor) ?: mcpFail(positionalError(value, spec))
    add(name, value)
    if (schemaType(propertiesSchema, name) == "array") absorbing = name else positionalCursor++
  }

  /** Binds [name] to the value at [index] + 1, or to bare presence for a boolean. Returns the next index. */
  fun bindFlag(name: String, index: Int): Int {
    val next = args.getOrNull(index + 1)
    if (schemaType(propertiesSchema, name) == "boolean" && (next == null || next.startsWith("-"))) {
      add(name, "true")
      return index + 1
    }
    add(name, next ?: mcpFail("Parameter '$name' requires a value"))
    return index + 2
  }

  while (index < args.size) {
    val arg = args[index]
    when {
      // Everything after a bare `--` is a value, so a query may start with a dash.
      !flagsEnded && arg == FLAG_PREFIX -> {
        flagsEnded = true
        index++
      }
      !flagsEnded && arg.startsWith(FLAG_PREFIX) -> {
        val rest = arg.substring(FLAG_PREFIX.length)
        val separator = rest.indexOf('=')
        if (separator > 0) {
          add(resolveLongFlag(rest.substring(0, separator), propertiesSchema), rest.substring(separator + 1))
          index++
        }
        else {
          index = bindFlag(resolveLongFlag(rest, propertiesSchema), index)
        }
      }
      !flagsEnded && arg.length > 1 && arg.startsWith("-") -> {
        val body = arg.substring(1)
        val letter = body.take(1)
        val name = spec.shorts[letter] ?: mcpFail(unknownShortError(letter, spec))
        val inline = body.drop(1)
        when {
          inline.isEmpty() -> index = bindFlag(name, index)
          // `-AB` where both are known shorts is a cluster, not `-A` with the value `B`.
          inline.all { spec.shorts.containsKey(it.toString()) } -> mcpFail(
            "Short flags cannot be combined: '$arg'. Pass them separately, e.g. " +
            body.map { "-$it" }.joinToString(" ") + "."
          )
          else -> {
            add(name, inline)
            index++
          }
        }
      }
      else -> {
        bindPositional(arg)
        index++
      }
    }
  }

  return buildJsonObject {
    for ((name, values) in applyRepeatTargets(collected, spec)) {
      put(name, coerceValues(name, values, propertiesSchema))
    }
  }
}

/** Moves a repeated scalar flag to the array parameter that [McpCliArg.repeatsInto] names. */
private fun applyRepeatTargets(collected: Map<String, MutableList<String>>, spec: McpCliSpec): Map<String, List<String>> {
  if (spec.repeatsInto.isEmpty() || collected.none { it.value.size > 1 && it.key in spec.repeatsInto }) return collected

  val result = LinkedHashMap<String, List<String>>()
  for ((name, values) in collected) {
    val target = spec.repeatsInto[name]
    if (values.size > 1 && target != null) {
      if (collected.containsKey(target)) {
        mcpFail(
          "Pass either a repeated '$FLAG_PREFIX$name' or '$FLAG_PREFIX$target', not both: " +
          "a merged answer would hide which one you meant."
        )
      }
      result[target] = values
    }
    else {
      result[name] = values
    }
  }
  return result
}

/** The positional order, the short aliases and the repeat targets that the [McpCliArg] annotations of a tool declare. */
internal class McpCliSpec(
  val positionals: List<String>,
  /** Short alias -> parameter name. */
  val shorts: Map<String, String>,
  /** Parameter name -> the array parameter that takes a repeat of it. */
  val repeatsInto: Map<String, String>,
) {
  companion object {
    val EMPTY: McpCliSpec = McpCliSpec(emptyList(), emptyMap(), emptyMap())

    fun of(callable: KCallable<*>): McpCliSpec {
      val parameters = callable.parameters.filter { it.kind == KParameter.Kind.VALUE }
      val names = parameters.mapNotNull { it.name }.toSet()
      val positionals = mutableListOf<Pair<Int, String>>()
      val shorts = mutableMapOf<String, String>()
      val repeatsInto = mutableMapOf<String, String>()
      for (parameter in parameters) {
        val name = parameter.name ?: continue
        val cli = parameter.findAnnotation<McpCliArg>() ?: continue
        if (cli.positional >= 0) positionals += cli.positional to name
        if (cli.short.isNotEmpty()) shorts[cli.short] = name
        if (cli.repeatsInto in names) repeatsInto[name] = cli.repeatsInto
      }
      if (positionals.isEmpty() && shorts.isEmpty() && repeatsInto.isEmpty()) return EMPTY
      return McpCliSpec(positionals.sortedBy { it.first }.map { it.second }, shorts, repeatsInto)
    }
  }
}

private fun positionalError(value: String, spec: McpCliSpec): String = when {
  spec.positionals.isEmpty() ->
    "Invalid argument format: '$value'. This tool takes only '${FLAG_PREFIX}paramName value' pairs. " +
    "For object/array parameters pass a JSON value, e.g. --findings '[{...}]'."
  else ->
    "Unexpected extra value '$value'. This tool takes positional values in the order " +
    spec.positionals.joinToString(" ") { "<$it>" } +
    ", and every one of them is already set; pass anything further with its '${FLAG_PREFIX}name'."
}

private fun unknownShortError(letter: String, spec: McpCliSpec): String {
  val known = spec.shorts.entries.sortedBy { it.key }.joinToString(", ") { "-${it.key} (${it.value})" }
  return if (known.isEmpty()) "Unknown flag '-$letter'. This tool has no short flags; use '${FLAG_PREFIX}name value'."
  else "Unknown short flag '-$letter'. Known short flags: $known."
}

private fun coerceValues(name: String, values: List<String>, propertiesSchema: JsonObject): JsonElement {
  val type = schemaType(propertiesSchema, name)
  if (values.size == 1) return convertToJsonValue(name, values.single(), propertiesSchema)

  if (type == "array") {
    // A value that is a JSON array adds its elements: `--paths a --paths '["b","c"]'` gives a flat list.
    return JsonArray(values.flatMap { value ->
      val asArray = if (value.trimStart().startsWith("[")) runCatching { McpServerJson.parseToJsonElement(value) }.getOrNull() as? JsonArray else null
      asArray ?: listOf(itemPrimitive(name, value, propertiesSchema))
    })
  }
  // The caller reports an unknown parameter as unknown, so a repeat of it is not an error here.
  if (propertiesSchema.containsKey(name)) {
    mcpFail("Parameter '$name' was given ${values.size} times but takes a single value: ${values.joinToString(", ")}")
  }
  return JsonPrimitive(values.last())
}

/** One element of a repeated array flag, typed by the array's declared item type. */
private fun itemPrimitive(name: String, value: String, propertiesSchema: JsonObject): JsonElement {
  return when (arrayItemType(propertiesSchema, name)) {
    "integer", "number" -> numberPrimitive(name, value)
    "boolean" -> booleanPrimitive(name, value)
    else -> JsonPrimitive(value)
  }
}

private fun convertToJsonValue(paramName: String, value: String, propertiesSchema: JsonObject): JsonElement {
  return when (schemaType(propertiesSchema, paramName)) {
    "boolean" -> booleanPrimitive(paramName, value)
    "integer", "number" -> numberPrimitive(paramName, value)
    "array" -> {
      if (!value.trimStart().startsWith("[") && arrayItemType(propertiesSchema, paramName) == "string") {
        JsonArray(listOf(JsonPrimitive(value)))
      }
      else {
        parseAsStructuredJson(paramName, value, "array") { it is JsonArray }
      }
    }
    "object" -> parseAsStructuredJson(paramName, value, "object") { it is JsonObject || it is JsonArray }
    else -> JsonPrimitive(value)
  }
}

private fun schemaType(propertiesSchema: JsonObject, name: String): String =
  ((propertiesSchema[name] as? JsonObject)?.get("type") as? JsonPrimitive)?.content ?: "string"

private fun arrayItemType(propertiesSchema: JsonObject, name: String): String? {
  val items = (propertiesSchema[name] as? JsonObject)?.get("items") as? JsonObject
  return (items?.get("type") as? JsonPrimitive)?.content
}

private val TRUE_VALUES = setOf("true", "1", "yes", "on")
private val FALSE_VALUES = setOf("false", "0", "no", "off")

private fun booleanPrimitive(paramName: String, value: String): JsonPrimitive {
  val normalized = value.lowercase()
  return when (normalized) {
    in TRUE_VALUES -> JsonPrimitive(true)
    in FALSE_VALUES -> JsonPrimitive(false)
    else -> mcpFail(
      "Parameter '$paramName' expects a boolean, got '$value'. " +
      "Accepted: ${(TRUE_VALUES + FALSE_VALUES).joinToString(", ")}, or the flag alone for true."
    )
  }
}

private fun numberPrimitive(paramName: String, value: String): JsonPrimitive {
  value.toLongOrNull()?.let { return JsonPrimitive(it) }
  value.toDoubleOrNull()?.let { return JsonPrimitive(it) }
  mcpFail("Parameter '$paramName' expects a number, got '$value'")
}

internal fun parseAsStructuredJson(
  paramName: String,
  value: String,
  typeName: String,
  predicate: (JsonElement) -> Boolean,
): JsonElement {
  val parsed = try {
    McpServerJson.parseToJsonElement(value)
  }
  catch (e: SerializationException) {
    mcpFail("Parameter '$paramName' expects a JSON $typeName, got: $value (${e.message})")
  }
  if (!predicate(parsed)) {
    mcpFail("Parameter '$paramName' expects a JSON $typeName, got ${parsed::class.simpleName}: $value")
  }
  return parsed
}
