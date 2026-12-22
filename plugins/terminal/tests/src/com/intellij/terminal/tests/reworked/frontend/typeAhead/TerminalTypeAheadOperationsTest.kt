// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.tests.reworked.frontend.typeAhead

import com.intellij.terminal.frontend.view.typeahead.TerminalLogicalPosition
import com.intellij.terminal.frontend.view.typeahead.v3.TerminalTypeAheadOperation
import com.intellij.terminal.frontend.view.typeahead.v3.TerminalTypeAheadOperation.Backspace
import com.intellij.terminal.frontend.view.typeahead.v3.TerminalTypeAheadOperation.Delete
import com.intellij.terminal.frontend.view.typeahead.v3.TerminalTypeAheadOperation.Insert
import com.intellij.terminal.frontend.view.typeahead.v3.TerminalTypeAheadOperation.Overwrite
import com.intellij.terminal.frontend.view.typeahead.v3.TerminalTypeAheadOperations
import com.intellij.terminal.frontend.view.typeahead.v3.TerminalTypeAheadPrediction
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource

internal class TerminalTypeAheadOperationsTest {
  @ParameterizedTest(name = "{0}, alternate={1}, start={2}")
  @MethodSource("editCases")
  fun `predict a local edit`(case: EditCase, alternate: Boolean, startColumn: Int) {
    checkEdit(case, alternate, startColumn)
  }

  @ParameterizedTest(name = "{0}, start={1}")
  @MethodSource("boundaryCases")
  fun `bound an alternate edit`(case: EditCase, startColumn: Int) {
    checkEdit(case, alternate = true, startColumn, width = case.width)
  }

  @ParameterizedTest(name = "{0}, alternate={1}, operation={2}")
  @MethodSource("unsupportedStates")
  fun `reject an unsupported state`(case: StateCase, alternate: Boolean, operation: TerminalTypeAheadOperation) {
    val operations = TerminalTypeAheadOperations(case.state, case.border, alternate)
    assertNull(operations.predict(operation))
  }

  @ParameterizedTest(name = "U+{0}, alternate={1}")
  @MethodSource("controlCharacters")
  fun `reject control characters in the input`(code: String, alternate: Boolean) {
    val character = code.toInt(16).toChar()
    val state = state("abcd", 2)
    val operations = TerminalTypeAheadOperations(state, position(32), alternate)
    for (text in listOf("${character}xy", "x${character}y", "xy${character}")) {
      assertNull(operations.predict(Insert(text)), "Insert: $code")
      assertNull(operations.predict(Overwrite(text)), "Overwrite: $code")
    }
    assertEquals(state("abXcd", 3), operations.predict(Insert("X")))
  }

  @ParameterizedTest
  @MethodSource("operations")
  fun `ignore the hard right border in primary`(operation: TerminalTypeAheadOperation) {
    val state = state("abcd", 2)
    val expected = TerminalTypeAheadOperations(state).predict(operation)
    assertNotNull(expected)
    for (border in listOf(null, position(-1), position(0), position(1), position(2), position(3), position(10, LINE + 1))) {
      assertEquals(expected, TerminalTypeAheadOperations(state, border).predict(operation), "Border: $border")
    }
  }

  @ParameterizedTest
  @ValueSource(booleans = [false, true])
  fun `keep empty input unchanged without padding or truncation`(alternate: Boolean) {
    for (state in listOf(state("", 0), state("a", 3), state("abcdef", 2))) {
      val operations = TerminalTypeAheadOperations(state, position(4), alternate)
      assertEquals(state, operations.predict(Insert("")))
      assertEquals(state, operations.predict(Overwrite("")))
    }
  }

  @ParameterizedTest
  @ValueSource(booleans = [false, true])
  fun `accept the maximum cursor column and reject overflow`(alternate: Boolean) {
    val startColumn = Int.MAX_VALUE - 2
    val state = state("a", 1, startColumn)
    val operations = TerminalTypeAheadOperations(state, position(Int.MAX_VALUE), alternate)
    val expected = state(if (alternate) "ax\n" else "ax", 2, startColumn)

    assertEquals(expected, operations.predict(Insert("x")))
    assertEquals(expected, operations.predict(Overwrite("x")))
    assertNull(operations.predict(Insert("xy")))
    assertNull(operations.predict(Overwrite("xy")))
  }

  @Test
  fun `reject input at the maximum primary cursor column`() {
    val state = state("", 0, Int.MAX_VALUE)
    val operations = TerminalTypeAheadOperations(state)
    assertEquals(state, operations.predict(Insert("")))
    assertEquals(state, operations.predict(Overwrite("")))
    assertNull(operations.predict(Insert("x")))
    assertNull(operations.predict(Overwrite("x")))
  }

  @ParameterizedTest
  @ValueSource(booleans = [false, true])
  fun `apply mixed edits to the preceding prediction`(alternate: Boolean) {
    val steps = listOf(
      EditCase("insert", Insert("XY"), "abcd", 2, "abXYcd", 4),
      EditCase("backspace", Backspace, "abXYcd", 4, "abXcd", 3),
      EditCase("overwrite", Overwrite("Q"), "abXcd", 3, "abXQd", 4),
      EditCase("delete", Delete, "abXQd", 4, "abXQ", 4),
      EditCase("backspace again", Backspace, "abXQ", 4, "abX", 3),
    )
    checkSequence(state("abcd", 2, 7), steps, alternate, width = 32)
  }

  @Test
  fun `apply alternate edits until the cursor reaches the border`() {
    val steps = listOf(
      EditCase("truncate the suffix", Insert("X"), "abcd", 1, "aXbc", 2),
      EditCase("insert again", Insert("Y"), "aXbc", 2, "aXYb", 3),
      EditCase("backspace", Backspace, "aXYb", 3, "aXb", 2),
      EditCase("delete", Delete, "aXb", 2, "aX", 2),
      EditCase("reach the border", Overwrite("YZ"), "aX", 2, "aXYZ\n", 4),
    )
    checkSequence(state("abcd", 1, 7), steps, alternate = true, width = 4)
  }

  @ParameterizedTest
  @ValueSource(booleans = [false, true])
  fun `delete a previously inserted surrogate pair`(alternate: Boolean) {
    val steps = listOf(
      EditCase("insert a pair", Insert("🙂"), "ab", 1, "a🙂b", 3),
      EditCase("remove the pair", Backspace, "a🙂b", 3, "ab", 1),
      EditCase("overwrite with a pair", Overwrite("🙂"), "ab", 1, "a🙂", 3),
      EditCase("remove the replacement", Backspace, "a🙂", 3, "a", 1),
    )
    checkSequence(state("ab", 1, 7), steps, alternate, width = 32)
  }

  private fun checkEdit(case: EditCase, alternate: Boolean, startColumn: Int, width: Int = 32) {
    val state = state(case.text, case.cursor, startColumn)
    val operations = TerminalTypeAheadOperations(state, position(startColumn + width), alternate)
    val actual = operations.predict(case.operation)
    val expected = case.expectedText?.let { state(it, case.expectedCursor, startColumn) }
    assertEquals(expected, actual)
    assertEquals(state(case.text, case.cursor, startColumn), state)
  }

  private fun checkSequence(initial: TerminalTypeAheadPrediction, steps: List<EditCase>, alternate: Boolean, width: Int) {
    var current = initial
    val startColumn = initial.startPosition.columnIndex
    for (step in steps) {
      assertEquals(state(step.text, step.cursor, startColumn), current, "Before ${step.name}")
      val next = TerminalTypeAheadOperations(current, position(startColumn + width), alternate).predict(step.operation)
      assertEquals(state(step.expectedText!!, step.expectedCursor, startColumn), next, step.name)
      current = requireNotNull(next)
    }
  }

  data class EditCase(
    val name: String,
    val operation: TerminalTypeAheadOperation,
    val text: String,
    val cursor: Int,
    val expectedText: String?,
    val expectedCursor: Int = cursor,
    val width: Int = 4,
  ) {
    override fun toString(): String = name
  }

  data class StateCase(val name: String, val state: TerminalTypeAheadPrediction, val border: TerminalLogicalPosition?) {
    override fun toString(): String = name
  }

  companion object {
    private const val LINE: Long = 4_294_967_296L

    private fun position(column: Int, line: Long = LINE): TerminalLogicalPosition = TerminalLogicalPosition(line, column)

    private fun state(text: String, cursor: Int, startColumn: Int = 0): TerminalTypeAheadPrediction {
      return TerminalTypeAheadPrediction(
        id = 23,
        epochId = 7,
        startPosition = position(startColumn),
        text = text,
        cursorPosition = position(startColumn + cursor),
      )
    }

    @JvmStatic
    private fun operations(): List<TerminalTypeAheadOperation> = listOf(
      Insert("XY"), Overwrite("XY"), Backspace, Delete, Insert(""), Overwrite(""),
    )

    @JvmStatic
    private fun editCases(): List<Arguments> {
      val cases = listOf(
        EditCase("insert into empty text", Insert("xy"), "", 0, "xy", 2),
        EditCase("insert at the start", Insert("xy"), "abcd", 0, "xyabcd", 2),
        EditCase("insert in the middle", Insert("xy"), "abcd", 2, "abxycd", 4),
        EditCase("insert at the end", Insert("xy"), "abcd", 4, "abcdxy", 6),
        EditCase("insert beyond the end", Insert("xy"), "ab", 4, "ab  xy", 6),
        EditCase("insert beyond empty text", Insert("x"), "", 2, "  x", 3),
        EditCase("insert a space before a suffix", Insert(" "), "ab  ", 2, "ab   ", 3),
        EditCase("insert Cyrillic text", Insert("вет"), "при!", 3, "привет!", 6),
        EditCase("insert a surrogate pair", Insert("🙂"), "ab", 1, "a🙂b", 3),
        EditCase("insert before a surrogate pair", Insert("x"), "a🙂b", 1, "ax🙂b", 2),
        EditCase("insert after a surrogate pair", Insert("x"), "a🙂b", 3, "a🙂xb", 4),
        EditCase("insert at a boundary between pairs", Insert("x"), "🙂🙂", 2, "🙂x🙂", 3),
        EditCase("overwrite empty text", Overwrite("xy"), "", 0, "xy", 2),
        EditCase("overwrite at the start", Overwrite("xy"), "abcd", 0, "xycd", 2),
        EditCase("overwrite in the middle", Overwrite("xy"), "abcde", 1, "axyde", 3),
        EditCase("overwrite through the end", Overwrite("xyz"), "abcd", 2, "abxyz", 5),
        EditCase("overwrite at the end", Overwrite("xy"), "abcd", 4, "abcdxy", 6),
        EditCase("overwrite beyond the end", Overwrite("xy"), "ab", 4, "ab  xy", 6),
        EditCase("overwrite beyond empty text", Overwrite("x"), "", 2, "  x", 3),
        EditCase("overwrite with a space", Overwrite(" "), "abcd", 1, "a cd", 2),
        EditCase("overwrite Cyrillic text", Overwrite("вет"), "при???", 3, "привет", 6),
        EditCase("overwrite with a surrogate pair", Overwrite("🙂"), "abcd", 1, "a🙂d", 3),
        EditCase("overwrite half a surrogate pair", Overwrite("x"), "a🙂b", 1, "ax b", 2),
        EditCase("overwrite up to half a surrogate pair", Overwrite("xy"), "ab🙂c", 1, "axy c", 3),
        EditCase("overwrite a complete surrogate pair", Overwrite("xy"), "a🙂b", 1, "axyb", 3),
        EditCase("overwrite before a surrogate pair", Overwrite("x"), "ab🙂c", 1, "ax🙂c", 2),
        EditCase("overwrite after a surrogate pair", Overwrite("x"), "a🙂b", 3, "a🙂x", 4),
        EditCase("backspace in empty text", Backspace, "", 0, null),
        EditCase("backspace at the start", Backspace, "abcd", 0, null),
        EditCase("backspace the first character", Backspace, "abcd", 1, "bcd", 0),
        EditCase("backspace in the middle", Backspace, "abcd", 2, "acd", 1),
        EditCase("backspace at the end", Backspace, "abcd", 4, "abc", 3),
        EditCase("backspace the only character", Backspace, "x", 1, "", 0),
        EditCase("backspace beyond the end", Backspace, "ab", 4, "ab ", 3),
        EditCase("backspace beyond empty text", Backspace, "", 2, " ", 1),
        EditCase("backspace a surrogate pair", Backspace, "a🙂b", 3, "ab", 1),
        EditCase("backspace the only surrogate pair", Backspace, "🙂", 2, "", 0),
        EditCase("backspace after adjacent pairs", Backspace, "🙂🙂", 4, "🙂", 2),
        EditCase("delete in empty text", Delete, "", 0, null),
        EditCase("delete at the start", Delete, "abcd", 0, "bcd", 0),
        EditCase("delete in the middle", Delete, "abcd", 2, "abd", 2),
        EditCase("delete the last character", Delete, "abcd", 3, "abc", 3),
        EditCase("delete the only character", Delete, "x", 0, "", 0),
        EditCase("delete at the end", Delete, "abcd", 4, null),
        EditCase("delete beyond the end", Delete, "ab", 4, null),
        EditCase("delete beyond empty text", Delete, "", 2, null),
        EditCase("delete a surrogate pair", Delete, "a🙂b", 1, "ab", 1),
        EditCase("delete the only surrogate pair", Delete, "🙂", 0, "", 0),
        EditCase("delete before adjacent pairs", Delete, "🙂🙂", 0, "🙂", 0),
      )
      return cases.flatMap { case ->
        listOf(false, true).flatMap { alternate ->
          listOf(0, 7).map { startColumn -> Arguments.of(case, alternate, startColumn) }
        }
      }
    }

    @JvmStatic
    private fun boundaryCases(): List<Arguments> {
      val cases = listOf(
        EditCase("insert with suffix overflow", Insert("x"), "abcd", 2, "abxc", 3),
        EditCase("insert exactly to the border", Insert("xy"), "abcd", 2, "abxy\n", 4),
        EditCase("insert past the border", Insert("xyz"), "abcd", 2, "abxy\n", 4),
        EditCase("insert at the last column", Insert("x"), "abcd", 3, "abcx\n", 4),
        EditCase("insert with padding to the border", Insert("xy"), "a", 3, "a  x\n", 4),
        EditCase("overwrite inside the border", Overwrite("x"), "abcd", 2, "abxd", 3),
        EditCase("overwrite exactly to the border", Overwrite("xy"), "abcd", 2, "abxy\n", 4),
        EditCase("overwrite past the border", Overwrite("xyz"), "abcd", 2, "abxy\n", 4),
        EditCase("overwrite with padding to the border", Overwrite("xy"), "a", 3, "a  x\n", 4),
        EditCase("truncate a displaced surrogate pair", Insert("x"), "ab🙂", 2, "abx ", 3),
        EditCase("retain a pair at the border", Insert("🙂"), "abcd", 2, "ab🙂\n", 4),
        EditCase("truncate an inserted pair", Insert("🙂"), "abcd", 3, "abc \n", 4),
        EditCase("truncate an overwritten pair", Overwrite("🙂"), "abcd", 3, "abc \n", 4),
        EditCase("overwrite a pair at the border", Overwrite("x"), "ab🙂", 2, "abx ", 3),
        EditCase("backspace at the last column", Backspace, "abcd", 3, "abd", 2),
        EditCase("delete at the last column", Delete, "abcd", 3, "abc", 3),
        EditCase("backspace across omitted spaces", Backspace, "a", 3, "a ", 2),
        EditCase("backspace with suffix overflow", Backspace, "abcdef", 2, "acde", 1),
        EditCase("delete with suffix overflow", Delete, "abcdef", 1, "acde", 1),
        EditCase("backspace truncates a displaced pair", Backspace, "abcd🙂", 1, "bcd ", 0),
        EditCase("delete truncates a displaced pair", Delete, "abcd🙂", 0, "bcd ", 0),
        EditCase("insert in one column", Insert("xy"), "", 0, "x\n", 1, width = 1),
        EditCase("overwrite in one column", Overwrite("xy"), "a", 0, "x\n", 1, width = 1),
        EditCase("truncate a pair in one column", Insert("🙂"), "", 0, " \n", 1, width = 1),
        EditCase("delete in one column", Delete, "a", 0, "", 0, width = 1),
      )
      return cases.flatMap { case ->
        listOf(0, 7).map { startColumn -> Arguments.of(case, startColumn) }
      }
    }

    @JvmStatic
    private fun unsupportedStates(): List<Arguments> {
      val state = state("abcd", 2, 7)
      val invalidInBothBuffers = listOf(
        StateCase("cursor on the previous line", state.copy(cursorPosition = position(9, LINE - 1)), position(20)),
        StateCase("cursor on the next line", state.copy(cursorPosition = position(9, LINE + 1)), position(20)),
        StateCase("cursor before the start", state.copy(cursorPosition = position(6)), position(20)),
        StateCase("cursor inside a surrogate pair", state("a🙂b", 2, 7), position(20)),
        StateCase("cursor inside the only pair", state("🙂", 1, 7), position(20)),
      )
      val invalidInAlternate = listOf(
        StateCase("unknown border", state, null),
        StateCase("border on another line", state, position(20, LINE + 1)),
        StateCase("border before the start", state, position(6)),
        StateCase("border at the start", state, position(7)),
        StateCase("cursor at the border", state, position(9)),
        StateCase("cursor past the border", state, position(8)),
      )
      return invalidInBothBuffers.flatMap { case ->
        listOf(false, true).flatMap { alternate -> operations().map { Arguments.of(case, alternate, it) } }
      } + invalidInAlternate.flatMap { case -> operations().map { Arguments.of(case, true, it) } }
    }

    @JvmStatic
    private fun controlCharacters(): List<Arguments> {
      return ((0x00..0x1F) + (0x7F..0x9F)).flatMap { code ->
        listOf(false, true).map { alternate -> Arguments.of(code.toString(16).padStart(4, '0'), alternate) }
      }
    }
  }
}
