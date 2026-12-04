@file:OptIn(ExperimentalSerializationApi::class)

package com.intellij.mcpserver.clients

import com.intellij.ide.plugins.PluginManagerCore
import com.intellij.mcpserver.clients.configs.ExistingConfig
import com.intellij.mcpserver.clients.configs.STDIOServerConfig
import com.intellij.mcpserver.clients.configs.ServerConfig
import com.intellij.mcpserver.createStdioMcpServerCommandLine
import com.intellij.mcpserver.impl.IJ_MCP_AUTH_TOKEN
import com.intellij.mcpserver.impl.McpServerService
import com.intellij.mcpserver.impl.getForcedMcpServerPortOrNull
import com.intellij.mcpserver.impl.util.network.McpServerConnectionAddressProvider
import com.intellij.mcpserver.settings.McpServerSettings
import com.intellij.mcpserver.stdio.IJ_MCP_SERVER_PORT
import com.intellij.mcpserver.stdio.main
import com.intellij.openapi.application.ApplicationNamesInfo
import com.intellij.openapi.util.NlsContexts
import com.intellij.openapi.util.registry.Registry
import com.intellij.platform.eel.ExecuteProcessException
import com.intellij.platform.eel.provider.LocalEelDescriptor
import com.intellij.platform.eel.provider.toEelApi
import com.intellij.platform.eel.provider.utils.lines
import com.intellij.platform.eel.spawnProcess
import com.intellij.util.text.SemVer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.ClassDiscriminatorMode
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonIgnoreUnknownKeys
import kotlinx.serialization.json.JsonNames
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.encodeToStream
import kotlinx.serialization.json.jsonObject
import org.jetbrains.annotations.TestOnly
import org.jetbrains.annotations.VisibleForTesting
import java.net.URI
import java.nio.file.AccessDeniedException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.Locale
import kotlin.io.path.createParentDirectories
import kotlin.io.path.exists
import kotlin.io.path.inputStream
import kotlin.io.path.outputStream
import kotlin.math.abs
import kotlin.reflect.jvm.javaMethod

abstract class McpClient(
  @NlsContexts.BorderTitle val mcpClientInfo: McpClientInfo,
  val configPath: Path,
) {

  override fun toString(): String = mcpClientInfo.displayName

  protected val sseUrl: String
    get() = connectionAddressProvider?.serverSseUrl ?: defaultSseUrl

  /**
   * The value that a project config gets for the token header. The client expands it from its environment at start.
   * `null` when the client cannot expand a variable, so the project config gets no token header.
   */
  protected open val projectScopeTokenPlaceholder: String?
    get() = $$"${$$IJ_MCP_AUTH_TOKEN}"

  protected open val streamableHttpUrl: String
    get() = connectionAddressProvider?.serverStreamUrl ?: defaultStreamUrl

  open fun isConfigured(): Boolean? = true

  open fun hasConfigArtifacts(): Boolean = configPath.exists()

  open fun mcpServersKey(): String = "mcpServers"

  /**
   * Attempts to configure an MCP client with the provider server configuration.
   *
   * It is possible that the client does not support this particular configuration (i.e., the client is not ready for Streamable HTTP at the moment).
   * If this is the case, then an [McpClientConfigurationException] gets thrown.
   * @return null if configuration was completed without errors, or an error message otherwise
   */
  @Throws(McpClientConfigurationException::class)
  open suspend fun configure(config: ServerConfig) {
    val existingConfig = readExistingConfig()
    val updatedConfig = buildUpdatedConfig(existingConfig, config)
    writeConfigToFile(updatedConfig)
  }

  class McpClientConfigurationException(override val message: String) : Exception(message)

  suspend fun autoConfigure() {
    val streamableHttpConfig = getStreamableHttpConfig()
    if (streamableHttpConfig != null && runCatching { configure(streamableHttpConfig) }.isSuccess) {
      return
    }
    val sseConfig = getSSEConfig()
    if (sseConfig != null && runCatching { configure(sseConfig) }.isSuccess) {
      return
    }
    return configure(getStdioConfig())
  }

  suspend fun getPreferredConfig(projectBasePath: String? = null): ServerConfig {
    return getStreamableHttpConfig() ?: getSSEConfig() ?: getStdioConfig()
  }

  open suspend fun getStreamableHttpConfig(): ServerConfig? = null

  open suspend fun getSSEConfig(): ServerConfig? = null

  fun getStdioConfig(): ServerConfig {
    val authToken = expectedToken(inStdioConfig = true)?.let { IJ_MCP_AUTH_TOKEN to it }
    val cmd =
      createStdioMcpServerCommandLine(McpServerService.getInstance().port, null, authToken)
    return STDIOServerConfig(command = cmd.exePath, args = cmd.parametersList.parameters, env = cmd.environment)
  }

  protected open fun readMcpServers(): Map<String, ExistingConfig>? {
    return runCatching {
      if (!configPath.exists()) return null
      json.decodeFromStream<McpServers>(configPath.inputStream()).mcpServers
    }.getOrNull()
  }

  protected fun isStdIOConfigured(): Boolean? {
    val mcpServers = readMcpServers()
    if (mcpServers?.isEmpty() ?: true) return null
    return mcpServers.any { (_, serverConfig) ->
      serverConfig.command?.contains("java") == true &&
      serverConfig.env?.containsKey(::IJ_MCP_SERVER_PORT.name) == true &&
      serverConfig.args?.contains(::main.javaMethod!!.declaringClass.name) == true
    }
  }

  protected fun isSSEOrStreamConfigured(): Boolean? {
    val mcpServers = readMcpServers()
    if (mcpServers?.isEmpty() ?: true) return null
    return mcpServers.any { (_, serverConfig) ->
      serverConfig.url?.let { matchesCurrentServerUrl(it) } == true
    }
  }

  fun hasPromotionCandidateConfig(expectedPort: Int = expectedPromotionPort()): Boolean {
    return promotionCandidateServers(expectedPort).isNotEmpty()
  }

  /** Whether this client's configuration already points at this IDE's MCP server. */
  fun isConnectedToThisIde(): Boolean = isConfigured() == true && isConfigUpToDate()

  @Deprecated("The check also compares the token.", ReplaceWith("isConfigUpToDate(expectedPort)"))
  fun isPortCorrect(expectedPort: Int = expectedPromotionPort()): Boolean = isConfigUpToDate(expectedPort)

  fun isConfigUpToDate(expectedPort: Int = expectedPromotionPort()): Boolean {
    val candidates = promotionCandidateServers(expectedPort)
    return candidates.isEmpty() || candidates.any { serverConfig -> reachesThisIde(serverConfig, expectedPort) }
  }

  /**
   * Whether a URL configuration that reaches this IDE lacks a header of [buildScopeHeaders], for example one that an
   * earlier IDE version wrote. The check compares the header names only, so a value that the user changed stays.
   * [isConfigUpToDate] ignores the headers, because its callers report a configuration that it rejects as a port mismatch.
   */
  fun missesScopeHeaders(expectedPort: Int = expectedPromotionPort()): Boolean {
    val expectedHeaders = buildScopeHeaders().orEmpty().keys - IJ_MCP_AUTH_TOKEN
    if (expectedHeaders.isEmpty()) return false
    return promotionCandidateServers(expectedPort).any { serverConfig ->
      serverConfig.url != null &&
      reachesThisIde(serverConfig, expectedPort) &&
      !serverConfig.headers.orEmpty().keys.containsAll(expectedHeaders)
    }
  }

  fun hasAnyMcpServerNamed(names: Set<String>): Boolean =
    readMcpServers()?.keys?.any { it in names } == true

  fun getConfiguredTransportTypes(): Set<TransportType> {
    val mcpServers = readMcpServers() ?: return emptySet()
    if (mcpServers.isEmpty()) return emptySet()

    val result = mutableSetOf<TransportType>()

    for ((_, serverConfig) in mcpServers) {
      if (serverConfig.command != null) {
        result.add(TransportType.STDIO)
      }

      when (serverConfig.type) {
        "sse" -> result.add(TransportType.SSE)
        "http" -> result.add(TransportType.STREAMABLE_HTTP)
      }
    }

    return result
  }

  fun getTransportTypesDisplayString(): String? {
    val types = getConfiguredTransportTypes()
    if (types.isEmpty()) return null

    return types.joinToString(", ") { type ->
      when (type) {
        TransportType.STDIO -> "Stdio"
        TransportType.SSE -> "SSE"
        TransportType.STREAMABLE_HTTP -> "HTTP Stream"
      }
    }
  }

  open fun buildScopeHeaders(): Map<String, String>? {
    return expectedToken(inStdioConfig = false)?.let { mapOf(IJ_MCP_AUTH_TOKEN to it) }
  }

  /**
   * Whether [serverConfig] reaches this IDE: the port matches, a global configuration carries the current token,
   * and a project URL configuration carries the token placeholder. A project stdio configuration carries no token.
   * A configuration that an earlier IDE version wrote has no token, so it does not match.
   */
  private fun reachesThisIde(serverConfig: ExistingConfig, targetPort: Int): Boolean {
    serverConfig.url?.let { url ->
      (val host, val port, val path) = parseServerUrl(url) ?: return false
      return path in STREAM_PATHS && hostMatchesCurrent(host) && port == targetPort && carriesExpectedToken(serverConfig)
    }

    if (serverConfig.command?.contains("java") == true &&
        serverConfig.env?.containsKey(::IJ_MCP_SERVER_PORT.name) == true &&
        serverConfig.args?.contains(::main.javaMethod!!.declaringClass.name) == true) {
      val configuredPort = serverConfig.env[::IJ_MCP_SERVER_PORT.name]?.toIntOrNull()
      return configuredPort == targetPort && serverConfig.env[IJ_MCP_AUTH_TOKEN] == expectedToken(inStdioConfig = true)
    }
    return true
  }

  /**
   * Whether the URL configuration [serverConfig] carries the token that this client expects in its headers.
   * A client that gets the token another way overrides it.
   */
  protected open fun carriesExpectedToken(serverConfig: ExistingConfig): Boolean =
    serverConfig.headers?.get(IJ_MCP_AUTH_TOKEN) == expectedToken(inStdioConfig = false)

  /**
   * The token that a configuration of this client carries: the current token in the global scope,
   * [projectScopeTokenPlaceholder] in a project URL configuration, and nothing in a project stdio configuration.
   */
  private fun expectedToken(inStdioConfig: Boolean): String? = when {
    mcpClientInfo.scope is McpClientInfo.McpClientScope.McpClientGlobalScope -> McpServerService.getInstance().getGlobalAuthToken().second
    inStdioConfig -> null
    else -> projectScopeTokenPlaceholder
  }

  private fun promotionCandidateServers(expectedPort: Int): List<ExistingConfig> {
    val servers = readMcpServers() ?: return emptyList()

    servers[productSpecificServerKey()]?.let { serverConfig ->
      return listOf(serverConfig)
    }

    val legacyServers = LEGACY_SERVER_KEYS.mapNotNull { key -> servers[key] }
    if (legacyServers.isNotEmpty()) {
      return legacyServers
    }

    return servers.values.filter { serverConfig ->
      isLoopbackPromotionFallback(serverConfig, expectedPort)
    }
  }

  private fun isLoopbackPromotionFallback(serverConfig: ExistingConfig, expectedPort: Int): Boolean {
    serverConfig.url?.let { url ->
      val parsed = parseServerUrl(url) ?: return false
      return parsed.path in STREAM_PATHS && isPromotionLoopbackHost(parsed.host) && hasSimilarPort(parsed.port, expectedPort)
    }

    if (serverConfig.command?.contains("java") == true &&
        serverConfig.env?.containsKey(::IJ_MCP_SERVER_PORT.name) == true &&
        serverConfig.args?.contains(::main.javaMethod!!.declaringClass.name) == true) {
      val configuredPort = serverConfig.env[::IJ_MCP_SERVER_PORT.name]?.toIntOrNull() ?: return false
      return hasSimilarPort(configuredPort, expectedPort)
    }

    return false
  }

  private fun expectedPromotionPort(): Int {
    getForcedMcpServerPortOrNull()?.let { return it }
    return runCatching { McpServerService.getInstance().port }
      .getOrElse { McpServerSettings.getInstance().mcpServerPort }
  }

  private fun hasSimilarPort(port: Int, expectedPort: Int): Boolean = abs(port - expectedPort) <= PROMOTION_PORT_TOLERANCE

  private fun readExistingConfig(): JsonObject {
    return if (configPath.exists()) {
      runCatching { json.decodeFromStream<JsonObject>(configPath.inputStream()) }
        .getOrElse { buildJsonObject {} }
    }
    else buildJsonObject {}
  }

  /**
   * Default JSON layout: root contains `mcpServers` object.
   * Preserve non-server fields, then rewrite `mcpServers` with target + optional legacy.
   */
  protected open fun buildUpdatedConfig(existingConfig: JsonObject, serverEntry: ServerConfig): JsonObject {
    val existingServers = existingConfig[mcpServersKey()]?.jsonObject ?: buildJsonObject {}
    val targetKey = productSpecificServerKey()

    val updatedServers = buildJsonObject {
      existingServers.forEach { (key, value) ->
        if (key != targetKey && key !in LEGACY_SERVER_KEYS) put(key, value)
      }
      put(targetKey, json.encodeToJsonElement(serverEntry))
      if (writeLegacy() && LEGACY_KEY != targetKey) {
        put(LEGACY_KEY, json.encodeToJsonElement(serverEntry))
      }
    }

    return buildJsonObject {
      existingConfig.forEach { (key, value) -> if (key != mcpServersKey()) put(key, value) }
      put(mcpServersKey(), updatedServers)
    }
  }

  private fun writeConfigToFile(config: JsonObject) {
    configPath.createParentDirectories()
    val tmp = configPath.resolveSibling("${configPath.fileName}.tmp")
    tmp.outputStream().use { output -> json.encodeToStream(config, output) }
    try {
      Files.move(
        tmp,
        configPath,
        StandardCopyOption.REPLACE_EXISTING,
        StandardCopyOption.ATOMIC_MOVE
      )
    }
    catch (_: AtomicMoveNotSupportedException) {
      Files.move(tmp, configPath, StandardCopyOption.REPLACE_EXISTING)
    }
    catch (_: AccessDeniedException) {
      // on Windows, other AI agent frontends can open the config file. While they do it, we cannot move other file in place of it
      configPath.outputStream().use { output -> json.encodeToStream(config, output) }
    }
  }

  private val connectionAddressProvider: McpServerConnectionAddressProvider?
    get() = McpServerConnectionAddressProvider.getInstanceOrNull()

  private val defaultSseUrl: String
    get() = "http://localhost:${McpServerService.getInstance().port}/sse"

  private val defaultStreamUrl: String
    get() = "http://localhost:${McpServerService.getInstance().port}/stream"

  private fun matchesCurrentServerUrl(url: String): Boolean {
    val parsed = parseServerUrl(url) ?: return false
    return parsed.path in STREAM_PATHS && hostMatchesCurrent(parsed.host)
  }

  private fun hostMatchesCurrent(host: String): Boolean {
    val normalized = host.normalizeHostForComparison()
    val currentHost = connectionAddressProvider?.currentHost?.normalizeHostForComparison() ?: "localhost"
    return normalized == currentHost ||
           normalized == "localhost" ||
           normalized == "127.0.0.1"
  }

  private fun isPromotionLoopbackHost(host: String): Boolean {
    return when (host.normalizeHostForComparison()) {
      "localhost", "127.0.0.1" -> true
      else -> false
    }
  }

  private fun parseServerUrl(url: String): ParsedServerUrl? {
    val uri = runCatching { URI(url) }.getOrNull() ?: return null
    val host = uri.host ?: return null
    val path = uri.path ?: return null
    val port = if (uri.port == -1) 80 else uri.port
    return ParsedServerUrl(host, port, path)
  }

  private fun String.normalizeHostForComparison(): String =
    trim().removePrefix("[").removeSuffix("]").lowercase()

  private data class ParsedServerUrl(val host: String, val port: Int, val path: String)

  companion object {
    enum class TransportType {
      STDIO,
      SSE,
      STREAMABLE_HTTP
    }

    private val STREAM_PATHS: Set<String> = setOf("/sse", "/stream")
    private const val PROMOTION_PORT_TOLERANCE: Int = 5000

    @Volatile
    private var writeLegacyOverride: Boolean? = null

    @TestOnly
    fun overrideWriteLegacyForTests(value: Boolean?) {
      writeLegacyOverride = value
    }

    fun writeLegacy(): Boolean =
      writeLegacyOverride ?: Registry.`is`("mcp.server.write.legacy.key", false)

    const val LEGACY_KEY: String = "jetbrains"
    val LEGACY_SERVER_KEYS: Set<String> = setOf(LEGACY_KEY)

    private val PRODUCT_SPECIFIC_SERVER_KEY: String by lazy { computeProductSpecificServerKey() }

    @Volatile
    private var productSpecificServerKeyOverride: String? = null

    val json: Json by lazy {
      Json {
        allowComments = true
        allowTrailingComma = true
        prettyPrint = true
        prettyPrintIndent = "  "
        classDiscriminatorMode = ClassDiscriminatorMode.NONE
        ignoreUnknownKeys = true
      }
    }

    fun productSpecificServerKey(): String = productSpecificServerKeyOverride ?: PRODUCT_SPECIFIC_SERVER_KEY

    @TestOnly
    fun overrideProductSpecificServerKeyForTests(value: String?) {
      productSpecificServerKeyOverride = value
    }

    private fun computeProductSpecificServerKey(): String {
      val namesInfo = ApplicationNamesInfo.getInstance()

      return computeProductSpecificServerKey(
        productName = namesInfo.productName,
        editionName = namesInfo.editionName,
        runningFromSources = PluginManagerCore.isRunningFromSources(),
      )
    }

    @VisibleForTesting
    internal fun computeProductSpecificServerKey(
      productName: String,
      editionName: String?,
      runningFromSources: Boolean = false,
    ): String {
      val sanitizedProductName = sanitizeSegment(productName).ifBlank { LEGACY_KEY }

      val sanitizedEdition = editionName
        ?.let(::sanitizeSegment)
        ?.removeSuffix("edition")
        ?.takeUnless { it.isBlank() }
        ?.takeUnless { sanitizedProductName.endsWith(it) }
        .orEmpty()

      return buildString {
        append(sanitizedProductName)
        if (sanitizedEdition.isNotEmpty()) append(sanitizedEdition)
        if (runningFromSources) append("dev")
      }
    }

    private fun sanitizeSegment(segment: String): String =
      segment.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]+"), "")

    fun CoroutineScope.getSemVerOfVscodeFork(exe: String): Deferred<SemVer?> {
      return async(start = CoroutineStart.LAZY, context = Dispatchers.IO) {
        val localEelApi = LocalEelDescriptor.toEelApi()
        val versionStdout = try {
          localEelApi.exec.spawnProcess(exe, "-v").eelIt().stdout.lines().first().trim()
        }
        catch (_: ExecuteProcessException) {
          return@async null
        }
        SemVer.parseFromText(versionStdout)
      }
    }
  }

  @JsonIgnoreUnknownKeys
  @Serializable
  private data class McpServers(
    @JsonNames("servers", "mcpServers")
    val mcpServers: Map<String, ExistingConfig>,
  )
}
