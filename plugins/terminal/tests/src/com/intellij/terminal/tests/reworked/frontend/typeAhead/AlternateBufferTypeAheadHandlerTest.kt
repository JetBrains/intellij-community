// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.tests.reworked.frontend.typeAhead

import com.intellij.openapi.application.EDT
import com.intellij.terminal.frontend.view.typeahead.TerminalLogicalPosition
import com.intellij.terminal.frontend.view.typeahead.v3.AlternateBufferTypeAheadHandler
import com.intellij.terminal.frontend.view.typeahead.v3.TerminalTypeAheadBufferHandler
import com.intellij.terminal.frontend.view.typeahead.v3.TerminalTypeAheadPrediction
import com.intellij.terminal.frontend.view.typeahead.v3.TerminalTypeAheadRealState
import com.intellij.terminal.frontend.view.typeahead.v3.TerminalTypeAheadRegion
import com.intellij.terminal.tests.reworked.util.TerminalTestUtil
import com.intellij.terminal.tests.reworked.util.assertMatches
import com.intellij.terminal.tests.reworked.util.outputPattern
import com.intellij.terminal.tests.reworked.util.updateContent
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.plugins.terminal.view.TerminalOffset
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource

@TestApplication
internal class AlternateBufferTypeAheadHandlerTest {
  private var width = 4
  private val handler: TerminalTypeAheadBufferHandler = AlternateBufferTypeAheadHandler { width }

  @ParameterizedTest(name = "{0}")
  @MethodSource("insertions")
  fun `insert and pad within the screen row`(name: String, text: String, cursor: Int, input: String, expected: String, column: Int) {
    val region = handler.initializeRegion(text, at(cursor))
    assertEquals(TerminalTypeAheadRegion(at(0), 4), region)
    val initial = row(text, cursor)
    val result = handler.predictTyping(initial, input)

    assertEquals(row(expected, column), result)
    assertEquals(row(text, cursor), initial)
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("deletions")
  fun `backspace keeps the row width`(name: String, text: String, cursor: Int, expected: String?, column: Int) {
    handler.initializeRegion(text, at(cursor))
    val initial = row(text, cursor)

    assertEquals(expected?.let { row(it, column) }, handler.predictBackspace(initial))
    assertEquals(row(text, cursor), initial)
  }

  @Test
  fun `sample the width only when the region starts`() {
    handler.initializeRegion("abcd", at(2))
    width = 6
    assertEquals(row("abXY\n", 4), handler.predictTyping(row("abcd", 2), "XY"))

    assertEquals(TerminalTypeAheadRegion(at(0), 6), handler.initializeRegion("abcd", at(2)))
    assertEquals(row("abXYcd", 4), handler.predictTyping(row("abcd", 2), "XY"))
    width = 1
    assertEquals(TerminalTypeAheadRegion(at(0), 1), handler.initializeRegion("", at(0)))
    assertEquals(row("X\n", 1), handler.predictTyping(row("", 0), "XY"))
  }

  @ParameterizedTest
  @ValueSource(ints = [0, -1])
  fun `reject unavailable geometry until initialization supplies a width`(unavailableWidth: Int) {
    width = unavailableWidth
    assertEquals(TerminalTypeAheadRegion(at(0), width), handler.initializeRegion("ab", at(1)))
    val initial = row("ab", 1)
    assertNull(handler.predictTyping(initial, "X"))
    assertNull(handler.predictBackspace(initial))
    width = 4
    assertNull(handler.predictTyping(initial, "X"))
    handler.initializeRegion(initial.text, initial.cursorPosition)
    assertEquals(row("aXb ", 2), handler.predictTyping(initial, "X"))
  }

  @Test
  fun `require an initialized border for predictions and model updates`() {
    val initial = row("ab", 1)
    assertNull(handler.predictTyping(initial, "X"))
    assertNull(handler.predictBackspace(initial))
    assertNull(handler.predictEnter(initial))
    val model = TerminalTestUtil.createOutputModel()
    val before = model.dumpState()
    assertThrows<IllegalArgumentException> { handler.prepareModelUpdate(initial, model) }
    assertEquals(before, model.dumpState())
  }

  @Test
  fun `real updates leave the initialized border unchanged`() {
    val region = handler.initializeRegion("ab", at(1))
    val real = TerminalTypeAheadRealState(region, "ab", emptyList(), emptyList(), at(1), false, true)
    for (state in listOf(
      real,
      real.copy(text = "", cursorPosition = at(0)),
      real.copy(text = "abcdef", cursorPosition = at(5)),
      real.copy(cursorPosition = at(0, ROW + 1)),
      real.copy(isLinePresent = false),
      real.copy(region = TerminalTypeAheadRegion(at(0, ROW + 1), 8)),
    )) {
      handler.onRealStateUpdated(state)
      assertEquals(row("aXb ", 2), handler.predictTyping(row("ab", 1), "X"))
      assertEquals(row("abXY\n", 4), handler.predictTyping(row("ab", 2), "XY"))
    }
  }

  @Test
  fun `move the border to another row on initialization`() {
    handler.initializeRegion("ab", at(1))
    val nextRow = row("ab", 1).copy(startPosition = at(0, ROW + 1), cursorPosition = at(1, ROW + 1))
    assertNull(handler.predictTyping(nextRow, "X"))
    assertNull(handler.predictBackspace(nextRow))

    assertEquals(TerminalTypeAheadRegion(at(0, ROW + 1), 4), handler.initializeRegion(nextRow.text, nextRow.cursorPosition))
    assertEquals(nextRow.copy(text = "aXb ", cursorPosition = at(2, ROW + 1)), handler.predictTyping(nextRow, "X"))
    assertNull(handler.predictTyping(row("ab", 1), "X"))
  }

  @Test
  fun `use the absolute border with a nonzero region column`() {
    width = 8
    handler.initializeRegion("prefix", at(6))
    val initial = TerminalTypeAheadPrediction(11, 3, at(5), "ab", at(6))
    assertEquals(initial.copy(text = "aXb", cursorPosition = at(7)), handler.predictTyping(initial, "X"))
    assertEquals(initial.copy(text = "aXY\n", cursorPosition = at(8)), handler.predictTyping(initial, "XY"))
    assertEquals(initial.copy(text = "b  ", cursorPosition = at(5)), handler.predictBackspace(initial))
    assertNull(handler.predictBackspace(initial.copy(cursorPosition = at(5))))
  }

  @Test
  fun `retain padding through a sequence of predictions`() {
    handler.initializeRegion("ab", at(1))
    val typed = requireNotNull(handler.predictTyping(row("ab", 1), "X"))
    assertEquals(row("aXb ", 2), typed)
    val deleted = requireNotNull(handler.predictBackspace(typed))
    assertEquals(row("ab  ", 1), deleted)
    assertEquals(row("aYZb", 3), handler.predictTyping(deleted, "YZ"))
  }

  @Test
  fun `reject invalid cursor coordinates without changing later predictions`() {
    handler.initializeRegion("abcd", at(2))
    val valid = row("abcd", 2)
    for (invalid in listOf(
      valid.copy(cursorPosition = at(-1)),
      valid.copy(cursorPosition = at(4)),
      valid.copy(cursorPosition = at(5)),
      valid.copy(cursorPosition = at(2, ROW + 1)),
      row("a🙂b", 2),
    )) {
      assertNull(handler.predictTyping(invalid, "X"))
      assertNull(handler.predictTyping(invalid, ""))
      assertNull(handler.predictBackspace(invalid))
    }
    assertEquals(row("abXc", 3), handler.predictTyping(valid, "X"))
  }

  @ParameterizedTest
  @ValueSource(strings = ["", "abcd"])
  fun `rejected Enter and control input preserve the buffer`(text: String): Unit = timeoutRunBlocking {
    val model = TerminalTestUtil.createOutputModel()
    withContext(Dispatchers.EDT) {
      model.updateContent(0, "above\n$text\nbelow")
      model.updateCursorPosition(1, 0)
      model.updateScreenTopPosition(1, 0)
    }
    val snapshot = model.dumpState()
    handler.initializeRegion(text, at(0, 1))
    val initial = row(text, 0).copy(startPosition = at(0, 1), cursorPosition = at(0, 1))
    assertNull(handler.predictEnter(initial))
    assertNull(handler.predictBackspace(initial))
    for (control in listOf('\n', '\t', '\u0000', '\u007f', '\u0085')) {
      assertNull(handler.predictTyping(initial, "X${control}Y"))
    }
    assertEquals(snapshot, model.dumpState())
    val expectedText = if (text.isEmpty()) "X   " else "Xabc"
    assertEquals(initial.copy(text = expectedText, cursorPosition = at(1, 1)), handler.predictTyping(initial, "X"))
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("replacements")
  fun `replace only the bounded part of the row`(
    name: String, before: String, startColumn: Int, text: String, column: Int, length: Int, after: String,
  ): Unit = timeoutRunBlocking {
    val model = TerminalTestUtil.createOutputModel()
    withContext(Dispatchers.EDT) {
      model.updateContent(0, outputPattern(before))
      model.updateScreenTopPosition(1, 0)
    }
    handler.initializeRegion("", at(column, 1))
    val prediction = TerminalTypeAheadPrediction(11, 3, at(startColumn, 1), text, at(column, 1))
    val snapshot = model.dumpState()
    val replacement = handler.prepareModelUpdate(prediction, model)

    assertEquals(TerminalOffset.of(6L + startColumn), replacement.offset)
    assertEquals(length, replacement.length)
    assertEquals(text, replacement.text)
    assertEquals(at(column, 1), replacement.cursorPosition)
    assertEquals(snapshot, model.dumpState())
    assertEquals(replacement, handler.prepareModelUpdate(prediction, model))
    withContext(Dispatchers.EDT) {
      model.replaceContent(replacement.offset, replacement.length, replacement.text, replacement.styles)
      model.updateCursorPosition(replacement.cursorPosition.lineIndex, replacement.cursorPosition.columnIndex)
    }
    model.assertMatches(outputPattern(after))
    assertEquals(TerminalOffset.of(6), model.screenTopOffset)
    assertEquals(prediction.copy(text = "X" + text.take(3 - startColumn), cursorPosition = at(startColumn + 1, 1)),
                 handler.predictTyping(prediction.copy(cursorPosition = at(startColumn, 1)), "X"))
  }

  @Test
  fun `prepare padding for an empty model`(): Unit = timeoutRunBlocking {
    val model = TerminalTestUtil.createOutputModel()
    val blank = TerminalTypeAheadPrediction(11, 3, at(0, 0), "", at(0, 0))
    handler.initializeRegion(blank.text, blank.cursorPosition)
    val inserted = requireNotNull(handler.predictTyping(blank, "X"))
    val before = model.dumpState()
    val replacement = handler.prepareModelUpdate(inserted, model)

    assertEquals(TerminalOffset.ZERO, replacement.offset)
    assertEquals(0, replacement.length)
    assertEquals("X   ", replacement.text)
    assertEquals(at(1, 0), replacement.cursorPosition)
    assertEquals(emptyList<Any>(), replacement.styles)
    assertEquals(before, model.dumpState())
    withContext(Dispatchers.EDT) {
      model.replaceContent(replacement.offset, replacement.length, replacement.text, replacement.styles)
      model.updateCursorPosition(replacement.cursorPosition.lineIndex, replacement.cursorPosition.columnIndex)
    }
    model.assertMatches(outputPattern("X<cursor>   "))
  }

  @Test
  fun `prepare an overflow transition without scrolling the model`(): Unit = timeoutRunBlocking {
    val model = TerminalTestUtil.createOutputModel()
    withContext(Dispatchers.EDT) {
      model.updateContent(0, outputPattern("above\nabc<cursor>d"))
      model.updateScreenTopPosition(1, 0)
    }
    handler.initializeRegion("abcd", at(3, 1))
    val initial = TerminalTypeAheadPrediction(11, 3, at(0, 1), "abcd", at(3, 1))
    val overflow = requireNotNull(handler.predictTyping(initial, "XY"))
    assertEquals(initial.copy(text = "abcX\n", cursorPosition = at(4, 1)), overflow)
    val snapshot = model.dumpState()
    val transition = handler.prepareModelUpdate(overflow, model)

    assertEquals(4, transition.length)
    assertEquals("abcX\n", transition.text)
    assertEquals(at(0, 2), transition.cursorPosition)
    assertEquals(snapshot, model.dumpState())
    assertNull(handler.predictTyping(overflow, "Z"))
    assertNull(handler.predictBackspace(overflow))

    val rowOnly = handler.prepareModelUpdate(overflow.copy(text = "abcX"), model)
    withContext(Dispatchers.EDT) {
      model.replaceContent(rowOnly.offset, rowOnly.length, rowOnly.text, rowOnly.styles)
      model.updateCursorPosition(rowOnly.cursorPosition.lineIndex, rowOnly.cursorPosition.columnIndex)
    }
    model.assertMatches(outputPattern("above\nabcX<cursor>"))
    assertEquals(TerminalOffset.of(6), model.screenTopOffset)
  }

  companion object {
    private const val ROW: Long = 4_294_967_296L

    private fun at(column: Int, row: Long = ROW): TerminalLogicalPosition = TerminalLogicalPosition(row, column)

    private fun row(text: String, cursor: Int): TerminalTypeAheadPrediction =
      TerminalTypeAheadPrediction(11, 3, at(0), text, at(cursor))

    @JvmStatic
    private fun insertions(): List<Arguments> = listOf(
      Arguments.of("empty row", "", 0, "X", "X   ", 1),
      Arguments.of("at the start", "abcd", 0, "X", "Xabc", 1),
      Arguments.of("in the middle", "abcd", 2, "X", "abXc", 3),
      Arguments.of("at the stored end", "ab", 2, "X", "abX ", 3),
      Arguments.of("omitted spaces", "a", 2, "X", "a X ", 3),
      Arguments.of("empty input pads the row", "a", 1, "", "a   ", 1),
      Arguments.of("empty input in an empty row", "", 0, "", "    ", 0),
      Arguments.of("exact border", "ab", 2, "XY", "abXY\n", 4),
      Arguments.of("cursor overflow", "ab", 2, "XYZ", "abXY\n", 4),
      Arguments.of("suffix overflow without a transition", "abcd", 1, "XY", "aXYb", 3),
      Arguments.of("surrogate at the border", "ab", 2, "🙂", "ab🙂\n", 4),
      Arguments.of("split input surrogate", "abc", 3, "🙂", "abc \n", 4),
      Arguments.of("split displaced surrogate", "ab🙂", 2, "X", "abX ", 3),
      Arguments.of("preserve trailing spaces", "a   ", 1, " ", "a   ", 2),
    )

    @JvmStatic
    private fun deletions(): List<Arguments> = listOf(
      Arguments.of("empty row", "", 0, null, 0),
      Arguments.of("left boundary", "abcd", 0, null, 0),
      Arguments.of("only character", "x", 1, "    ", 0),
      Arguments.of("middle of row", "abcd", 2, "acd ", 1),
      Arguments.of("stored end", "ab", 2, "a   ", 1),
      Arguments.of("omitted spaces", "a", 3, "a   ", 2),
      Arguments.of("surrogate pair", "a🙂b", 3, "ab  ", 1),
      Arguments.of("right boundary", "abcd", 4, null, 4),
    )

    @JvmStatic
    private fun replacements(): List<Arguments> = listOf(
      Arguments.of("preserve the row suffix", "above\nab<cursor>cdTAIL\nbelow", 0, "abXc", 3, 4,
                   "above\nabX<cursor>cTAIL\nbelow"),
      Arguments.of("preserve the prefix and suffix", "above\nab<cursor>cdTAIL\nbelow", 2, "XY", 3, 2,
                   "above\nabX<cursor>YTAIL\nbelow"),
      Arguments.of("pad a short row", "above\na<cursor>\nbelow", 0, "aX  ", 2, 1,
                   "above\naX<cursor>  \nbelow"),
      Arguments.of("fill an empty row", "above\n<cursor>\nbelow", 0, "X   ", 1, 0,
                   "above\nX<cursor>   \nbelow"),
      Arguments.of("clip styles at both columns",
                   "above\n<s1>abc</s1><s2>dTAIL</s2><cursor>\nbelow", 2, "XY", 3, 2,
                   "above\n<s1>abX</s1><cursor><s2>YTAIL</s2>\nbelow"),
      Arguments.of("preserve links outside the row",
                   "<a href='https://above.test'>above</a>\nab<cursor>cd<a href='https://tail.test'>TAIL</a>\nbelow",
                   0, "abXc", 3, 4,
                   "<a href='https://above.test'>above</a>\nabX<cursor>c<a href='https://tail.test'>TAIL</a>\nbelow"),
    )
  }
}
