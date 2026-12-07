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

/**
 * One block of the content of a [McpToolCallResult].
 *
 * A later version can add a kind of block. A reader in a plugin that builds against an older version must accept a kind
 * that it does not know, for example with an `else` branch. An exhaustive `when` then throws `NoWhenBranchMatchedException`.
 */
sealed interface McpToolCallResultContent {
  class Text(val text: String) : McpToolCallResultContent {
    override fun toString(): String = text
  }

  /**
   * An image block. An MCP client gets it as an image content block.
   *
   * [data] is the image in base64. [mimeType] is the media type of the image, such as `image/png`.
   * [toString] gives `[image <mimeType>, <n> bytes]` with the decoded size, never the data.
   */
  class Image(val data: String, val mimeType: String) : McpToolCallResultContent {
    override fun toString(): String = "[image $mimeType, ${decodedSize()} bytes]"

    private fun decodedSize(): Int {
      val padding = data.takeLastWhile { it == '=' }.length
      return data.length / 4 * 3 - padding
    }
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
