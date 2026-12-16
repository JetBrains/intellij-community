// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.lang.lexer

import com.intellij.openapi.util.text.StringUtil
import com.intellij.platform.vcs.patch.lang.PatchTokenTypes
import com.intellij.psi.TokenType
import com.intellij.psi.tree.IElementType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory
import org.junit.jupiter.api.fail
import kotlin.io.path.readText

/**
 * Restarts [PatchLexer] at each token with the state that [PatchLexer.getState] gives at that token.
 * The tokens after the restart must be equal to the tokens of the full run.
 * `StructureWalker` and the reparse code restart the lexer in this way, also in a counted hunk.
 * The test also checks the token invariants of [PatchLexer] on each input.
 *
 * The inputs are the `.patch` files of [PATCH_TEST_DATA], each file also with `\r\n` line breaks, and [INLINE_INPUTS].
 */
class PatchLexerRestartTest {
  @TestFactory
  fun restartAtEachToken(): List<DynamicTest> = restartInputs().map { (name, text) ->
    DynamicTest.dynamicTest(name) { checkRestartAtEachToken(name, text) }
  }

  @Test
  fun eachInputHasCountedHunkStates() {
    val inputs = restartInputs()
    assertTrue(inputs.size > 2 * INLINE_INPUTS.size) { "Found only ${inputs.size} inputs, so the test data directory is not found" }
    val countedTokens = inputs.sumOf { (_, text) -> tokenize(text).count { isCounted(it.state) } }
    assertTrue(countedTokens > 0) { "No input has a token in a counted state" }
  }

  private fun restartInputs(): List<Pair<String, String>> {
    val files = patchTestDataFiles().flatMap { path ->
      val text = path.readText()
      val name = path.fileName.toString()
      listOf(name to text, "$name with CRLF" to text.replace("\n", "\r\n"))
    }
    return files + INLINE_INPUTS.toList()
  }
}

private data class Token(val type: IElementType, val start: Int, val end: Int, val state: Int)

/** The inputs with the cases that the test data files do not have. */
private val INLINE_INPUTS: Map<String, String> = mapOf(
  "counted hunk with empty context lines" to "--- a\n+++ b\n@@ -1,4 +1,4 @@\n a\n\n\n b\ntext\n",
  "counted hunk with empty context lines and CRLF" to "@@ -1,4 +1,4 @@\r\n a\r\n\r\n\r\n b\r\ntext\r\n",
  "no-newline marker after the last counted line" to "@@ -1,2 +1,2 @@\n a\n-b\n\\ No newline at end of file\n+c\n\\ No newline at end of file\n",
  "no-newline marker as the first hunk line" to "@@ -1 +1 @@\n\\ No newline at end of file\n-a\n+b\n",
  "empty lines after the last counted line" to "@@ -1 +1 @@\n a\n\n\n\n a\n",
  "counts larger than the hunk lines" to "@@ -1,5 +1,5 @@\n a\n-b\n@@ -10,2 +10,2 @@\n c\n+d\n",
  "count above the largest counted value" to "@@ -1,20000 +1,1 @@\n a\n\n-b\n",
  "lone CR line breaks" to "--- a\r+++ b\r@@ -1,3 +1,3 @@\r a\r\r-b\r+c\r\r\rtext\r",
  "CR and CRLF in a counted hunk" to "@@ -1,3 +1,3 @@\r\r\n\r\n a\r\r\n",
  "no final line break in a counted hunk" to "@@ -1,2 +1,2 @@\n a\n\n",
)

/** Tokenizes [text] from offset 0 in state 0. Records the state of each token as [PatchLexer.getState] gives it. */
private fun tokenize(text: CharSequence, start: Int = 0, initialState: Int = 0): List<Token> {
  val lexer = PatchLexer()
  lexer.start(text, start, text.length, initialState)
  val tokens = ArrayList<Token>()
  while (true) {
    val type = lexer.tokenType ?: break
    tokens.add(Token(type, lexer.tokenStart, lexer.tokenEnd, lexer.state))
    lexer.advance()
  }
  return tokens
}

private fun checkRestartAtEachToken(name: String, text: String) {
  val tokens = tokenize(text)
  checkInvariants(name, text, tokens)
  for ((index, token) in tokens.withIndex()) {
    val expected = tokens.subList(index, tokens.size)
    val actual = tokenize(text, token.start, token.state)
    val firstDifference = expected.indices.firstOrNull { it >= actual.size || actual[it] != expected[it] }
                          ?: if (actual.size > expected.size) expected.size else null
    if (firstDifference != null) {
      fail {
        "Input '$name': restart at offset ${token.start} in state ${stateText(token.state)} " +
        "at the token ${tokenText(text, token)} gives other tokens. First difference at the token ${index + firstDifference}: " +
        "expected ${expected.getOrNull(firstDifference)?.let { tokenText(text, it) } ?: "end of the tokens"}, " +
        "actual ${actual.getOrNull(firstDifference)?.let { tokenText(text, it) } ?: "end of the tokens"}"
      }
    }
  }
}

/**
 * Checks that [tokens] cover [text] without a gap or an overlap.
 * A [TokenType.WHITE_SPACE] token holds only line breaks.
 * Another token holds no line break, except a [PatchTokenTypes.CONTEXT_LINE] of exactly one line break.
 */
private fun checkInvariants(name: String, text: String, tokens: List<Token>) {
  var offset = 0
  for (token in tokens) {
    val tokenText = text.substring(token.start, token.end)
    val description = "Input '$name': the token ${tokenText(text, token)}"
    assertEquals(offset, token.start) { "$description does not start at the end of the token before it" }
    assertTrue(token.end > token.start) { "$description is empty" }
    when {
      token.type == TokenType.WHITE_SPACE -> assertTrue(tokenText.all(StringUtil::isLineBreak)) { "$description holds a char that is not a line break" }
      token.type == PatchTokenTypes.CONTEXT_LINE && tokenText in LINE_BREAKS -> {}
      else -> assertTrue(tokenText.none(StringUtil::isLineBreak)) { "$description holds a line break" }
    }
    offset = token.end
  }
  assertEquals(text.length, offset) { "Input '$name': the tokens end at offset $offset, before the text end" }
}

private val LINE_BREAKS = setOf("\n", "\r", "\r\n")

private fun tokenText(text: String, token: Token): String =
  "${token.type} ('${StringUtil.escapeLineBreak(text.substring(token.start, token.end))}') [${token.start}, ${token.end}) in state ${stateText(token.state)}"

private fun stateText(state: Int): String = "0x${Integer.toHexString(state)}"
