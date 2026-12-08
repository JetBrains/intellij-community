// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.mcpserver.toolsets.general

import com.intellij.mcpserver.McpRouterResultRenderer
import com.intellij.mcpserver.McpToolSchema
import com.intellij.mcpserver.annotations.McpToolApiVersion
import com.intellij.mcpserver.impl.ReflectionCallableMcpTool
import com.intellij.mcpserver.impl.util.FLAG_PREFIX
import com.intellij.mcpserver.impl.util.McpCliSpec
import com.intellij.mcpserver.impl.util.parseCommandArgs
import com.intellij.mcpserver.impl.util.tokenizeCommand
import com.intellij.mcpserver.mcpFail
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import com.intellij.mcpserver.McpTool as McpToolDef

private const val DESCRIBE_FLAG = "--describe"
private const val HELP_FLAG = "--help"
private const val FORMAT_FLAG = "--format"
private const val TEXT_FORMAT = "text"
private const val JSON_FORMAT = "json"

/**
 * The [McpToolApiVersion.V2] half of `execute_tool`: shell-style tokens, positional values, strict flag checks,
 * `--describe`, and the text form of a [McpRouterResultRenderer].
 *
 * A V1 tool never reaches this code.
 */
internal object ExecuteToolV2 {
  /** The arguments after the tool name, tokenized with the V2 quoting rules. */
  fun tokenizeArgs(command: String): List<String> = tokenizeCommand(command).drop(1)

  /**
   * Whether the caller asks for the contract rather than a call.
   *
   * A tool that declares its own `describe` or `help` parameter keeps it: the router must not shadow a real parameter.
   */
  fun wantsDescription(properties: JsonObject, args: List<String>): Boolean {
    return args.takeWhile { it != FLAG_PREFIX }.any { arg ->
      when (arg) {
        DESCRIBE_FLAG -> !properties.containsKey("describe")
        HELP_FLAG -> !properties.containsKey("help")
        else -> false
      }
    }
  }

  /**
   * Splits off `--format`, which the router answers itself. A tool that declares its own `format` parameter keeps it.
   */
  fun extractFormat(properties: JsonObject, args: List<String>): Pair<List<String>, String?> {
    if (properties.containsKey("format")) return args to null

    val remaining = mutableListOf<String>()
    var format: String? = null
    var index = 0
    while (index < args.size) {
      val arg = args[index]
      when {
        // A value after a bare `--` is the tool's, even when it looks like `--format`.
        arg == FLAG_PREFIX -> {
          remaining.addAll(args.subList(index, args.size))
          break
        }
        arg == FORMAT_FLAG -> {
          format = args.getOrNull(index + 1) ?: mcpFail("$FORMAT_FLAG requires a value: $TEXT_FORMAT or $JSON_FORMAT")
          index += 2
        }
        arg.startsWith("$FORMAT_FLAG=") -> {
          format = arg.substringAfter('=')
          index++
        }
        else -> {
          remaining.add(arg)
          index++
        }
      }
    }
    if (format != null && format != TEXT_FORMAT && format != JSON_FORMAT) {
      mcpFail("Unknown $FORMAT_FLAG value '$format'. Accepted: $TEXT_FORMAT, $JSON_FORMAT.")
    }
    return remaining to format
  }

  fun parseArgs(tool: McpToolDef, args: List<String>): JsonObject =
    parseCommandArgs(args, tool.descriptor.inputSchema.propertiesSchema, cliSpec(tool))

  /** The parameter names that the schema does not declare, and the required ones that the call leaves out. */
  fun checkArgs(tool: McpToolDef, jsonArgs: JsonObject): Pair<List<String>, List<String>> {
    val schema = tool.descriptor.inputSchema
    val unknown = jsonArgs.keys.filter { it !in schema.propertiesSchema.keys }
    val missing = schema.requiredProperties.filter { it !in jsonArgs }
    return unknown to missing
  }

  /** The text of the toolset renderer, or the JSON when the toolset has no renderer or the caller passes `--format json`. */
  fun render(tool: McpToolDef, format: String?, result: String): String {
    if (format == JSON_FORMAT) return result
    return renderer(tool)?.renderRouterResult(tool.descriptor, result) ?: result
  }

  /** The parameter contract, read from the registered schema. */
  fun describeTool(tool: McpToolDef): String {
    val schema = tool.descriptor.inputSchema
    val spec = cliSpec(tool)
    return buildString {
      appendLine("${tool.descriptor.name} — ${tool.descriptor.description}")
      appendLine()
      appendLine("Synopsis: ${usageSynopsis(tool)}")
      appendLine(if (renderer(tool) != null) "Output: the text form of the toolset; $FORMAT_FLAG $JSON_FORMAT returns JSON" else "Output: JSON")
      appendLine()
      appendLine("Parameters:")
      for (name in orderedParams(schema)) {
        val required = if (name in schema.requiredProperties) "required" else "optional"
        val alias = shortAlias(spec, name)?.let { ", -$it" } ?: ""
        val repeatable = spec.repeatsInto[name]?.let { " repeatable, several fill --$it;" } ?: ""
        append("  --$name$alias (${paramType(schema, name)},$repeatable $required)")
        paramDescription(schema, name)?.let { append(": $it") }
        appendLine()
      }
      // The flat list cannot show the nested shape of an array or an object parameter, so the raw schema follows.
      if (orderedParams(schema).any { paramType(schema, it) == "array" || paramType(schema, it) == "object" }) {
        appendLine()
        appendLine("JSON Schema:")
        append(schema.prettyPrint())
      }
    }.trimEnd()
  }

  /** The error for an unknown or a missing parameter, with the synopsis, so that the caller can fix the call at once. */
  fun usageError(tool: McpToolDef, passed: Set<String>, unknown: List<String>, missing: List<String>): String {
    val required = tool.descriptor.inputSchema.requiredProperties
    val requires = if (required.isEmpty()) "takes no required parameters" else "requires ${required.joinToString(", ")}"
    val passedNames = if (passed.isEmpty()) "nothing" else passed.joinToString(", ")
    return buildString {
      appendLine("${tool.descriptor.name} $requires; you passed $passedNames")
      if (unknown.isNotEmpty()) appendLine("  unknown parameter(s): ${unknown.joinToString(", ")}")
      if (missing.isNotEmpty()) appendLine("  missing required parameter(s): ${missing.joinToString(", ")}")
      appendLine("Synopsis: ${usageSynopsis(tool)}")
      append("Run  execute_tool(command=\"${tool.descriptor.name} --describe\")  for the full contract.")
    }
  }

  /**
   * One-line synopsis. A positional parameter shows in its slot without a flag name, because that is the shorter spelling.
   */
  private fun usageSynopsis(tool: McpToolDef): String {
    val schema = tool.descriptor.inputSchema
    val spec = cliSpec(tool)
    val positionals = spec.positionals
    // A repeat target is left out: the caller repeats the flag.
    val repeatTargets = positionals.mapNotNull { spec.repeatsInto[it] }.toSet()
    val parts = mutableListOf<String>()
    for ((slot, name) in positionals.withIndex()) {
      val repeatsInto = spec.repeatsInto[name]
      // `...` is true only of an array slot, or of a repeatable scalar in the last slot: a second bare value fills the next slot.
      val absorbs = paramType(schema, name) == "array" || (repeatsInto != null && slot == positionals.lastIndex)
      val token = "<$name>${if (absorbs) "..." else ""}"
      parts.add(if (name in schema.requiredProperties || repeatsInto != null) token else "[$token]")
    }
    for (name in orderedParams(schema)) {
      if (name in positionals || name in repeatTargets) continue
      val token = "--$name <${paramType(schema, name)}>"
      parts.add(if (name in schema.requiredProperties) token else "[$token]")
    }
    return (listOf(tool.descriptor.name) + parts).joinToString(" ")
  }

  private fun cliSpec(tool: McpToolDef): McpCliSpec = (tool as? ReflectionCallableMcpTool)?.cliSpec ?: McpCliSpec.EMPTY

  private fun renderer(tool: McpToolDef): McpRouterResultRenderer? = (tool as? ReflectionCallableMcpTool)?.toolset as? McpRouterResultRenderer

  private fun shortAlias(spec: McpCliSpec, name: String): String? = spec.shorts.entries.firstOrNull { it.value == name }?.key

  private fun orderedParams(schema: McpToolSchema): List<String> {
    val names = schema.propertiesSchema.keys
    return names.filter { it in schema.requiredProperties } + names.filter { it !in schema.requiredProperties }
  }

  private fun paramType(schema: McpToolSchema, name: String): String =
    ((schema.propertiesSchema[name] as? JsonObject)?.get("type") as? JsonPrimitive)?.content ?: "string"

  private fun paramDescription(schema: McpToolSchema, name: String): String? =
    ((schema.propertiesSchema[name] as? JsonObject)?.get("description") as? JsonPrimitive)?.content
}
