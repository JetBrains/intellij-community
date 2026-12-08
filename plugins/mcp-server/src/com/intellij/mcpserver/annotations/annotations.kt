package com.intellij.mcpserver.annotations

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialInfo
import org.jetbrains.annotations.ApiStatus

/**
 * For a comprehensive authoring guide, see the [MCP Server README](../../../../../README.md).
 */
@Target(AnnotationTarget.FUNCTION)
annotation class McpTool(
  /**
   * Custom name for the tool. Function/method name will be used if not specified.
   */
  val name: String = "",

  /**
   * Optional human-readable title for the tool. If empty, a null value will be passed to protocol.
   */
  val title: String = "",

  /**
   * Whether the optional project-path selector is included in the tool input schema.
   */
  val includeProjectPath: Boolean = true,
)

enum class McpToolHintValue {
  UNSPECIFIED,
  TRUE,
  FALSE,
}

@Target(AnnotationTarget.FUNCTION)
annotation class McpToolHints(
  /**
   * Whether the tool does not modify its environment.
   */
  val readOnlyHint: McpToolHintValue = McpToolHintValue.UNSPECIFIED,

  /**
   * Whether the tool performs destructive updates.
   */
  val destructiveHint: McpToolHintValue = McpToolHintValue.UNSPECIFIED,

  /**
   * Whether repeated calls with the same arguments have no additional effect.
   */
  val idempotentHint: McpToolHintValue = McpToolHintValue.UNSPECIFIED,

  /**
   * Whether the tool may interact with an open world of external entities.
   */
  val openWorldHint: McpToolHintValue = McpToolHintValue.UNSPECIFIED,
)

@OptIn(ExperimentalSerializationApi::class)
@SerialInfo
@Target(AnnotationTarget.FUNCTION, AnnotationTarget.VALUE_PARAMETER, AnnotationTarget.PROPERTY, AnnotationTarget.TYPE)
annotation class McpDescription(val description: String)

/**
 * Command-line affordances for one parameter, honoured by the `execute_tool` router when it parses a
 * command string for a [McpToolApiVersion.V2] tool. Direct tool calls pass named JSON and ignore this entirely.
 *
 * Positional order has to be declared rather than inferred from the Kotlin parameter order, because
 * the two legitimately differ: `find_usages(filePath, symbolName)` reads naturally on a command line
 * as `find_usages <symbolName> <filePath>`, and the Kotlin order cannot be changed without breaking
 * named-argument callers.
 */
@ApiStatus.Experimental
@Target(AnnotationTarget.VALUE_PARAMETER)
annotation class McpCliArg(
  /**
   * Zero-based slot for a value given without its flag name. `-1` means the parameter is flag-only.
   * A positional whose type is an array absorbs every remaining bare value, the way `grep PATTERN
   * [FILE...]` does, so it must be declared last.
   */
  val positional: Int = -1,

  /**
   * Single-character alias, spelled `-x` on the command line. Empty means none.
   */
  val short: String = "",

  /**
   * The array parameter a *repeat* of this flag binds to instead of erroring. Empty means a repeat
   * stays an error.
   *
   * This is what lets `search_text --q Foo --q Bar` fill `queries` while a single `--q` still fills
   * `q`, so a caller never has to know the second parameter exists. It is declared here rather than
   * hardcoded in the router because the router has no business knowing that two named parameters of
   * some particular tool are related — the same reason `-C` is a real parameter and not a router rule.
   */
  val repeatsInto: String = "",
)

/**
 * The `execute_tool` command contract that the router serves a tool with.
 */
@ApiStatus.Experimental
enum class McpToolApiVersion {
  /** Flag-value pairs only, JSON output. The default. */
  V1,

  /**
   * Adds [McpCliArg] positional values, short aliases and repeated flags, rejects an unknown flag, answers `--describe`,
   * and returns a location result as grep lines unless the caller passes `--format json`.
   */
  V2,
}

/**
 * Serves a tool, or every tool of an annotated toolset class, with [version] of the `execute_tool` command contract.
 * An annotation on the tool function wins over the one on its class. A direct tool call ignores it.
 */
@ApiStatus.Experimental
@Target(AnnotationTarget.FUNCTION, AnnotationTarget.CLASS)
annotation class McpToolApi(val version: McpToolApiVersion)
