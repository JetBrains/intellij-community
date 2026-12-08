// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("TestFunctionName", "FunctionName")

package com.intellij.mcpserver.toolsets

import com.intellij.mcpserver.McpRouterResultRenderer
import com.intellij.mcpserver.McpSessionInvocationMode
import com.intellij.mcpserver.McpToolDescriptor
import com.intellij.mcpserver.McpToolset
import com.intellij.mcpserver.McpToolsetTestBase
import com.intellij.mcpserver.annotations.McpCliArg
import com.intellij.mcpserver.annotations.McpDescription
import com.intellij.mcpserver.annotations.McpTool
import com.intellij.mcpserver.annotations.McpToolApi
import com.intellij.mcpserver.annotations.McpToolApiVersion
import com.intellij.mcpserver.impl.util.asTools
import com.intellij.mcpserver.impl.util.resolveToolApiVersion
import com.intellij.mcpserver.settings.McpToolFilterSettings
import com.intellij.mcpserver.toolsets.general.ExecuteToolV2
import com.intellij.mcpserver.toolsets.general.UniversalToolset
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * One `execute_tool` serves two command contracts. A V1 tool must see exactly the parsing and the output it had before V2 existed.
 */
class UniversalToolsetApiVersionTest : McpToolsetTestBase() {
  private var oldInvocationMode = McpSessionInvocationMode.DIRECT

  @BeforeEach
  fun setUpInvocationMode() {
    val settings = McpToolFilterSettings.getInstance()
    oldInvocationMode = settings.invocationMode
    settings.invocationMode = McpSessionInvocationMode.VIA_ROUTER
  }

  @AfterEach
  fun restoreInvocationMode() {
    McpToolFilterSettings.getInstance().invocationMode = oldInvocationMode
  }

  private suspend fun route(command: String, check: (CallToolResult) -> Unit) {
    testMcpTool(UniversalToolset::execute_tool.name, buildJsonObject { put("command", JsonPrimitive(command)) }, check)
  }

  private fun CallToolResult.text(): String = textContent.text.orEmpty()

  @Test
  fun v1_returns_json_for_a_location_result() = runBlocking<Unit> {
    withRegisteredTestTools(::v1_locate) {
      route("v1_locate --q Foo") { result ->
        assertThat(result.isError).isFalse()
        assertThat(result.text()).startsWith("{").contains("\"filePath\":\"src/Foo.kt\"")
      }
    }
  }

  @Test
  fun v1_refuses_a_positional_value_as_before() = runBlocking<Unit> {
    withRegisteredTestTools(::v1_locate) {
      route("v1_locate Foo") { result ->
        assertThat(result.isError).isTrue()
        assertThat(result.text()).contains("Invalid argument format: 'Foo'")
      }
    }
  }

  @Test
  fun v1_keeps_the_last_value_of_a_repeated_scalar() = runBlocking<Unit> {
    withRegisteredTestTools(::v1_locate) {
      route("v1_locate --q Foo --q Bar") { result ->
        assertThat(result.isError).isFalse()
        assertThat(result.text()).contains("Bar").doesNotContain("Foo")
      }
    }
  }

  @Test
  fun v1_reads_a_non_boolean_word_as_false() = runBlocking<Unit> {
    withRegisteredTestTools(::v1_locate) {
      route("v1_locate --q Foo --exact yes") { result ->
        assertThat(result.isError).isFalse()
        assertThat(result.text()).contains("exact=false")
      }
    }
  }

  @Test
  fun v1_does_not_answer_describe() = runBlocking<Unit> {
    withRegisteredTestTools(::v1_locate) {
      route("v1_locate --describe") { result ->
        assertThat(result.isError).isTrue()
        assertThat(result.text()).contains("Parameter 'describe' requires a value")
      }
    }
  }

  @Test
  fun v2_takes_a_positional_value_and_a_short_flag() = runBlocking<Unit> {
    withRegisteredTestTools(::v2_locate) {
      route("v2_locate Foo") { result ->
        assertThat(result.isError).isFalse()
        assertThat(result.text()).contains("\"filePath\":\"src/Foo.kt\"")
      }
      route("v2_locate -e Foo") { result ->
        assertThat(result.text()).contains("\"filePath\":\"src/Foo.kt\"")
      }
    }
  }

  @Test
  fun v2_returns_json_without_a_renderer_and_takes_the_format_flag() = runBlocking<Unit> {
    withRegisteredTestTools(::v2_locate) {
      for (command in listOf("v2_locate --q Foo", "v2_locate --q Foo --format json", "v2_locate --q Foo --format text")) {
        route(command) { result ->
          assertThat(result.isError).isFalse()
          assertThat(result.text()).startsWith("{").contains("\"startLine\":3")
        }
      }
      route("v2_locate --q Foo --format xml") { result ->
        assertThat(result.isError).isTrue()
        assertThat(result.text()).contains("Unknown --format value 'xml'")
      }
    }
  }

  @Test
  fun v2_returns_the_text_of_the_toolset_renderer_and_json_on_request() {
    val tool = RenderingToolset().asTools().single()
    assertThat(tool.apiVersion).isEqualTo(McpToolApiVersion.V2)
    assertThat(ExecuteToolV2.render(tool, null, "{}")).isEqualTo("rendered rendered_locate {}")
    assertThat(ExecuteToolV2.render(tool, "text", "{}")).isEqualTo("rendered rendered_locate {}")
    assertThat(ExecuteToolV2.render(tool, "json", "{}")).isEqualTo("{}")
    assertThat(ExecuteToolV2.render(tool, null, "keep")).isEqualTo("keep")
    assertThat(ExecuteToolV2.describeTool(tool)).contains("--format json returns JSON")
  }

  @Test
  fun v2_fills_the_list_from_a_repeated_flag() = runBlocking<Unit> {
    withRegisteredTestTools(::v2_locate) {
      route("v2_locate --q Foo --q Bar") { result ->
        assertThat(result.isError).isFalse()
        assertThat(result.text()).contains("src/Foo.kt", "src/Bar.kt")
      }
    }
  }

  @Test
  fun v2_refuses_an_unknown_flag_with_the_synopsis() = runBlocking<Unit> {
    withRegisteredTestTools(::v2_locate) {
      route("v2_locate --q Foo --colour red") { result ->
        assertThat(result.isError).isTrue()
        assertThat(result.text()).contains("unknown parameter(s): colour").contains("Synopsis: v2_locate")
      }
    }
  }

  @Test
  fun v2_answers_describe() = runBlocking<Unit> {
    withRegisteredTestTools(::v2_locate) {
      route("v2_locate --describe") { result ->
        assertThat(result.isError).isFalse()
        assertThat(result.text()).contains("Synopsis: v2_locate <q>...").contains("Output: JSON").contains("--q, -e")
      }
    }
  }

  @Test
  fun unknown_tool_suggests_v1_and_v2_tools() = runBlocking<Unit> {
    withRegisteredTestTools(::v1_locate, ::v2_locate) {
      route("v2_locates") { result ->
        assertThat(result.isError).isTrue()
        assertThat(result.text()).contains("Tool 'v2_locates' not found. Did you mean:").contains("v1_locate").contains("v2_locate")
      }
    }
  }

  @Test
  fun version_comes_from_the_function_then_the_class() {
    assertThat(resolveToolApiVersion(::v1_locate, null)).isEqualTo(McpToolApiVersion.V1)
    assertThat(resolveToolApiVersion(::v2_locate, null)).isEqualTo(McpToolApiVersion.V2)
    assertThat(resolveToolApiVersion(V2Toolset::inherited, V2Toolset())).isEqualTo(McpToolApiVersion.V2)
    assertThat(resolveToolApiVersion(V2Toolset::pinnedToV1, V2Toolset())).isEqualTo(McpToolApiVersion.V1)
  }
}

@Serializable
internal data class TestItem(val filePath: String, val startLine: Int? = null, val startColumn: Int? = null, val lineText: String? = null)

@Serializable
internal data class TestResult(val items: List<TestItem> = emptyList(), val note: String? = null)

internal fun itemFor(name: String) = TestItem(filePath = "src/$name.kt", startLine = 3, startColumn = 5, lineText = "class $name")

@McpTool
internal fun v1_locate(q: String, exact: Boolean = false): TestResult =
  TestResult(listOf(itemFor(q)), note = "exact=$exact")

@McpTool
@McpToolApi(McpToolApiVersion.V2)
internal fun v2_locate(
  @McpCliArg(positional = 0, short = "e", repeatsInto = "queries") @McpDescription("Name") q: String? = null,
  @McpDescription("Several names") queries: List<String>? = null,
): TestResult = TestResult((queries ?: listOfNotNull(q)).map(::itemFor))

@McpToolApi(McpToolApiVersion.V2)
internal class RenderingToolset : McpToolset, McpRouterResultRenderer {
  @McpTool
  fun rendered_locate(): String = ""

  override fun renderRouterResult(tool: McpToolDescriptor, jsonResult: String): String? =
    if (jsonResult == "keep") null else "rendered ${tool.name} $jsonResult"
}

@McpToolApi(McpToolApiVersion.V2)
internal class V2Toolset {
  @McpTool
  fun inherited(): String = ""

  @McpTool
  @McpToolApi(McpToolApiVersion.V1)
  fun pinnedToV1(): String = ""
}
