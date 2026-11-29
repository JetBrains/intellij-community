// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.mcpserver.elicitation

import com.intellij.lang.Language
import com.intellij.mcpserver.elicitation.McpElicitationChoice.Option
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.serializer
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

/** [asChoice] shows a form as one choice between buttons, or gives `null` for a form that the choice cannot show. */
@TestApplication
class McpElicitationChoiceTest {
  @Serializable
  data class Confirm(val confirm: Boolean = false)

  @Test
  fun `a form with no field gives Allow and Deny`() {
    val choice = checkNotNull(buildElicitationForm { message { text("Run the script?\n"); code("println(1)", Language.ANY) } }.asChoice())

    assertThat(choice.message).isEqualTo("Run the script?\nprintln(1)")
    assertThat(choice.options).containsExactly(Option("allow", "Allow"), Option("deny", "Deny"))
    assertThat(choice.result("allow", serializer<JsonObject>())).isEqualTo(ElicitationResult.Accept(JsonObject(emptyMap())))
    assertThat(choice.result("deny", serializer<JsonObject>())).isEqualTo(ElicitationResult.Decline)
  }

  @Test
  fun `a form with one single-select field gives one option for each value`() {
    val choice = checkNotNull(buildElicitationForm {
      message { text("Open the site?") }
      singleSelect("decision") {
        required = true
        option("ALLOW_ONCE", "Allow once")
        option("DENY")
      }
    }.asChoice())

    assertThat(choice.options).containsExactly(Option("ALLOW_ONCE", "Allow once"), Option("DENY", "DENY"))
    assertThat(choice.result("DENY", serializer<JsonObject>()))
      .isEqualTo(ElicitationResult.Accept(JsonObject(mapOf("decision" to JsonPrimitive("DENY")))))
  }

  @Test
  fun `a form with one boolean field gives its title for true, and Deny`() {
    val form = buildElicitationForm {
      message { text("Download the driver?") }
      booleanField("confirm") { title = "Download" }
    }
    val choice = checkNotNull(form.asChoice())

    assertThat(choice.options).containsExactly(Option("allow", "Download"), Option("deny", "Deny"))
    assertThat(choice.result("allow", serializer<Confirm>())).isEqualTo(ElicitationResult.Accept(Confirm(confirm = true)))
    assertThat(choice.result("deny", serializer<Confirm>())).isEqualTo(ElicitationResult.Decline)
  }

  @Test
  fun `a boolean field with no title gives Allow`() {
    val choice = checkNotNull(buildElicitationForm { message { text("Go on?") }; booleanField("confirm") }.asChoice())

    assertThat(choice.options.map { it.label }).containsExactly("Allow", "Deny")
  }

  @Test
  fun `no option declines the form, and an unknown option fails`() {
    val choice = checkNotNull(buildElicitationForm { message { text("Go on?") } }.asChoice())

    assertThat(choice.result(null, serializer<JsonObject>())).isEqualTo(ElicitationResult.Decline)
    assertThatThrownBy { choice.result("maybe", serializer<JsonObject>()) }.isInstanceOf(IllegalArgumentException::class.java)
  }

  @Test
  fun `a form that the choice cannot show gives null`() {
    assertThat(buildElicitationForm { message { text("Name?") }; stringField("name") }.asChoice()).isNull()
    assertThat(buildElicitationForm { message { text("Count?") }; integerField("count") }.asChoice()).isNull()
    assertThat(buildElicitationForm { message { text("Ratio?") }; numberField("ratio") }.asChoice()).isNull()
    assertThat(buildElicitationForm { message { text("Tags?") }; multiSelect("tags") { option("a") } }.asChoice()).isNull()
    assertThat(buildElicitationForm { message { text("Both?") }; booleanField("a"); booleanField("b") }.asChoice()).isNull()
  }

  @Test
  fun `an HTML option label gives null`() {
    assertThat(buildElicitationForm {
      message { text("Open the site?") }
      singleSelect("decision") {
        option("ALLOW", "Allow")
        option("DENY", "  <HTML><b>Deny</b>")
      }
    }.asChoice()).isNull()
    assertThat(buildElicitationForm { message { text("Go on?") }; booleanField("confirm") { title = "<html>Go" } }.asChoice()).isNull()
    assertThat(buildElicitationForm { message { text("Go on?") }; booleanField("confirm") { title = "Go <html>" } }.asChoice()).isNotNull()
  }

  @Test
  fun `a long message gives null`() {
    assertThat(buildElicitationForm { message { text("x".repeat(MAX_CHOICE_MESSAGE_LENGTH)) } }.asChoice()).isNotNull()
    assertThat(buildElicitationForm { message { text("x".repeat(MAX_CHOICE_MESSAGE_LENGTH + 1)) } }.asChoice()).isNull()

    val lines = List(MAX_CHOICE_MESSAGE_LINES) { "line $it" }
    assertThat(buildElicitationForm { message { text(lines.joinToString("\n")) } }.asChoice()).isNotNull()
    assertThat(buildElicitationForm { message { text((lines + "one more").joinToString("\n")) } }.asChoice()).isNull()
  }
}
