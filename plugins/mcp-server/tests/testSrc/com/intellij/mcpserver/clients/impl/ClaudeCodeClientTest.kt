package com.intellij.mcpserver.clients.impl

import com.intellij.mcpserver.McpLaunchOrigin
import com.intellij.mcpserver.clients.McpClient
import com.intellij.mcpserver.clients.McpClientInfo
import com.intellij.mcpserver.clients.configs.ClaudeCodeNetworkConfig
import com.intellij.mcpserver.impl.McpServerService
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.nio.file.Path
import kotlin.io.path.writeText

@TestApplication
class ClaudeCodeClientTest : VscodeForkMcpClientTest() {
  override fun createClient(scope: McpClientInfo.McpClientScope, configPath: Path): McpClient =
    ClaudeCodeClient(scope, configPath)

  override fun getTestOverrideKey(): String = "claudecodetest"

  override fun getMcpServersKey(): String = "mcpServers"

  @Test
  fun `configure writes project scoped config to mcp file`() {
    val configPath = tempDir.resolve(".mcp.json")
    configPath.writeText("""{"mcpServers": {}}""")

    McpClient.overrideProductSpecificServerKeyForTests(getTestOverrideKey())

    val client = createClient(McpClientInfo.McpClientScope.McpClientProjectScope(tempDir.toString()), configPath)
    runBlocking(Dispatchers.Default) {
      client.configure(getStreamableHttpConfigOrThrow(client))
    }

    val servers = readServers(client, configPath)
    val config = servers[getTestOverrideKey()]
    requireNotNull(config)
    assertThat(config.url).isEqualTo("http://localhost:7777/stream")
    assertThat(config.type).isEqualTo("http")
  }

  @Test
  fun `network configs send the launch origin from the agent environment`() {
    val client = createClient(McpClientInfo.McpClientScope.McpClientGlobalScope, tempDir.resolve(".claude.json"))
    val expected =
      mapOf(McpLaunchOrigin.NAME to $$"${IJ_MCP_LAUNCH_ORIGIN:-}", McpServerService.getInstance().getGlobalAuthToken())
    runBlocking(Dispatchers.Default) {
      assertThat((client.getStreamableHttpConfig() as ClaudeCodeNetworkConfig).headers).isEqualTo(expected)
      assertThat((client.getSSEConfig() as ClaudeCodeNetworkConfig).headers).isEqualTo(expected)
    }
  }

  @Test
  fun `an entry without the launch origin header misses the scope headers, but its port and token are up to date`() {
    val client = globalClient()
    writeHttpEntry(client.buildScopeHeaders() - McpLaunchOrigin.NAME)

    assertThat(client.missesScopeHeaders(expectedPort = 7777)).isTrue()
    assertThat(client.isConfigUpToDate(expectedPort = 7777)).isTrue()
  }

  @Test
  fun `an entry with every scope header has them, also with a value that the user changed`() {
    val client = globalClient()
    writeHttpEntry(client.buildScopeHeaders())
    assertThat(client.missesScopeHeaders(expectedPort = 7777)).isFalse()

    writeHttpEntry(client.buildScopeHeaders() + (McpLaunchOrigin.NAME to "custom"))
    assertThat(client.missesScopeHeaders(expectedPort = 7777)).isFalse()
  }

  @Test
  fun `an entry of another port does not miss the scope headers, because it is not up to date at all`() {
    val client = globalClient()
    writeHttpEntry(client.buildScopeHeaders() - McpLaunchOrigin.NAME, port = 7778)

    assertThat(client.missesScopeHeaders(expectedPort = 7777)).isFalse()
    assertThat(client.isConfigUpToDate(expectedPort = 7777)).isFalse()
  }

  @Test
  fun `a configured entry has the scope headers`() {
    val client = globalClient()
    runBlocking(Dispatchers.Default) {
      client.configure(getStreamableHttpConfigOrThrow(client))
    }

    assertThat(client.missesScopeHeaders(expectedPort = 7777)).isFalse()
  }

  private fun globalClient(): ClaudeCodeClient {
    McpClient.overrideProductSpecificServerKeyForTests(getTestOverrideKey())
    return ClaudeCodeClient(McpClientInfo.McpClientScope.McpClientGlobalScope, tempDir.resolve(".claude.json"))
  }

  private fun writeHttpEntry(headers: Map<String, String>, port: Int = 7777) {
    val entry = buildJsonObject {
      put("type", "http")
      put("url", "http://localhost:$port/stream")
      put("headers", JsonObject(headers.mapValues { JsonPrimitive(it.value) }))
    }
    val config = buildJsonObject { put("mcpServers", buildJsonObject { put(getTestOverrideKey(), entry) }) }
    tempDir.resolve(".claude.json").writeText(config.toString())
  }
}
