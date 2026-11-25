package com.intellij.mcpserver.impl

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.mcpserver.ClientInfo
import com.intellij.mcpserver.McpServerBundle
import com.intellij.mcpserver.McpSessionInvocationMode
import com.intellij.mcpserver.McpTool
import com.intellij.mcpserver.McpToolCallResult
import com.intellij.mcpserver.McpToolFilter
import com.intellij.mcpserver.McpToolFilterProvider
import com.intellij.mcpserver.McpToolInvocationMode
import com.intellij.mcpserver.McpUnauthorizedRequestNotifier
import com.intellij.mcpserver.elicitation.McpElicitationKind
import com.intellij.mcpserver.elicitation.McpElicitationKind.CLI
import com.intellij.mcpserver.elicitation.McpElicitationKind.IDE
import com.intellij.mcpserver.elicitation.McpElicitationProvider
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
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.components.service
import com.intellij.openapi.components.serviceAsync
import com.intellij.openapi.components.serviceIfCreated
import com.intellij.openapi.components.serviceOrNull
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.diagnostic.trace
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileDocumentManager.ConflictResolution
import com.intellij.openapi.project.Project
import com.intellij.openapi.startup.ProjectActivity
import com.intellij.util.asDisposable
import com.intellij.util.concurrency.ThreadingAssertions
import com.intellij.util.concurrency.annotations.RequiresBackgroundThread
import com.intellij.util.io.delete
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.call
import io.ktor.server.cio.CIO
import io.ktor.server.cio.CIOApplicationEngine
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.request.uri
import io.ktor.server.response.respond
import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.server.ServerOptions
import io.modelcontextprotocol.kotlin.sdk.types.Implementation
import io.modelcontextprotocol.kotlin.sdk.types.ServerCapabilities
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.TestOnly
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.AclEntry
import java.nio.file.attribute.AclEntryPermission
import java.nio.file.attribute.AclEntryType
import java.nio.file.attribute.AclFileAttributeView
import java.nio.file.attribute.PosixFilePermissions
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.createDirectories
import kotlin.io.path.createFile
import kotlin.io.path.exists
import kotlin.io.path.fileStore
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.time.Duration.Companion.milliseconds

private val logger = logger<McpServerService>()
@ApiStatus.Internal
const val IJ_MCP_AUTH_TOKEN: String = "IJ_MCP_AUTH_TOKEN"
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

  // Declared before [server]: the start of the global server reads the token file.
  @get:ApiStatus.Internal
  val globalAuthTokenFile: Path = PathManager.getConfigDir().resolve("global_mcp_server_token.txt")

  // Every request compares its header against this value, so [updateGlobalAuthToken] takes effect without a restart.
  @Volatile
  internal var globalToken: String = getGlobalToken()
    private set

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

  /** The header name and the token that a request to the global server must carry. */
  @ApiStatus.Internal
  fun getGlobalAuthToken(): Pair<String, String> {
    return IJ_MCP_AUTH_TOKEN to globalToken
  }

  /**
   * Replaces the token of the global server and stores it in [globalAuthTokenFile]. Requests that arrive after this
   * call are checked against the new value, so no server restart is needed. Clients configured before the change
   * keep the old token and have to be reconfigured.
   */
  @ApiStatus.Internal
  fun updateGlobalAuthToken(newToken: String) {
    // The token travels in HTTP headers and JSON client configs, so anything outside printable ASCII breaks clients.
    require(newToken.isNotEmpty() && newToken.all { it.code in 33..126 }) {
      "The MCP server token must be printable ASCII characters without spaces"
    }
    val path = globalAuthTokenFile
    path.parent.createDirectories()
    path.writeText(newToken)
    setPermissionsToOwnerOnly(path)
    globalToken = newToken
    logger.trace("Global MCP server token updated in ${path}")
  }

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
  ) {
    // open server here on random port
    val uuid = UUID.randomUUID().toString()

    val server = privateServerMutex.withLock {
      if (privateServer.server == null) {
        logger.trace { "No active private server. Starting private MCP server..." }
        privateServer.server =
          startServer(desiredPort = McpServerSettings.DEFAULT_MCP_PRIVATE_PORT, isPrivateServer = true, elicitationKind = IDE)
      }
      privateServer.userCount++
      logger.trace { "Current private server user count before session $uuid: ${privateServer.userCount}" }
      return@withLock privateServer.server ?: error("Server must not be null")
    }
    try {
      val occupiedPort = server.engine.resolvedConnectors().first().port
      logger.trace { "Authorized MCP session started on port $occupiedPort" }
      activeAuthorizedSessions[uuid] = mcpSessionOptions
      coroutineScope {
        block(occupiedPort, IJ_MCP_AUTH_TOKEN, uuid)
      }
    }
    finally {
      activeAuthorizedSessions.remove(uuid)
      privateServerMutex.withLock {
        privateServer.userCount--
        logger.trace { "Current private server user count after session $uuid: ${privateServer.userCount}" }
        if (privateServer.userCount == 0) {
          logger.trace { "No active private server users. Stopping private MCP server..." }
          try {
            // if to call `stopSuspend` without NonCancellable in the case of the current coroutine cancellation the stopSuspend won't run
            // DO NOT merge `withContext(NonCancellable)` and `withContext(Dispatchers.IO)`, otherwise it throws cancellation
            withContext(NonCancellable) {
              withContext(Dispatchers.IO) {
                // timeout exception will be reported in the catch below
                withTimeout(2000.milliseconds) {
                  server.stopSuspend(gracePeriodMillis = 500, timeoutMillis = 1000)
                }
              }
            }
          }
          catch (t: Throwable) {
            rethrowControlFlowException(t)
            logger.error("Failed to gracefully shutdown authorized MCP server", t)
          }
          finally {
            privateServer.server = null
            logger.trace { "Private MCP server stopped" }
          }
        }
      }
      logger.trace { "Authorized MCP session stopped" }
    }
  }

  private fun isKnownToken(token: String): Boolean {
    return activeAuthorizedSessions.containsKey(token)
  }

  private fun getSessionOptions(token: String?): McpSessionOptions {
    return token?.let { activeAuthorizedSessions[token] }
           ?: McpSessionOptions(commandExecutionMode = AskCommandExecutionMode.RESPECT_GLOBAL_SETTINGS)
  }

  open val port: Int
    get() = (server.value ?: error("MCP Server is not enabled")).engineConfig.connectors.first().port

  internal fun resolvedConnectorHost(): String? {
    val currentServer = server.value ?: return null
    return currentServer.engineConfig.connectors.firstOrNull()?.host?.takeUnless { it.isBlank() }
  }

  /**
   * Handles changes to the MCP server settings, updating the server state and configuration accordingly.
   *
   * If the server is effectively disabled, this method stops the current server instance, if any.
   * If the server is enabled and the port is either unspecified or matches the currently used one, existing server instance is reused.
   * Otherwise, a new server with the updated configuration is started.
   *
   * @param enabled Indicates whether the MCP server is enabled.
   * @param port The optional port number to configure for the server. If null, the existing server port is reused.
   */
//todo: I think that should be a subscription to McpServerSettings
  @RequiresBackgroundThread(generateAssertion = false)
  fun settingsChanged(enabled: Boolean, port: Int? = null) {
    ThreadingAssertions.softAssertBackgroundThread()

    synchronized(serverStateLock) {
      val currentServer = server.value
      val effectivelyEnabled = enabled || isMcpServerForceEnabled()
      if (!effectivelyEnabled) {
        // stop old
        currentServer?.stop()
        server.value = null
      }
      else {
        // reuse old or start new
        enableIfNotExplicitlyDisabled()
        if (currentServer != null) {
          if (port == null || currentServer.engineConfig.connectors.firstOrNull()?.port == port) {
            // if there is a running server and the port did not change, reuse it.
            server.value = currentServer
          }
          else {
            // port changed, stop old
            currentServer.stop()
            server.value = startGlobalServer()
          }
        }
        else {
          server.value = startGlobalServer()
        }
      }
    }
  }

  internal class MyProjectListener : ProjectActivity {
    override suspend fun execute(project: Project) {
      val service = withContext(Dispatchers.IO) { serviceAsync<McpServerService>() } // start server if enabled
      service.showForceEnabledNotificationIfNeeded(project)
    }
  }

  private fun startGlobalServerIfEnabled(): EmbeddedServer<CIOApplicationEngine, CIOApplicationEngine.Configuration>? {
    if (!isMcpServerEffectivelyEnabled(McpServerSettings.getInstance().enableMcpServer)) return null
    return startGlobalServer()
  }

  private fun startGlobalServer(): EmbeddedServer<CIOApplicationEngine, CIOApplicationEngine.Configuration>? {
    val settings = McpServerSettings.getInstance()
    // Make sure the token is loaded
    this.getGlobalAuthToken()
    val forcePortState = getForcedMcpServerPortState()
    val desiredPort = when (forcePortState) {
      ForcedPortState.Absent -> settings.mcpServerPort
      is ForcedPortState.Valid -> forcePortState.port
      is ForcedPortState.Invalid -> {
        logger.error("Invalid MCP server port '${forcePortState.rawValue}' from system property '$IJ_MCP_FORCE_PORT_PROPERTY'")
        return null
      }
    }
    val requireExactPort = forcePortState is ForcedPortState.Valid
    val server = try {
      startServer(desiredPort = desiredPort, isPrivateServer = false, elicitationKind = CLI, requireExactPort = requireExactPort)
    }
    catch (t: Throwable) {
      if (!hasMcpServerRuntimeOverrides()) throw t

      val message = if (requireExactPort) {
        "Failed to start MCP server on forced port $desiredPort from system property '$IJ_MCP_FORCE_PORT_PROPERTY'"
      }
      else {
        "Failed to start MCP server with runtime overrides"
      }
      logger.error(message, t)
      return null
    }
    if (!hasMcpServerRuntimeOverrides()) {
      cs.launch {
        // save to settings can be done asynchronously
        val selectedPort = server.engine.resolvedConnectors().first().port
        settings.mcpServerPort = selectedPort
      }
    }
    // Warm the tool list up here rather than lazily on first use: this is where the latency matters, and it keeps the
    // reflection-heavy conversion in a coroutine, so neither an incoming session nor the settings UI has to block on it.
    cs.launch {
      toolsStateProviderAsync()
    }
    return server
  }

  private fun showForceEnabledNotificationIfNeeded(project: Project) {
    if (!isRunning || !isMcpServerForceEnabled()) return

    val message = getForcedMcpServerPortOrNull()?.let { forcedPort ->
      McpServerBundle.message(
        "mcp.server.force.enabled.notification.message.with.port",
        IJ_MCP_FORCE_ENABLE_PROPERTY,
        IJ_MCP_FORCE_PORT_PROPERTY,
        forcedPort.toString(),
      )
    } ?: McpServerBundle.message("mcp.server.force.enabled.notification.message", IJ_MCP_FORCE_ENABLE_PROPERTY)

    NotificationGroupManager.getInstance()
      .getNotificationGroup("MCP Server")
      .createNotification(
        McpServerBundle.message("mcp.server.force.enabled.notification.title"),
        message,
        NotificationType.INFORMATION,
      )
      .notify(project)
  }

  private fun startServer(
    desiredPort: Int,
    isPrivateServer: Boolean,
    elicitationKind: McpElicitationKind,
    requireExactPort: Boolean = false,
  ): EmbeddedServer<CIOApplicationEngine, CIOApplicationEngine.Configuration> {
    val resolvedPort = if (requireExactPort) {
      if (!isPortAvailable(desiredPort)) {
        throw IllegalStateException("Port $desiredPort is not available")
      }
      desiredPort
    }
    else {
      findFirstFreePort(desiredPort)
    }

    return cs.embeddedServer(CIO, host = "127.0.0.1", port = resolvedPort) {
      logger.trace { "Starting embedded MCP server on port $resolvedPort, isPrivateServer=$isPrivateServer" }
      installHostValidation()
      installHttpRequestPropagation()

      mcpPatched(prePhase = prePhase@{
        if (!isPrivateServer) {
          // for global server
          logger.trace("Checking authorization token for global MCP server")
          val authToken = call.request.headers[IJ_MCP_AUTH_TOKEN]
          // compare tokens in constant time, to avoid security breaches based on the response time of
          // normal string comparison
          if (!MessageDigest.isEqual(authToken?.toByteArray(), globalToken.toByteArray())) {
            call.respond(HttpStatusCode.Unauthorized, McpServerBundle.message("mcp.server.global.auth.token.invalid", IJ_MCP_AUTH_TOKEN))
            logger.warn("Rejected an unauthorized MCP request to ${call.request.uri} " +
                        "(user agent: ${call.request.headers[HttpHeaders.UserAgent]})")
            cs.launch {
              serviceOrNull<McpUnauthorizedRequestNotifier>()?.notifyUnauthorizedRequest(resolvedPort)
            }
            finish()
            return@prePhase
          }
        }
        // The global server may run before the user agreed to it, so the first call asks. The private server is
        // started by the IDE itself for a flow the user already began, so it needs no consent.
        if (!isPrivateServer && !serviceAsync<McpServerConsentGate>().awaitConsent()) {
          call.respond(HttpStatusCode.Forbidden, McpServerBundle.message("mcp.server.consent.not.granted"))
          finish()
          return@prePhase
        }
        if (isPrivateServer) {
          val authToken = call.request.headers[IJ_MCP_AUTH_TOKEN]
          if (authToken == null || !isKnownToken(authToken)) {
            call.respond(HttpStatusCode.Unauthorized, "MCP server is running in restricted mode. Please, provide valid authorization token")
            finish()
          }
        }
      }) { applicationCall, transport ->
        logger.trace { "Starting session" }

        // this is added because now a Kotlin MCP client doesn't support header adjusting for each request, only for initial one, see McpStdioRunner
        val projectPath = applicationCall.request.headers[IJ_MCP_SERVER_PROJECT_PATH]
        val authToken = if (isPrivateServer) applicationCall.request.headers[IJ_MCP_AUTH_TOKEN] else null
        val clientTagsHeader = applicationCall.request.headers[IJ_MCP_CLIENT_TAGS]

        val baseSessionOptions = getSessionOptions(authToken)
        // Check for tool filter from header (for stdio/CLI usage).
        // An authorized session with a fixed tool filter ignores the header, so the header cannot change the tools of a token.
        val allowedToolsFromHeader = applicationCall.request.headers[IJ_MCP_ALLOWED_TOOLS].takeIf { baseSessionOptions.toolFilter == null }
        val headerFilter = allowedToolsFromHeader?.let { toolsStr ->
          val tools = toolsStr.split(",").map { it.trim() }.filter { it.isNotEmpty() }.toSet()
          if (tools.isNotEmpty()) McpToolFilter.AllowList(tools) else McpToolFilter.AllowAll
        }

        val clientTags = clientTagsHeader?.let(::parseMcpClientTags) ?: baseSessionOptions.clientTags
        val useFiltersFromEP = allowedToolsFromHeader.isNullOrEmpty()
        // if no header provided, use the existing filter from sessionOptions
        val sessionOptions = if (headerFilter != null || clientTagsHeader != null) {
          baseSessionOptions.withClientTags(clientTags)
            .let { options -> headerFilter?.let(options::withToolFilter) ?: options }
        }
        else {
          baseSessionOptions
        }
        val mcpServer = Server(
          Implementation(
            name = "${ApplicationNamesInfo.getInstance().fullProductName} MCP Server",
            version = ApplicationInfo.getInstance().fullVersion
          ),
          ServerOptions(
            capabilities = ServerCapabilities(
              //prompts = ServerCapabilities.Prompts(listChanged = true),
              //resources = ServerCapabilities.Resources(subscribe = true, listChanged = true),
              tools = ServerCapabilities.Tools(listChanged = true),
              logging = null,
              experimental = null,
              prompts = null,
              resources = null,
            ),
            // The SDK runs a handler in its own scope, not in the HTTP call; the tools expect the context of this service.
            handlerCoroutineContext = cs.coroutineContext,
          )
        )

        val transportType = when {
          applicationCall.request.local.uri.startsWith("/sse") -> TransportType.SSE
          else -> TransportType.STREAMABLE_HTTP
        }

        // Create session-specific MCP tools manager
        val sessionToolsManager = McpSessionHandler(
          parentScope = cs,
          sessionOptions = sessionOptions,
          mcpServerService = this@McpServerService,
          mcpServer = mcpServer,
          transportType = transportType,
          projectPathFromInitialRequest = projectPath,
          elicitationKind = sessionOptions.elicitationKind ?: elicitationKind,
          useFiltersFromEP = useFiltersFromEP,
        )
        // Process initial tools immediately to fix race condition
        sessionToolsManager.updateTools()
        FileDocumentManager.getInstance().overrideConflictResolution(
          ConflictResolution.MERGE,
          sessionToolsManager.sessionScope.asDisposable(),
        )

        val session = sessionToolsManager.createAndInitializeSession(transport)

        return@mcpPatched session
      }
    }.start(wait = false)
  }

  fun getMcpTools(
    filter: McpToolFilter? = null,
    useFiltersFromEP: Boolean = true,
    clientInfo: Implementation? = null,
    sessionOptions: McpSessionOptions? = null,
    invocationMode: McpToolInvocationMode = McpToolInvocationMode.DIRECT,
  ): List<McpTool> {
    return getMcpToolsFiltered(filter,
                               useFiltersFromEP,
                               excludeProviders = emptySet(),
                               clientInfo = clientInfo,
                               sessionOptions = sessionOptions,
                               invocationMode = invocationMode)
  }

  /**
   * Same as [getMcpTools], but never blocks the calling thread on the initial tool conversion.
   */
  suspend fun getMcpToolsAsync(
    filter: McpToolFilter? = null,
    useFiltersFromEP: Boolean = true,
    clientInfo: Implementation? = null,
    sessionOptions: McpSessionOptions? = null,
    invocationMode: McpToolInvocationMode = McpToolInvocationMode.DIRECT,
  ): List<McpTool> {
    return getMcpToolsFilteredAsync(filter,
                                    useFiltersFromEP,
                                    excludeProviders = emptySet(),
                                    clientInfo = clientInfo,
                                    sessionOptions = sessionOptions,
                                    invocationMode = invocationMode)
  }

  /**
   * The very first call converts all tools and therefore must not happen on the EDT; afterwards this is a plain
   * state flow read. Use [getAllMcpToolsAsync] wherever the caller cannot know whether the tools are warm.
   */
  internal fun getAllMcpTools(): List<McpTool> {
    return toolsStateProvider.allTools.value
  }

  internal suspend fun getAllMcpToolsAsync(): List<McpTool> {
    return toolsStateProviderAsync().allTools.value
  }

  /**
   * Checks if there are any active MCP tools available after applying the filter.
   *
   * @param filter The filter to apply to the tools
   * @return true if at least one MCP tool is available after filtering, false otherwise
   */
  fun hasActiveMcpTools(filter: McpToolFilter?, invocationMode: McpSessionInvocationMode?): Boolean {
    return getMcpTools(filter = filter, invocationMode = when (invocationMode ?: McpToolFilterSettings.getInstance().invocationMode) {
      McpSessionInvocationMode.DIRECT -> McpToolInvocationMode.DIRECT
      McpSessionInvocationMode.VIA_ROUTER -> McpToolInvocationMode.DIRECT_WITH_ROUTER_ENABLED
    }).isNotEmpty()
  }

  /**
   * Same as [getMcpToolsFiltered], but never blocks the calling thread on the initial tool conversion.
   */
  suspend fun getMcpToolsFilteredAsync(
    filter: McpToolFilter? = null,
    useFiltersFromEP: Boolean = true,
    excludeProviders: Set<Class<out McpToolFilterProvider>>,
    clientInfo: Implementation? = null,
    sessionOptions: McpSessionOptions? = null,
    invocationMode: McpToolInvocationMode = McpToolInvocationMode.DIRECT,
  ): List<McpTool> {
    toolsStateProviderAsync()
    return withContext(Dispatchers.Default) {
      getMcpToolsFiltered(filter, useFiltersFromEP, excludeProviders, clientInfo, sessionOptions, invocationMode)
    }
  }

  /**
   * Returns MCP tools filtered by all filter providers except those specified in [excludeProviders].
   * This is useful for UI that needs to show tools filtered by some providers but not others
   * (e.g., showing tools for disallow list configuration without applying the disallow-list filter itself).
   *
   * The result always has the router tool, unless [McpSessionOptions.omitsUnusedRouterTool] is true. Then the result
   * has the router tool only in the [McpToolInvocationMode.DIRECT_WITH_ROUTER_ENABLED] pass, and only while a router-only
   * tool other than the router passes [filter]. A `DIRECT` pass and a pass without filter providers list every tool
   * directly. A `VIA_ROUTER` pass lists the tools behind the router, and the router does not route to itself.
   */
  fun getMcpToolsFiltered(
    filter: McpToolFilter? = null,
    useFiltersFromEP: Boolean = true,
    excludeProviders: Set<Class<out McpToolFilterProvider>>,
    clientInfo: Implementation? = null,
    sessionOptions: McpSessionOptions? = null,
    invocationMode: McpToolInvocationMode = McpToolInvocationMode.DIRECT,
  ): List<McpTool> {
    val allTools = getAllMcpTools()
    val filterAdjusted = filter ?: McpToolFilter.AllowAll
    val omitsUnusedRouterTool = sessionOptions?.omitsUnusedRouterTool == true

    val routerToolName = ROUTER_TOOL_NAME
    if (!useFiltersFromEP) {
      val tools = allTools.filter { tool ->
        val isRouterTool = tool.descriptor.name == routerToolName

        isRouterTool || filterAdjusted.shouldInclude(tool)
      }
      return withRouterTool(tools, allTools, listsRouter = !omitsUnusedRouterTool)
    }
    val filterProviders = McpToolFilterProvider.EP.extensionList
      .filter { provider -> excludeProviders.none { it.isInstance(provider) } }
    val context = McpToolFilterProvider.McpToolFilterContext(allTools)
    context.updateState(enabled = true) { it.descriptor.name == routerToolName }

    // Apply filter providers
    for (filterProvider in filterProviders) {
      filterProvider.applyFilters(context, clientInfo, sessionOptions, invocationMode)
    }

    val filteredTools = when (invocationMode) {
      McpToolInvocationMode.DIRECT -> context.onTools + context.routerOnlyTools
      McpToolInvocationMode.DIRECT_WITH_ROUTER_ENABLED -> context.onTools
      McpToolInvocationMode.VIA_ROUTER -> context.routerOnlyTools
    }.filter { filterAdjusted.shouldInclude(it) }
    val listsRouter = !omitsUnusedRouterTool ||
                      invocationMode == McpToolInvocationMode.DIRECT_WITH_ROUTER_ENABLED &&
                      context.routerOnlyTools.any { it.descriptor.name != routerToolName && filterAdjusted.shouldInclude(it) }
    return withRouterTool(filteredTools, allTools, listsRouter)
  }

  /**
   * Returns [tools] with the router tool when [listsRouter] is true, and without it otherwise.
   * A missing router tool from [allTools] goes to the end.
   */
  private fun withRouterTool(tools: List<McpTool>, allTools: List<McpTool>, listsRouter: Boolean): List<McpTool> {
    if (!listsRouter) {
      return tools.filter { it.descriptor.name != ROUTER_TOOL_NAME }
    }
    val routerTool = allTools.firstOrNull { it.descriptor.name == ROUTER_TOOL_NAME }
    return if (routerTool == null || routerTool in tools) tools else tools + routerTool
  }

  /** Applies the persisted enable setting after the [after] jobs complete, so a dying transition cannot override it. */
  fun scheduleResetToSettings(after: Collection<Job> = emptyList()): Job = cs.launch {
    after.joinAll()
    settingsChanged(McpServerSettings.getInstance().enableMcpServer)
  }

  /**
   * Calls the tool [toolName] with [arguments] in this process, as a session with [mcpSessionOptions] calls it. No server
   * starts, and no MCP session takes part. A caller of its own, such as a CLI of an agent, uses it.
   *
   * The call reaches only the tools that a session with [mcpSessionOptions] lists: its direct tools and, through the
   * router tool `execute_tool`, its routed tools. [projectPath] names the project of the call, and [clientInfo] names the
   * caller in the telemetry of the call. [elicitationProvider] is the provider of the caller. It answers each MCP
   * elicitation of a tool, also of a routed tool. Without it, the caller asks no user, and an MCP elicitation of a tool
   * fails the call. A tool that asks only with its IDE dialog still shows it. A routed tool runs only through the router.
   * An unknown tool, a project that does not resolve, and a failed tool give an error result.
   */
  @ApiStatus.Internal
  suspend fun callTool(
    mcpSessionOptions: McpSessionOptions,
    projectPath: String,
    clientInfo: ClientInfo,
    toolName: String,
    arguments: JsonObject,
    elicitationProvider: McpElicitationProvider? = null,
  ): McpToolCallResult = callToolInProcess(this, mcpSessionOptions, projectPath, clientInfo, toolName, arguments, elicitationProvider)

  // TODO: move trySetWindowsAcl and setPermissionsToOwnerOnly to a shared util; Junie, Fleet and DiscoveryService have copies.
  private fun trySetWindowsAcl(path: Path, permissions: Set<AclEntryPermission>) {
    val aclView = Files.getFileAttributeView(path, AclFileAttributeView::class.java)
    if (aclView == null) {
      logger.warn("Failed to set ACL on path: $path")
      return
    }
    val owner = aclView.owner
    val entry = AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(owner).setPermissions(permissions).build()
    try {
      aclView.acl = listOf(entry)
    }
    catch (e: IOException) {
      logger.warn("Failed to set ACL on path: $path", e)
    }
  }

  private fun setPermissionsToOwnerOnly(path: Path) {
    try {
      // only the owner can read/write
      Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rw-------"))
    }
    catch (_: UnsupportedOperationException) {
      trySetWindowsAcl(path,
                       setOf(
                         AclEntryPermission.READ_DATA,
                         AclEntryPermission.WRITE_DATA,
                         AclEntryPermission.APPEND_DATA,
                         AclEntryPermission.READ_ATTRIBUTES,
                         AclEntryPermission.WRITE_ATTRIBUTES,
                         AclEntryPermission.READ_NAMED_ATTRS,
                         AclEntryPermission.WRITE_NAMED_ATTRS,
                         AclEntryPermission.DELETE,
                         AclEntryPermission.READ_ACL,
                         AclEntryPermission.SYNCHRONIZE,
                       ))
    }
  }

  private fun getGlobalToken(): String {
    val path = globalAuthTokenFile
    logger.trace("Global MCP server token file: ${path}")
    if (path.exists()) {
      val token = path.readText().trim()
      if (token.isNotEmpty()) {
        // defensive mechanism, to ensure permissions were not manipulated.
        setPermissionsToOwnerOnly(path)
        return token
      }
      // if the file is empty, we delete it and fall onto fresh start
      path.delete()
    }
    // generate a token
    val uuid = UUID.randomUUID().toString()
    // make sure the path exists
    path.parent.createDirectories()
    // Create the file with owner-only permissions
    if (path.parent.fileStore().supportsFileAttributeView("posix")) {
      val permissions = PosixFilePermissions.fromString("rw-------")
      val attr = PosixFilePermissions.asFileAttribute(permissions)
      path.createFile(attr)
    }
    else {
      // Windows: the ACL is set after creation. The empty file is briefly open to others,
      // which the user-only config folder already prevents.
      path.createFile()
      setPermissionsToOwnerOnly(path)
    }
    path.writeText(uuid)
    logger.trace("Global MCP server token generated and written to ${path}")
    return uuid
  }
}
