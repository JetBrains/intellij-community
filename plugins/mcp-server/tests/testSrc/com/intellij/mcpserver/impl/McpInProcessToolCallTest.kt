// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.mcpserver.impl

import com.intellij.mcpserver.ClientInfo
import com.intellij.mcpserver.GeneralMcpToolsetTestBase
import com.intellij.mcpserver.McpSessionInvocationMode
import com.intellij.mcpserver.McpToolCallResult
import com.intellij.mcpserver.McpToolCallResultContent
import com.intellij.mcpserver.McpToolFilter
import com.intellij.mcpserver.annotations.McpDescription
import com.intellij.mcpserver.annotations.McpTool
import com.intellij.mcpserver.elicitation.ElicitationForm
import com.intellij.mcpserver.elicitation.ElicitationResult
import com.intellij.mcpserver.elicitation.McpElicitationKind
import com.intellij.mcpserver.elicitation.McpElicitationProvider
import com.intellij.mcpserver.elicitation.TextElicitationFormRenderer
import com.intellij.mcpserver.elicitation.buildElicitationForm
import com.intellij.mcpserver.elicitation.elicitationProvider
import com.intellij.mcpserver.mcpDispatchedToolOrNull
import com.intellij.mcpserver.setRouterControls
import com.intellij.mcpserver.testFramework.withRegisteredTestTools
import com.intellij.mcpserver.toolsets.general.UniversalToolset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.serializer
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** [McpServerService.callTool] runs a tool of a session in this process, with no server and no MCP session. */
class McpInProcessToolCallTest : GeneralMcpToolsetTestBase() {
  private var routerControls: AutoCloseable? = null

  @BeforeEach
  fun enableRouter() {
    routerControls = setRouterControls(true)
  }

  @AfterEach
  fun restoreRouter() {
    routerControls?.close()
  }

  @Test
  fun the_router_reaches_a_tool_of_the_allow_list(): Unit = runBlocking(Dispatchers.Default) {
    val result = call(UniversalToolset::execute_tool.name, command("reformat_file --files '[\"src/Main.java\"]'"))

    assertThat(result.isError).isFalse()
    assertThat(result.text()).isEqualTo("ok")
  }

  @Test
  fun the_router_reaches_no_tool_outside_the_allow_list(): Unit = runBlocking(Dispatchers.Default) {
    val result = call(UniversalToolset::execute_tool.name, command("search_file --q Main.java"))

    assertThat(result.isError).isTrue()
    assertThat(result.text()).contains("Tool 'search_file' not found")
  }

  @Test
  fun a_tool_that_the_session_does_not_list_gives_an_error_result(): Unit = runBlocking(Dispatchers.Default) {
    val result = call("search_file", buildJsonObject { put("q", JsonPrimitive("Main.java")) })

    assertThat(result.isError).isTrue()
    assertThat(result.text()).isEqualTo("Tool 'search_file' not found")
  }

  /** A routed tool runs only through the router, as in a session, which does not list it. */
  @Test
  fun a_routed_tool_does_not_run_by_its_own_name(): Unit = runBlocking(Dispatchers.Default) {
    val result = call("reformat_file", buildJsonObject { put("files", JsonArray(listOf(JsonPrimitive("src/Main.java")))) })

    assertThat(result.isError).isTrue()
    assertThat(result.text()).isEqualTo("Tool 'reformat_file' not found")
  }

  /** A caller with no provider asks no user, so an elicitation of its tool fails the call with a clear text. */
  @Test
  fun an_elicitation_of_an_in_process_call_fails_the_call(): Unit = runBlocking(Dispatchers.Default) {
    withRegisteredTestTools(this@McpInProcessToolCallTest::asks_the_user) {
      val result = callDirect("asks_the_user", elicitationProvider = null)

      assertThat(result.isError).isTrue()
      assertThat(result.text()).contains("asks no user")
    }
  }

  /** The provider of the caller answers each elicitation of the call. */
  @Test
  fun the_provider_of_the_caller_answers_an_elicitation(): Unit = runBlocking(Dispatchers.Default) {
    val provider = DecliningProvider()
    withRegisteredTestTools(this@McpInProcessToolCallTest::asks_the_user) {
      val result = callDirect("asks_the_user", provider)

      assertThat(result.isError).isFalse()
      assertThat(result.text()).isEqualTo("declined")
      assertThat(provider.messages).containsExactly("Go on?")
    }
  }

  /** A routed tool sees itself as the dispatched tool, and the provider of the caller answers its elicitation too. */
  @Test
  fun a_routed_tool_sees_itself_as_the_dispatched_tool(): Unit = runBlocking(Dispatchers.Default) {
    val provider = DecliningProvider()
    withRegisteredTestTools(this@McpInProcessToolCallTest::names_the_dispatched_tool) {
      val options = McpServerService.McpSessionOptions(
        commandExecutionMode = McpServerService.AskCommandExecutionMode.DONT_ASK,
        toolFilter = McpToolFilter.AllowList(setOf("names_the_dispatched_tool")),
        localAgentId = null,
        invocationMode = McpSessionInvocationMode.VIA_ROUTER,
      )
      val result = McpServerService.getInstanceAsync().callTool(
        options,
        checkNotNull(project.basePath),
        CALLER,
        UniversalToolset::execute_tool.name,
        command("names_the_dispatched_tool"),
        provider,
      )

      assertThat(result.isError).isFalse()
      assertThat(result.text()).isEqualTo("Names the dispatched tool: declined")
      assertThat(provider.messages).containsExactly("Go on?")
    }
  }

  /** The router keeps the image of a routed tool after its text, so an in-process caller gets the image data. */
  @Test
  fun the_router_keeps_the_image_of_a_routed_tool(): Unit = runBlocking(Dispatchers.Default) {
    withRegisteredTestTools(this@McpInProcessToolCallTest::shows_a_screenshot) {
      val result = callRouted("shows_a_screenshot")

      assertThat(result.isError).isFalse()
      assertThat(result.content).hasSize(2)
      assertThat((result.content[0] as McpToolCallResultContent.Text).text).isEqualTo("the screenshot")
      val image = result.content[1] as McpToolCallResultContent.Image
      assertThat(image.data).isEqualTo(IMAGE_DATA)
      assertThat(image.mimeType).isEqualTo("image/png")
    }
  }

  /** An answer of the router with an image and no text has no empty text block. */
  @Test
  fun the_router_adds_no_empty_text_to_an_image(): Unit = runBlocking(Dispatchers.Default) {
    withRegisteredTestTools(this@McpInProcessToolCallTest::shows_only_an_image) {
      val result = callRouted("shows_only_an_image")

      assertThat(result.isError).isFalse()
      assertThat(result.content.single()).isInstanceOf(McpToolCallResultContent.Image::class.java)
    }
  }

  /** A tool that the session calls directly is no dispatched tool. */
  @Test
  fun a_direct_tool_is_no_dispatched_tool(): Unit = runBlocking(Dispatchers.Default) {
    withRegisteredTestTools(this@McpInProcessToolCallTest::names_the_dispatched_tool) {
      val options = McpServerService.McpSessionOptions(
        commandExecutionMode = McpServerService.AskCommandExecutionMode.DONT_ASK,
        toolFilter = McpToolFilter.AllowList(setOf("names_the_dispatched_tool")),
        localAgentId = null,
        invocationMode = McpSessionInvocationMode.DIRECT,
      )
      val result = McpServerService.getInstanceAsync()
        .callTool(options, checkNotNull(project.basePath), CALLER, "names_the_dispatched_tool", JsonObject(emptyMap()), DecliningProvider())

      assertThat(result.text()).isEqualTo("none: declined")
    }
  }

  @McpTool(title = "Shows a screenshot")
  @McpDescription("Answers with a text and an image.")
  suspend fun shows_a_screenshot(): McpToolCallResult = McpToolCallResult(arrayOf(
    McpToolCallResultContent.Text("the screenshot"),
    McpToolCallResultContent.Image(IMAGE_DATA, "image/png"),
  ))

  @McpTool(title = "Shows only an image")
  @McpDescription("Answers with an image and no text.")
  suspend fun shows_only_an_image(): McpToolCallResult = McpToolCallResult(arrayOf(McpToolCallResultContent.Image(IMAGE_DATA, "image/png")))

  @McpTool(title = "Asks the user")
  @McpDescription("Asks the user one question.")
  suspend fun asks_the_user(): String = askGoOn()

  @McpTool(title = "Names the dispatched tool")
  @McpDescription("Names the tool that the router dispatches, and asks the user one question.")
  suspend fun names_the_dispatched_tool(): String {
    val dispatched = currentCoroutineContext().mcpDispatchedToolOrNull
    return "${dispatched?.title ?: "none"}: ${askGoOn()}"
  }

  private suspend fun askGoOn(): String {
    val provider = elicitationProvider() ?: return "no question asked"
    return when (provider.requestElicitation(buildElicitationForm { message { text("Go on?") } }, serializer<String>())) {
      is ElicitationResult.Accept -> "accepted"
      ElicitationResult.Decline -> "declined"
      ElicitationResult.Cancel -> "cancelled"
      null -> "no answer"
    }
  }

  private suspend fun callDirect(toolName: String, elicitationProvider: McpElicitationProvider?): McpToolCallResult {
    val options = McpServerService.McpSessionOptions(
      commandExecutionMode = McpServerService.AskCommandExecutionMode.DONT_ASK,
      toolFilter = McpToolFilter.AllowList(setOf(toolName)),
      localAgentId = null,
      invocationMode = McpSessionInvocationMode.DIRECT,
    )
    return McpServerService.getInstanceAsync()
      .callTool(options, checkNotNull(project.basePath), CALLER, toolName, JsonObject(emptyMap()), elicitationProvider)
  }

  private suspend fun callRouted(toolName: String): McpToolCallResult {
    val options = McpServerService.McpSessionOptions(
      commandExecutionMode = McpServerService.AskCommandExecutionMode.DONT_ASK,
      toolFilter = McpToolFilter.AllowList(setOf(toolName)),
      localAgentId = null,
      invocationMode = McpSessionInvocationMode.VIA_ROUTER,
    )
    return McpServerService.getInstanceAsync()
      .callTool(options, checkNotNull(project.basePath), CALLER, UniversalToolset::execute_tool.name, command(toolName))
  }

  private suspend fun call(toolName: String, arguments: JsonObject): McpToolCallResult {
    val options = McpServerService.McpSessionOptions(
      commandExecutionMode = McpServerService.AskCommandExecutionMode.DONT_ASK,
      toolFilter = McpToolFilter.AllowList(setOf("reformat_file")),
      localAgentId = null,
      invocationMode = McpSessionInvocationMode.VIA_ROUTER,
    )
    val projectPath = checkNotNull(project.basePath)
    return McpServerService.getInstanceAsync().callTool(options, projectPath, CALLER, toolName, arguments)
  }
}

private val CALLER = ClientInfo("test caller", "1.0")

/** The base64 of the bytes `PNG`. */
private const val IMAGE_DATA = "UE5H"

/** Declines each request and keeps its message as plain text. */
private class DecliningProvider : McpElicitationProvider {
  val messages: MutableList<String> = mutableListOf()

  override fun isApplicable(kind: McpElicitationKind): Boolean = false

  override suspend fun <T> requestElicitation(form: ElicitationForm, deserializer: DeserializationStrategy<T>): ElicitationResult<T> {
    messages += TextElicitationFormRenderer.render(form.messageParts)
    return ElicitationResult.Decline
  }
}

private fun command(command: String): JsonObject = buildJsonObject { put("command", JsonPrimitive(command)) }

private fun McpToolCallResult.text(): String = content.joinToString("") { (it as McpToolCallResultContent.Text).text }
