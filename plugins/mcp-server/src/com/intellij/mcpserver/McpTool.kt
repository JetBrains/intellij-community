package com.intellij.mcpserver

import com.intellij.mcpserver.annotations.McpToolApi
import com.intellij.mcpserver.annotations.McpToolApiVersion
import kotlinx.serialization.json.JsonObject
import org.jetbrains.annotations.ApiStatus
import kotlin.coroutines.CoroutineContext

interface McpTool {

  /**
   * Whether this tool can be configured by users in MCP tool settings.
   *
   * Launch-managed tools should return `false`: their availability is determined by
   * connection-scoped runtime policy rather than persisted user settings.
   */
  val isUserConfigurable: Boolean
    get() = true

  /**
   * Whether this tool is enabled while MCP tool settings hold no state for it.
   *
   * A tool that needs an explicit opt-in should return `false`. The user then enables it in MCP tool settings.
   */
  val isEnabledByDefault: Boolean
    get() = true

  /**
   * The `execute_tool` command contract that the router serves this tool with. See [McpToolApi].
   * A tool that does not come from a toolset function reads no annotation, so it must override this to be V2.
   */
  @get:ApiStatus.Experimental
  val apiVersion: McpToolApiVersion
    get() = McpToolApiVersion.V1

  /**
   * Descriptor of the tool: name, description, and input parameters.
   */
  val descriptor: McpToolDescriptor

  /**
   * Logic of the tool.
   *
   * Project can be obtained via [CoroutineContext.project] or [CoroutineContext.projectOrNull] extension, but it may be null
   */
  suspend fun call(args: JsonObject): McpToolCallResult
}

sealed interface McpToolCallResultContent {
  class Text(val text: String) : McpToolCallResultContent {
    override fun toString(): String = text
  }
}

class McpToolCallResult(
  val content: Array<McpToolCallResultContent>,
  val structuredContent: JsonObject? = null,
  val isError: Boolean = false,
) {
  companion object {
    fun error(errorMessage: String, structuredContent: JsonObject? = null): McpToolCallResult =
      McpToolCallResult(content = arrayOf(McpToolCallResultContent.Text(errorMessage)),
                        structuredContent = structuredContent,
                        isError = true)

    fun text(text: String, structuredContent: JsonObject? = null): McpToolCallResult =
      McpToolCallResult(content = arrayOf(McpToolCallResultContent.Text(text)),
                        structuredContent = structuredContent)
  }

  override fun toString(): String {
    val result = content.joinToString("\n")
    if (isError) return "[error]: $result"
    return result
  }
}

open class McpExpectedError(val mcpErrorText: String, val mcpErrorStructureContent: JsonObject? = null) : Exception(mcpErrorText)

/**
 * Throws [McpExpectedError] with [message]
 *
 * The exception is caught by MCP server and returned to client as a well-rendered error
 */
fun mcpFail(message: String, mcpErrorStructureContent: JsonObject? = null): Nothing =
  throw McpExpectedError(message, mcpErrorStructureContent)
