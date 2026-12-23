// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("ReplaceGetOrSet", "ReplacePutWithAssignment")

package com.intellij.platform.buildScripts.distGenerator

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** The longest line on which a list, a dict, a struct or a call stays in one piece. */
private const val MAX_LINE_LENGTH = 120

/**
 * A Starlark value as a tree. A generated `.bzl` file states its data as such trees, so one mechanism can name a shared
 * subtree and compute the difference of two products.
 */
internal sealed interface StarlarkValue

/** An expression without children: a rendered scalar, or the name of a constant. */
internal data class StarlarkExpression(@JvmField val text: String) : StarlarkValue

internal data class StarlarkList(@JvmField val items: List<StarlarkValue>) : StarlarkValue

internal data class StarlarkDict(@JvmField val entries: Map<String, StarlarkValue>) : StarlarkValue

/** A call of [function], such as `struct`, with the positional [arguments] first and then the [fields] by name. */
internal data class StarlarkCall(
  @JvmField val function: String,
  @JvmField val fields: Map<String, StarlarkValue>,
  @JvmField val arguments: List<StarlarkValue> = emptyList(),
) : StarlarkValue

/** `first + second`. */
internal data class StarlarkSum(@JvmField val first: StarlarkValue, @JvmField val second: StarlarkValue) : StarlarkValue

internal fun starlarkText(value: String): StarlarkValue = StarlarkExpression(quoteStarlarkString(value))

internal fun starlarkBoolean(value: Boolean): StarlarkValue = StarlarkExpression(if (value) "True" else "False")

internal fun starlarkStrings(values: Collection<String>): StarlarkValue = StarlarkList(values.map(::starlarkText))

/** A `struct(...)`. A field with a `null` value is left out. */
internal fun starlarkStruct(vararg fields: Pair<String, StarlarkValue?>): StarlarkCall = starlarkStruct(fields.asList())

internal fun starlarkStruct(fields: List<Pair<String, StarlarkValue?>>): StarlarkCall {
  val result = LinkedHashMap<String, StarlarkValue>()
  for ((name, value) in fields) {
    if (value != null) {
      result.put(name, value)
    }
  }
  return StarlarkCall("struct", result)
}

/** [value] as a string literal. A launch model holds a text of several lines, so a line break and a tab get an escape. */
private fun quoteStarlarkText(value: String): String {
  return value.split('\n').joinToString("\\n") { line ->
    line.split('\r').joinToString("\\r") { part -> part.split('\t').joinToString("\\t") { quoteStarlarkString(it).removeSurrounding("\"") } }
  }.let { "\"$it\"" }
}

internal fun starlarkValue(json: JsonElement): StarlarkValue = when (json) {
  is JsonNull -> StarlarkExpression("None")
  is JsonPrimitive -> when {
    json.isString -> StarlarkExpression(quoteStarlarkText(json.content))
    json.content == "true" || json.content == "false" -> starlarkBoolean(json.content == "true")
    else -> StarlarkExpression(json.content)
  }
  is JsonArray -> StarlarkList(json.map(::starlarkValue))
  is JsonObject -> StarlarkDict(json.mapValues { starlarkValue(it.value) })
}

/** The text of [value]. The first line starts after [column] characters, and each next line has [indent] before it. */
internal fun renderStarlark(value: StarlarkValue, indent: String = "", column: Int = indent.length): String {
  if (value is StarlarkExpression) {
    return value.text
  }
  // A nested collection on one line hides its structure, so only a collection of scalars or of flat calls stays there.
  if (isFlat(value)) {
    val inline = renderInline(value)
    if (column + inline.length < MAX_LINE_LENGTH) {
      return inline
    }
  }
  val childIndent = indent + INDENT
  fun block(open: String, rows: List<Pair<String, StarlarkValue>>, close: String): String = buildString {
    append(open).append('\n')
    for ((prefix, child) in rows) {
      append(childIndent).append(prefix).append(renderStarlark(child, childIndent, column = childIndent.length + prefix.length)).append(",\n")
    }
    append(indent).append(close)
  }
  return when (value) {
    is StarlarkExpression -> value.text
    is StarlarkList -> if (value.items.isEmpty()) "[]" else block("[", value.items.map { "" to it }, "]")
    is StarlarkDict -> {
      if (value.entries.isEmpty()) "{}" else block("{", value.entries.map { quoteStarlarkString(it.key) + ": " to it.value }, "}")
    }
    is StarlarkCall -> {
      block(value.function + "(", value.arguments.map { "" to it } + value.fields.map { it.key + " = " to it.value }, ")")
    }
    is StarlarkSum -> renderStarlark(value.first, indent, column) + " + " + renderStarlark(value.second, indent, column)
  }
}

private fun isFlat(value: StarlarkValue): Boolean = when (value) {
  is StarlarkExpression -> true
  is StarlarkList -> value.items.all { it is StarlarkExpression }
  is StarlarkDict -> value.entries.values.all { it is StarlarkExpression }
  is StarlarkCall -> (value.arguments + value.fields.values).all { it is StarlarkExpression || (it is StarlarkList && isFlat(it)) }
  is StarlarkSum -> isFlat(value.first) && isFlat(value.second)
}

private fun renderInline(value: StarlarkValue): String = when (value) {
  is StarlarkExpression -> value.text
  is StarlarkList -> value.items.joinToString(", ", "[", "]", transform = ::renderInline)
  is StarlarkDict -> value.entries.entries.joinToString(", ", "{", "}") { quoteStarlarkString(it.key) + ": " + renderInline(it.value) }
  is StarlarkCall -> {
    val parts = value.arguments.map(::renderInline) + value.fields.map { it.key + " = " + renderInline(it.value) }
    parts.joinToString(", ", value.function + "(", ")")
  }
  is StarlarkSum -> renderInline(value.first) + " + " + renderInline(value.second)
}

/**
 * [value] with each subtree replaced by the result of [transform], the children first. The path holds the field names,
 * the dict keys and the list indexes from the root.
 */
internal fun transformStarlark(
  value: StarlarkValue,
  path: List<String> = emptyList(),
  transform: (path: List<String>, value: StarlarkValue) -> StarlarkValue,
): StarlarkValue {
  fun child(name: String, value: StarlarkValue): StarlarkValue = transformStarlark(value, path + name, transform)
  return transform(path, when (value) {
    is StarlarkExpression -> value
    is StarlarkList -> StarlarkList(value.items.mapIndexed { index, item -> child(index.toString(), item) })
    is StarlarkDict -> StarlarkDict(value.entries.mapValues { child(it.key, it.value) })
    is StarlarkCall -> StarlarkCall(value.function, value.fields.mapValues { child(it.key, it.value) }, value.arguments)
    is StarlarkSum -> value
  })
}

/** What changes in a tree to get another one: the new value of a path, or `null` for a path that the other tree does not have. */
internal fun starlarkDifference(base: StarlarkValue, other: StarlarkValue, path: List<String> = emptyList()): Map<List<String>, StarlarkValue?> {
  val baseChildren = children(base)
  val otherChildren = children(other)
  if (base == other) {
    return emptyMap()
  }
  if (baseChildren == null || otherChildren == null || base.javaClass != other.javaClass) {
    return mapOf(path to other)
  }
  val result = LinkedHashMap<List<String>, StarlarkValue?>()
  for ((name, value) in otherChildren) {
    val old = baseChildren.get(name)
    if (old == null) result.put(path + name, value) else result.putAll(starlarkDifference(old, value, path + name))
  }
  for (name in baseChildren.keys - otherChildren.keys) {
    result.put(path + name, null)
  }
  return result
}

private fun children(value: StarlarkValue): Map<String, StarlarkValue>? = when (value) {
  is StarlarkDict -> value.entries
  is StarlarkCall -> if (value.function == "struct") value.fields else null
  else -> null
}
