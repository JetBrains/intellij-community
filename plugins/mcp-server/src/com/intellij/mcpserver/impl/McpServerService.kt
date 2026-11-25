package com.intellij.mcpserver.impl

import com.intellij.mcpserver.ClientInfo
import com.intellij.mcpserver.McpSessionInvocationMode
import com.intellij.mcpserver.McpToolCallResult
import com.intellij.mcpserver.McpToolFilter
import com.intellij.mcpserver.McpToolFilterProvider
import com.intellij.mcpserver.McpToolInvocationMode
import com.intellij.mcpserver.elicitation.McpElicitationKind
import com.intellij.mcpserver.elicitation.McpElicitationKind.CLI
import com.intellij.mcpserver.elicitation.McpElicitationKind.IDE
import com.intellij.mcpserver.impl.util.network.McpServerConnectionAddressProvider
import com.intellij.mcpserver.impl.util.network.findFirstFreePort
import com.intellij.mcpserver.impl.util.network.installHostValidation
import com.intellij.mcpserver.impl.util.network.installHttpRequestPropagation
import com.intellij.mcpserver.impl.util.network.isPortAvailable
import com.intellij.mcpserver.impl.util.network.mcpPatched
import com.intellij.mcpserver.settings.McpServerConsent
import com.intellij.mcpserver.settings.McpServerSettings
import com.intellij.mcpserver.settings.McpToolFilterSettings
import com.intellij.mcpserver.stdio.IJ_MCP_ALLOWED_TOOLS
import com.intellij.mcpserver.stdio.IJ_MCP_SERVER_PROJECT_PATH
import com.intellij.mcpserver.toolsets.general.ROUTER_TOOL_NAME
import com.intellij.mcpserver.toolwindow.TransportType
import com.intellij.mcpserver.util.enableIfNotExplicitlyDisabled
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.application.ApplicationInfo
import com.intellij.openapi.application.ApplicationNamesInfo
import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.service
import com.intellij.openapi.components.serviceAsync
import com.intellij.openapi.components.serviceIfCreated
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.diagnostic.trace
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileDocumentManager.ConflictResolution
import com.intellij.openapi.project.Project
import com.intellij.openapi.startup.ProjectActivity
import com.intellij.util.asDisposable
import com.intellij.util.concurrency.ThreadingAssertions
import com.intellij.util.concurrency.annotations.RequiresBackgroundThread
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.call
import io.ktor.server.cio.CIO
import io.ktor.server.cio.CIOApplicationEngine
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.response.respond
import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.server.ServerOptions
import io.modelcontextprotocol.kotlin.sdk.types.Implementation
import io.modelcontextprotocol.kotlin.sdk.types.ServerCapabilities
import kotlinx.coroutines.CoroutineScope
import kotlinx.serialization.json.JsonObject
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.TestOnly
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.milliseconds

private val logger = logger<McpServerService>()
internal val IJ_MCP_AUTH_TOKEN: String = ::IJ_MCP_AUTH_TOKEN.name
internal const val IJ_MCP_CLIENT_TAGS: String = "IJ_MCP_CLIENT_TAGS"

internal fun parseMcpClientTags(value: String?): Set<String> {
  return value
           ?.splitToSequence(',')
           ?.map { it.trim() }
           ?.filter { it.isNotEmpty() }
           ?.toCollection(linkedSetOf())
         ?: emptySet()
}

open class McpServerService(val cs: CoroutineScope) {
  enum class AskCommandExecutionMode {
    ASK,
    DONT_ASK,

    /**
     * Respects brave mode flag
     */
    RESPECT_GLOBAL_SETTINGS,
  }

  class McpSessionOptions(
    val commandExecutionMode: AskCommandExecutionMode,
    val toolFilter: McpToolFilter? = null,
    val localAgentId: String? = null,
    val invocationMode: McpSessionInvocationMode? = null,
  ) {
    /**
     * Names the chat this session serves, for `McpCallOwnerTelemetryProvider` to resolve into analytics ids.
     *
     * Deliberately not [localAgentId]: that one already means three things, and the two surfaces disagree on which.
     * AIR puts a thread id there and AI Assistant an agent type, so it identifies a chat on one surface only.
     */
    var ownerKey: String? = null
      private set

    var clientTags: Set<String> = emptySet()
      private set

    var elicitationKind: McpElicitationKind? = null
      private set

    /**
     * Lists the router tool only while the session has a router-only tool, a tool that the agent can reach only through
     * the router. False keeps the default contract, in which the session always lists the router.
     */
    var omitsUnusedRouterTool: Boolean = false
      private set

    constructor(
      commandExecutionMode: AskCommandExecutionMode,
      toolFilter: McpToolFilter?,
      localAgentId: String?,
      invocationMode: McpSessionInvocationMode?,
      elicitationKind: McpElicitationKind?,
    ) : this(commandExecutionMode, toolFilter, localAgentId, invocationMode) {
      this.elicitationKind = elicitationKind
    }

    constructor(
      commandExecutionMode: AskCommandExecutionMode,
      toolFilter: McpToolFilter?,
      localAgentId: String?,
      invocationMode: McpSessionInvocationMode?,
      elicitationKind: McpElicitationKind?,
      clientTags: Set<String>,
    ) : this(commandExecutionMode, toolFilter, localAgentId, invocationMode, elicitationKind) {
      this.clientTags = clientTags.toSet()
    }

    /** Returns a copy naming the chat this session serves. A blank key is no key. */
    fun withOwnerKey(ownerKey: String?): McpSessionOptions =
      copy().also { it.ownerKey = ownerKey?.takeIf(String::isNotBlank) }

    /** Returns a copy that lists the router tool only while the session has a router-only tool. See [omitsUnusedRouterTool]. */
    @ApiStatus.Internal
    fun withUnusedRouterToolOmitted(): McpSessionOptions =
      copy().also { it.omitsUnusedRouterTool = true }

    internal fun withToolFilter(toolFilter: McpToolFilter): McpSessionOptions =
      copy(toolFilter = toolFilter)

    internal fun withClientTags(clientTags: Set<String>): McpSessionOptions =
      copy(clientTags = clientTags)

    private fun copy(
      toolFilter: McpToolFilter? = this.toolFilter,
      clientTags: Set<String> = this.clientTags,
    ): McpSessionOptions {
      return McpSessionOptions(
        commandExecutionMode = commandExecutionMode,
        toolFilter = toolFilter,
        localAgentId = localAgentId,
        invocationMode = invocationMode,
        elicitationKind = elicitationKind,
        clientTags = clientTags,
      ).also {
        it.ownerKey = ownerKey
        it.omitsUnusedRouterTool = omitsUnusedRouterTool
      }
    }

    @Deprecated("ABI compat with 261.22158 that doesn't have `localAgentId`", level = DeprecationLevel.HIDDEN)
    constructor(
      commandExecutionMode: AskCommandExecutionMode,
      toolFilter: McpToolFilter = McpToolFilter.AllowAll,
    ) : this(commandExecutionMode, toolFilter, null)
  }

  companion object {
    fun getInstance(): McpServerService {
      return service()
    }

    fun getInstanceIfCreated(): McpServerService? = serviceIfCreated()

    suspend fun getInstanceAsync(): McpServerService = serviceAsync()

    internal val callId = AtomicInteger(0)

    @ApiStatus.Internal
    fun useRouterByDefault() {
      McpToolFilterSettings.getInstance().invocationMode = McpSessionInvocationMode.VIA_ROUTER
    }
  }

  private val toolsStateProviderLock = Any()

  @Volatile
  private var toolsStateProviderOrNull: McpToolsListProvider? = null

  /**
   * Synchronous fallback for the non-suspend API. Converting the tools is slow, so this must not be called on the EDT;
   * prefer [toolsStateProviderAsync], which also converts them concurrently.
   */
  @get:RequiresBackgroundThread(generateAssertion = false /* IJPL-115548 */)
  internal val toolsStateProvider: McpToolsListProvider
    get() = toolsStateProviderOrNull ?: publishToolsStateProvider(McpToolsListProvider.computeAllMcpTools())

  internal suspend fun toolsStateProviderAsync(): McpToolsListProvider {
    return toolsStateProviderOrNull ?: publishToolsStateProvider(McpToolsListProvider.computeAllMcpToolsAsync())
  }

  /**
   * The tools are converted before the lock is taken, so a caller that loses the race merely discards its own list and
   * the extension point listeners are registered exactly once.
   */
  private fun publishToolsStateProvider(initialTools: McpToolsListProvider.ProviderTools): McpToolsListProvider {
    return synchronized(toolsStateProviderLock) {
      toolsStateProviderOrNull ?: McpToolsListProvider(cs, initialTools).also { toolsStateProviderOrNull = it }
    }
  }

  @TestOnly
  internal fun isToolsStateProviderInitialized(): Boolean = toolsStateProviderOrNull != null

  private val server = MutableStateFlow(startGlobalServerIfEnabled())

  /**
   * Guards every start-stop transition of [server]. A `MutableStateFlow.update` CAS loop cannot serialize them.
   * A CAS retry would run the start and stop side effects again. A stop that overlaps a slow startup
   * would see no server to stop, and the startup would then publish a running server.
   */
  private val serverStateLock = Any()

  private class ServerAndCount(var server: EmbeddedServer<CIOApplicationEngine, CIOApplicationEngine.Configuration>?, var userCount: Int)

  private val privateServer: ServerAndCount = ServerAndCount(null, 0)
  private val privateServerMutex = Mutex()

  private val activeAuthorizedSessions = ConcurrentHashMap<String, McpSessionOptions>()

  val isRunning: Boolean
    get() = server.value != null

  /**
   * Observable state for the global MCP SSE server: the resolved loopback port when the server is running,
   * or `null` when it is stopped. Preferred over polling [isRunning] / [port] by lifecycle-aware components
   * (see `McpWslForwarderService`).
   */
  @get:ApiStatus.Internal
  val serverPortFlow: StateFlow<Int?> by lazy {
    server.map { it?.engineConfig?.connectors?.firstOrNull()?.port }
      .stateIn(cs, SharingStarted.Eagerly, server.value?.engineConfig?.connectors?.firstOrNull()?.port)
  }

  // For tests
  val theOnlySession: McpSessionOptions?
    @ApiStatus.Internal
    get() = if (activeAuthorizedSessions.size == 1) activeAuthorizedSessions.values.firstOrNull() else null

  private val connectionAddressProvider: McpServerConnectionAddressProvider
    get() = service()

  val serverSseUrl: String
    get() = connectionAddressProvider.serverSseUrl

  val serverStreamUrl: String
    get() = connectionAddressProvider.serverStreamUrl

  fun start() {
    val settings = McpServerSettings.getInstance()
    settings.enableMcpServer = true
    // Every caller either showed the consent dialog first, or is an explicit command such as the headless starter.
    settings.consent = McpServerConsent.GRANTED
    settingsChanged(true)
  }

  fun stop() {
    McpServerSettings.getInstance().enableMcpServer = false
    settingsChanged(false)
  }

  // probably we have to add an ability to configure server before start (like tools list, features, etc.)
  /**
   * Starts an isolated MCP on a separate port that doesn't interfere with the main MCP server,
   * thus it can be used even if the main MCP server is enabled by a user.
   * This isolated server runs only for the method execution period.
   * The server is secured by a temporary token IJ_MCP_AUTH_TOKEN that is generated for each session.
   * The calling site should pass the token value in http headers.
   * @param block suspend function that runs in the isolated MCP server context
   */
  suspend fun authorizedSession(
    mcpSessionOptions: McpSessionOptions,
    block: suspend CoroutineScope.(port: Int, authTokenName: String, authTokenValue: String) -> Unit,
  )

  /**
   * Calls the tool [toolName] with [arguments] in this process, as a session with [mcpSessionOptions] calls it. No server
   * starts, and no MCP session takes part. A caller of its own, such as a CLI of an agent, uses it.
   *
   * The call reaches only the tools that a session with [mcpSessionOptions] lists: its direct tools and, through the
   * router tool `execute_tool`, its routed tools. [projectPath] names the project of the call, and [clientInfo] names the
   * caller in the telemetry of the call. The caller asks no user, so an MCP elicitation of a tool fails the call. A tool
   * that asks only with its IDE dialog still shows it. A routed tool runs only through the router. An unknown tool, a
   * project that does not resolve, and a failed tool give an error result.
   */
  @ApiStatus.Internal
  suspend fun callTool(
    mcpSessionOptions: McpSessionOptions,
    projectPath: String,
    clientInfo: ClientInfo,
    toolName: String,
    arguments: JsonObject,
  ): McpToolCallResult
}
