// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.mcpserver.impl.util

import com.intellij.mcpserver.McpExpectedError
import com.intellij.mcpserver.annotations.McpCliArg
import com.intellij.mcpserver.toolsets.general.ExecuteToolV2
import com.intellij.util.execution.ParametersListUtil
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.entry
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class McpCommandLineTest {

  /** Command shapes that clients send today. [tokenizeCommand] must read each one as `ParametersListUtil.parse` does. */
  private val parityCorpus = listOf(
    "get_solution_projects",
    "search_text --q Foo --limit 20",
    "search_text --q \"quoted value with spaces\"",
    "search_symbol --q Foo --paths '[\"API/**\",\"!**/Migrations/**\"]'",
    "search_file --q **/*.java --limit 10",
    "search_regex --q '\\bFoo\\b'",
    "search_regex --q ':\\\\s*\\\\bFoo\\\\b'",
    "create_new_file --pathInProject src/A.java --text \"hello world\"",
    "search_text --q a'b c'd",
    "search_text --q 'don\\'t'",
    """search_regex --q "a\\\\b"""",
    "search_text --q foo\\",
    """create_new_file --text "say \\"hi\\""""",
  )

  @Test
  fun tokenizes_every_currently_working_command_identically() {
    for (command in parityCorpus) {
      assertThat(tokenizeCommand(command))
        .describedAs("tokenization of: %s", command)
        .isEqualTo(ParametersListUtil.parse(command, false, true))
    }
  }

  @Test
  fun unquoted_backslash_is_kept_so_an_unquoted_regex_survives() {
    assertThat(tokenizeCommand("search_regex --q \\bFoo\\b"))
      .containsExactly("search_regex", "--q", "\\bFoo\\b")
  }

  @Test
  fun trailing_backslash_in_a_quoted_path_no_longer_swallows_the_rest() {
    assertThat(ParametersListUtil.parse("search_text --q 'C:\\dir\\' --limit 10", false, true))
      .describedAs("the old behaviour this test exists to fix")
      .containsExactly("search_text", "--q", "C:\\dir' --limit 10")

    assertThat(tokenizeCommand("search_text --q 'C:\\dir\\' --limit 10"))
      .containsExactly("search_text", "--q", "C:\\dir\\", "--limit", "10")
  }

  @Test
  fun unterminated_quote_is_an_error() {
    val error = assertThrows(McpExpectedError::class.java) {
      tokenizeCommand("search_text --q 'unclosed value")
    }
    assertThat(error.mcpErrorText).contains("Unterminated ' quote")
  }

  @Test
  fun escaped_whitespace_joins_one_token() {
    assertThat(tokenizeCommand("create_new_file --pathInProject src/My\\ File.java"))
      .containsExactly("create_new_file", "--pathInProject", "src/My File.java")
  }

  /** `q: String`, `paths: List<String>`, `limit: Int`, `include_external: Boolean`, with no CLI metadata. */
  private val searchSchema: JsonObject = buildJsonObject {
    put("q", buildJsonObject { put("type", JsonPrimitive("string")) })
    put("paths", buildJsonObject {
      put("type", JsonPrimitive("array"))
      put("items", buildJsonObject { put("type", JsonPrimitive("string")) })
    })
    put("limit", buildJsonObject { put("type", JsonPrimitive("integer")) })
    put("include_external", buildJsonObject { put("type", JsonPrimitive("boolean")) })
  }

  private fun parse(vararg args: String): JsonObject = parseCommandArgs(args.toList(), searchSchema)

  @Test
  fun flag_value_pairs_still_bind_as_before() {
    val parsed = parse("--q", "Foo", "--limit", "20", "--include_external", "true")
    assertThat(parsed["q"].toString()).isEqualTo("\"Foo\"")
    assertThat(parsed["limit"].toString()).isEqualTo("20")
    assertThat(parsed["include_external"].toString()).isEqualTo("true")
  }

  @Test
  fun equals_form_binds_when_the_left_side_names_a_parameter() {
    val parsed = parse("--q=Foo", "--limit=20")
    assertThat(parsed["q"].toString()).isEqualTo("\"Foo\"")
    assertThat(parsed["limit"].toString()).isEqualTo("20")
  }

  @Test
  fun a_repeated_array_flag_accumulates() {
    val parsed = parse("--paths", "a", "--paths", """["b","c"]""")
    assertThat(parsed["paths"].toString()).isEqualTo("""["a","b","c"]""")
  }

  @Test
  fun a_repeated_scalar_flag_is_an_error_instead_of_silently_taking_the_last() {
    val error = assertThrows(McpExpectedError::class.java) {
      parse("--q", "Foo", "--q", "Bar")
    }
    assertThat(error.mcpErrorText).contains("'q' was given 2 times but takes a single value")
  }

  @Test
  fun a_boolean_flag_alone_means_true() {
    assertThat(parse("--q", "Foo", "--include_external")["include_external"].toString()).isEqualTo("true")
  }

  @Test
  fun a_tool_without_positionals_still_rejects_a_bare_value() {
    val error = assertThrows(McpExpectedError::class.java) {
      parse("Foo")
    }
    assertThat(error.mcpErrorText).contains("Invalid argument format")
  }

  @Test
  fun a_describe_or_format_after_a_bare_double_dash_is_a_value() {
    val args = listOf("--", "--describe", "--format", "json")
    assertThat(ExecuteToolV2.wantsDescription(searchSchema, args)).isFalse()
    assertThat(ExecuteToolV2.extractFormat(searchSchema, args)).isEqualTo(args to null)
  }

  /** [searchSchema] with a `queries` array. */
  private val cliSchema: JsonObject = buildJsonObject {
    put("q", buildJsonObject { put("type", JsonPrimitive("string")) })
    put("queries", buildJsonObject {
      put("type", JsonPrimitive("array"))
      put("items", buildJsonObject { put("type", JsonPrimitive("string")) })
    })
    put("paths", buildJsonObject {
      put("type", JsonPrimitive("array"))
      put("items", buildJsonObject { put("type", JsonPrimitive("string")) })
    })
    put("limit", buildJsonObject { put("type", JsonPrimitive("integer")) })
  }

  /** `q` is first and repeats into `queries`, `paths` is trailing. */
  private val cliSpec = McpCliSpec(positionals = listOf("q", "paths"), shorts = mapOf("e" to "q"), repeatsInto = mapOf("q" to "queries"))

  private fun parseCli(vararg args: String): JsonObject = parseCommandArgs(args.toList(), cliSchema, cliSpec)

  @Test
  fun the_spec_comes_from_the_annotations_of_the_function() {
    val spec = McpCliSpec.of(::annotated)
    assertThat(spec.positionals).containsExactly("q", "paths")
    assertThat(spec.shorts).containsExactly(entry("e", "q"))
    assertThat(spec.repeatsInto).containsExactly(entry("q", "queries"))
    assertThat(McpCliSpec.of(::plain)).isSameAs(McpCliSpec.EMPTY)
  }

  @Test
  fun positionals_and_flags_mix() {
    val parsed = parseCli("Foo", "Platform/Core", "!obj", "--limit", "20")
    assertThat(parsed["q"].toString()).isEqualTo("\"Foo\"")
    assertThat(parsed["paths"].toString()).isEqualTo("""["Platform/Core","!obj"]""")
    assertThat(parsed["limit"].toString()).isEqualTo("20")
  }

  @Test
  fun a_short_flag_takes_the_next_token_or_an_inline_value() {
    assertThat(parseCli("-e", "Foo")["q"].toString()).isEqualTo("\"Foo\"")
    assertThat(parseCli("-eFoo")["q"].toString()).isEqualTo("\"Foo\"")
  }

  @Test
  fun an_unknown_short_flag_lists_the_known_ones() {
    val error = assertThrows(McpExpectedError::class.java) { parseCli("-z", "Foo") }
    assertThat(error.mcpErrorText).contains("Unknown short flag '-z'")
    assertThat(error.mcpErrorText).contains("-e (q)")
  }

  @Test
  fun double_dash_ends_flag_parsing_so_a_value_may_start_with_a_dash() {
    assertThat(parseCli("--", "-not-a-flag")["q"].toString()).isEqualTo("\"-not-a-flag\"")
  }

  @Test
  fun a_repeated_flag_fills_the_array_parameter_it_declared() {
    val parsed = parseCli("--q", "Foo", "--q", "Bar", "-e", "Baz")
    assertThat(parsed["queries"].toString()).isEqualTo("""["Foo","Bar","Baz"]""")
    assertThat(parsed).doesNotContainKey("q")
  }

  @Test
  fun a_single_value_still_lands_on_the_scalar_parameter() {
    val parsed = parseCli("--q", "Foo")
    assertThat(parsed["q"].toString()).isEqualTo("\"Foo\"")
    assertThat(parsed).doesNotContainKey("queries")
  }
}

@Suppress("unused", "UNUSED_PARAMETER")
private fun annotated(
  @McpCliArg(positional = 1) paths: List<String>? = null,
  @McpCliArg(positional = 0, short = "e", repeatsInto = "queries") q: String? = null,
  queries: List<String>? = null,
  @McpCliArg(repeatsInto = "missing") limit: Int = 0,
) {
}

@Suppress("unused", "UNUSED_PARAMETER")
private fun plain(q: String) {
}
