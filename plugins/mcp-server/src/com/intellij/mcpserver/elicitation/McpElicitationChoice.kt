// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.mcpserver.elicitation

import com.intellij.mcpserver.McpServerBundle
import com.intellij.openapi.util.NlsSafe
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.Nls

/**
 * An [ElicitationForm] as one choice between [options], for a caller that shows a question with buttons, not a form.
 * Build it with [asChoice].
 */
@ApiStatus.Internal
class McpElicitationChoice internal constructor(
  /** The message of the form as plain text. */
  val message: @NlsSafe String,
  val options: List<Option>,
  /** The content that each option id accepts. A `null` content declines the form. */
  private val contents: Map<String, JsonObject?>,
) {
  /** One answer of the choice. [id] is stable for the form, and [label] is the text of its button. */
  data class Option(val id: @NlsSafe String, val label: @Nls String)

  /**
   * Returns the result of the form for the option with [optionId]. A `null` [optionId] declines the form. An option id
   * that the choice does not list throws [IllegalArgumentException].
   */
  fun <T> result(optionId: String?, deserializer: DeserializationStrategy<T>): ElicitationResult<T> {
    if (optionId == null) {
      return ElicitationResult.Decline
    }
    require(optionId in contents) { "The choice has no option '$optionId'" }
    val content = contents[optionId] ?: return ElicitationResult.Decline
    return ElicitationResult.Accept(mcpElicitationJson.decodeFromJsonElement(deserializer, content))
  }
}

/**
 * Returns this form as a choice, or `null` when the choice cannot show the form:
 * - A form with no field gives Allow and Deny.
 * - A form with one single-select field gives one option for each value.
 * - A form with one boolean field gives the title of the field (Allow when it has no title) for `true`, and Deny.
 *
 * Deny declines the form. Any other form gives `null`: a string or a number field, a multi-select field, or more than one
 * field. A message longer than [MAX_CHOICE_MESSAGE_LENGTH] characters or [MAX_CHOICE_MESSAGE_LINES] lines also gives `null`.
 * An option label that starts with `<html>` also gives `null`, because Swing shows such a label as HTML.
 */
@ApiStatus.Internal
fun ElicitationForm.asChoice(): McpElicitationChoice? {
  val message = TextElicitationFormRenderer.render(messageParts)
  if (message.length > MAX_CHOICE_MESSAGE_LENGTH || message.lineSequence().count() > MAX_CHOICE_MESSAGE_LINES) {
    return null
  }
  val field = when (fields.size) {
    0 -> return allowOrDeny(message, McpServerBundle.message("elicitation.choice.allow"), JsonObject(emptyMap()))
    1 -> fields.single()
    else -> return null
  }
  val choice = when (field) {
    is SingleSelectField -> McpElicitationChoice(
      message = message,
      options = field.options.map { McpElicitationChoice.Option(it.value, it.title ?: it.value) },
      contents = field.options.associate { it.value to JsonObject(mapOf(field.name to JsonPrimitive(it.value))) },
    )
    is BooleanField -> allowOrDeny(
      message = message,
      allowLabel = field.title ?: McpServerBundle.message("elicitation.choice.allow"),
      allowContent = JsonObject(mapOf(field.name to JsonPrimitive(true))),
    )
    is StringField, is IntegerField, is NumberField, is MultiSelectField -> return null
  }
  return choice.takeIf { it.options.none { option -> option.label.trimStart().startsWith("<html>", ignoreCase = true) } }
}

private fun allowOrDeny(message: String, allowLabel: @Nls String, allowContent: JsonObject): McpElicitationChoice =
  McpElicitationChoice(
    message = message,
    options = listOf(
      McpElicitationChoice.Option(ALLOW_OPTION_ID, allowLabel),
      McpElicitationChoice.Option(DENY_OPTION_ID, McpServerBundle.message("elicitation.choice.deny")),
    ),
    contents = mapOf(ALLOW_OPTION_ID to allowContent, DENY_OPTION_ID to null),
  )

private const val ALLOW_OPTION_ID = "allow"
private const val DENY_OPTION_ID = "deny"

/** The longest message, in characters, that [asChoice] accepts. */
internal const val MAX_CHOICE_MESSAGE_LENGTH: Int = 2000

/** The most lines of a message that [asChoice] accepts. */
internal const val MAX_CHOICE_MESSAGE_LINES: Int = 30
