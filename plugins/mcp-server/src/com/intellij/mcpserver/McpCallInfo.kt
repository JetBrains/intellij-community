package com.intellij.mcpserver

import com.intellij.concurrency.IntelliJContextElement
import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.mcpserver.impl.McpServerService
import com.intellij.mcpserver.impl.util.projectPathParameterName
import com.intellij.mcpserver.util.getPathForMcp
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import org.jetbrains.annotations.ApiStatus
import java.util.UUID
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * Identity of one MCP tool call as reported to analytics, unlike [McpCallInfo.callId], which is an in-run counter that
 * restarts with the IDE and so cannot join rows across sessions.
 */
@JvmInline
value class McpToolCallId(val value: String) {
  companion object {
    fun generate(): McpToolCallId = McpToolCallId(UUID.randomUUID().toString())
  }
}

class McpCallInfo(
  val callId: Int,
  val clientInfo: ClientInfo,
  val project: Project?,
  val mcpToolDescriptor: McpToolDescriptor,
  val rawArguments: JsonObject,
  val meta: JsonObject,
  val mcpSessionOptions: McpServerService.McpSessionOptions,
  val headers: McpCallHeaders = emptyMcpCallHeaders(),
  // todo drop default, drop nullability
  val sessionId: String? = null,
  // Minted here rather than by the caller so that every construction site gets a value unique to its call.
  val toolCallId: McpToolCallId = McpToolCallId.generate(),
) {
  /**
   * The tools that the router tool of this call reaches: the direct and the routed tools of its session. `null` for a
   * call outside a session, such as an LSP command, which reaches every tool.
   */
  internal var routableTools: (() -> List<McpTool>)? = null

  override fun toString(): String {
    return "McpCallAdditionalData(id=$callId, clientInfo=$clientInfo, toolName=${mcpToolDescriptor.name}"
  }
}

class McpCallHeaders {
  private val headers: Map<String, List<String>>

  constructor(headers: Map<String, List<String>>) {
    this.headers = headers.entries.associateBy({ it.key.lowercase() }, { it.value })
  }

  fun get(header: String): List<String>? = headers[header.lowercase()]
}

fun emptyMcpCallHeaders(): McpCallHeaders = McpCallHeaders(emptyMap())

class ClientInfo(val name: String, val version: String)

class McpCallAdditionalDataElement(val additionalData: McpCallInfo) : AbstractCoroutineContextElement(Key), IntelliJContextElement {
  companion object Key : CoroutineContext.Key<McpCallAdditionalDataElement>
}

val CoroutineContext.mcpCallInfoOrNull: McpCallInfo? get() = get(McpCallAdditionalDataElement)?.additionalData
val CoroutineContext.mcpCallInfo: McpCallInfo get() = mcpCallInfoOrNull ?: error("mcpCallAdditionalData called outside of a MCP call")

val CoroutineContext.mcpToolCallIdOrNull: McpToolCallId? get() = mcpCallInfoOrNull?.toolCallId

/**
 * Returns information about the MCP client that is calling a tool.
 */
val CoroutineContext.clientInfo: ClientInfo get() = mcpCallInfo.clientInfo


/**
 * Returns information about the MCP tool that is called.
 */
val CoroutineContext.currentToolDescriptor: McpToolDescriptor get() = mcpCallInfo.mcpToolDescriptor

/**
 * Returns the tool that the router tool `execute_tool` dispatches in this call, or `null` outside a dispatched tool.
 * [currentToolDescriptor] names the router tool in such a call.
 */
@get:ApiStatus.Internal
val CoroutineContext.mcpDispatchedToolOrNull: McpToolDescriptor? get() = get(McpDispatchedToolElement)?.descriptor

/** Carries the [descriptor] of the tool that the router tool dispatches, see [mcpDispatchedToolOrNull]. */
internal class McpDispatchedToolElement(
  val descriptor: McpToolDescriptor,
) : AbstractCoroutineContextElement(McpDispatchedToolElement), IntelliJContextElement {
  companion object Key : CoroutineContext.Key<McpDispatchedToolElement>
}

/**
 * The same as [projectOrNull], but throws an McpExpectedError if no project is open.
 */
val CoroutineContext.project: Project
  get() = projectOrNull ?: throw McpExpectedError("No project opened")

/*
 * The project path can be specified by the several ways: env, headers or as via the implicit tool parameter `projectPathParameterName`
 *
 * If a project is not specified and the only project is opened it will be returned.
 * If a project is not specified and multiple projects are opened it will throw an McpExpectedError with a list of open projects to suggest them to an LLM
 */
val CoroutineContext.projectOrNull: Project?
  get() {
    val projectFromContext = mcpCallInfo.project
    if (projectFromContext != null) {
      checkProjectTrusted(projectFromContext)
      return projectFromContext
    }
    val openProjects = ProjectManager.getInstance().openProjects
    when (openProjects.size) {
      0 -> return null
      1 -> {
        checkProjectTrusted(openProjects[0])
        return openProjects[0]
      }
      else -> {
        throw noSuitableProjectError("No exact project is specified while multiple projects are opened.")
      }
    }
  }

/**
 * Rejects a call into an untrusted project. The IDE opens an untrusted project in safe mode and runs no code from it,
 * so the MCP server runs no tool in it either.
 */
internal fun checkProjectTrusted(project: Project) {
  if (!TrustedProjects.isProjectTrusted(project)) {
    throw McpExpectedError(
      "The project '${project.name}' is open in safe mode because the user has not trusted it. " +
      "MCP tools are not available for an untrusted project. Ask the user to trust the project in the IDE.")
  }
}

fun noSuitableProjectError(messagePrefix: String): McpExpectedError {
  val openProjects = ProjectManager.getInstance().openProjects
  val projects = OpenProjects(openProjects.mapNotNull { project -> project.getPathForMcp()?.let { ProjectInfo(it) } })

  return McpExpectedError(mcpErrorText = """$messagePrefix
              | You may specify the project path via `$projectPathParameterName` parameter when calling a tool. 
              | If you're aware of the current working directory you may pass it as `$projectPathParameterName`. 
              | In the case when it's unobvious which project to use you have to ASK the USER about a project providing him a numbered list of the projects.
              | Currently open projects: ${Json.encodeToString(projects)}""".trimMargin(),
                          mcpErrorStructureContent = Json.encodeToJsonElement(projects).jsonObject)
}

@Serializable
data class ProjectInfo(val path: String)
@Serializable
data class OpenProjects(val projects: List<ProjectInfo>)