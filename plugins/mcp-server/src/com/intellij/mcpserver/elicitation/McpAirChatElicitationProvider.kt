// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.mcpserver.elicitation

import com.intellij.concurrency.currentThreadContext
import com.intellij.mcpserver.McpLaunchOrigin
import com.intellij.mcpserver.McpToolDescriptor
import com.intellij.mcpserver.elicitation.ElicitationMessagePart.FontStyle.BOLD
import com.intellij.mcpserver.launchOrigin
import com.intellij.mcpserver.mcpCallInfoOrNull
import com.intellij.mcpserver.mcpDispatchedToolOrNull
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.serialization.DeserializationStrategy

/**
 * Sends the elicitation of a call from the Air chat to the agent, with a Markdown message.
 *
 * The agent forwards it to Air, and the Air card renders Markdown. The provider ignores the elicitation kind, because
 * an agent of the Air chat calls both the global server (the CLI kind) and the private Air gateway (the IDE kind).
 *
 * The agent names only the router tool `execute_tool` for a tool that the router dispatches. So the message of such a
 * call starts with the title of the dispatched tool in bold, see [mcpDispatchedToolOrNull].
 */
class McpAirChatElicitationProvider : McpTransportElicitationProvider() {
  override val renderer: ElicitationFormRenderer get() = MarkdownElicitationFormRenderer

  override fun isApplicable(kind: McpElicitationKind): Boolean =
    currentThreadContext().mcpCallInfoOrNull?.headers.launchOrigin == McpLaunchOrigin.AIR_CHAT

  override suspend fun <T> requestElicitation(form: ElicitationForm, deserializer: DeserializationStrategy<T>): ElicitationResult<T>? {
    val tool = currentCoroutineContext().mcpDispatchedToolOrNull ?: return super.requestElicitation(form, deserializer)
    return super.requestElicitation(form.withToolHeading(tool), deserializer)
  }
}

/** Returns this form with a message that starts with the title of [tool] in bold, or with its name when it has no title. */
internal fun ElicitationForm.withToolHeading(tool: McpToolDescriptor): ElicitationForm {
  val heading = listOf(
    ElicitationMessagePart.Styled(tool.title ?: tool.name, setOf(BOLD)),
    ElicitationMessagePart.Text("\n\n"),
  )
  return copy(messageParts = heading + messageParts)
}
