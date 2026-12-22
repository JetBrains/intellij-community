// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.tests.reworked.frontend.typeAhead

import com.intellij.openapi.application.EDT
import com.intellij.terminal.frontend.view.typeahead.TerminalLogicalPosition
import com.intellij.terminal.frontend.view.typeahead.v3.PrimaryBufferTypeAheadHandler
import com.intellij.terminal.frontend.view.typeahead.v3.TerminalTypeAheadBufferHandler
import com.intellij.terminal.frontend.view.typeahead.v3.TerminalTypeAheadModelUpdate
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
import org.jetbrains.plugins.terminal.view.impl.MutableTerminalOutputModel
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource

@TestApplication
internal class PrimaryBufferTypeAheadHandlerTest {
  private val handler: TerminalTypeAheadBufferHandler = PrimaryBufferTypeAheadHandler()

  @ParameterizedTest(name = "{0}")
  @MethodSource("typingCases")
  fun `select insertion or overwrite at the editable end`(
    name: String, text: String, editableEnd: Int, cursor: Int, input: String, expected: String,
  ) {
    assertEquals(TerminalTypeAheadRegion(position(0), null), handler.initializeRegion(text, position(editableEnd)))
    val before = prediction(text, cursor)

    assertEquals(before.copy(text = expected, cursorPosition = position(cursor + input.length)), handler.predictTyping(before, input))
    assertEquals(prediction(text, cursor), before)
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("backspaceCases")
  fun `delete before the cursor without changing the suffix`(name: String, text: String, cursor: Int, expected: String?, column: Int) {
    handler.initializeRegion(text, position(cursor))
    val before = prediction(text, cursor)

    assertEquals(expected?.let { before.copy(text = it, cursorPosition = position(column)) }, handler.predictBackspace(before))
    assertEquals(prediction(text, cursor), before)
  }

  @Test
  fun `move the predicted editable end through consecutive edits`() {
    handler.initializeRegion("abcdTAIL", position(4))
    val inserted = requireNotNull(handler.predictTyping(prediction("abcdTAIL", 2), "XY"))
    assertEquals(prediction("abXYcdTAIL", 4), inserted)
    val deleted = requireNotNull(handler.predictBackspace(inserted))
    assertEquals(prediction("abXcdTAIL", 3), deleted)

    assertEquals(prediction("abXcdQAIL", 6), handler.predictTyping(deleted.copy(cursorPosition = position(5)), "Q"))
    assertEquals(prediction("abXcdQZIL", 7), handler.predictTyping(prediction("abXcdQAIL", 6), "Z"))
  }

  @ParameterizedTest
  @ValueSource(strings = ["", "abcd", "ab  tail"])
  fun `Enter marks a transition and keeps the logical cursor`(text: String) {
    val before = prediction(text, minOf(2, text.length))
    handler.initializeRegion(text, position(text.length))

    assertEquals(before.copy(text = "$text\n"), handler.predictEnter(before))
    assertEquals(prediction(text, minOf(2, text.length)), before)
    assertEquals(prediction("aXcd", 2), handler.predictTyping(prediction("abcd", 1), "X"))
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("realEdits")
  fun `learn the editable end from real changes`(
    name: String, oldText: String, oldCursor: Int, text: String, cursor: Int, editableEnd: Int,
  ) {
    for (probe in listOf(editableEnd - 1, editableEnd).filter { it >= 0 }) {
      val handler = PrimaryBufferTypeAheadHandler()
      val region = handler.initializeRegion(oldText, position(oldCursor))
      handler.onRealStateUpdated(realState(region, oldText, oldCursor))
      handler.onRealStateUpdated(realState(region, text, cursor))
      assertEquals(region, handler.initializeRegion(text, position(cursor)))

      val expected = if (probe < editableEnd) text.take(probe) + "X" + text.drop(probe)
      else text.take(probe) + "X" + text.drop(probe + 1)
      assertEquals(prediction(expected, probe + 1), handler.predictTyping(prediction(text, probe), "X"), "Column $probe")
    }
  }

  @Test
  fun `real updates leave the pending editable end unchanged`() {
    val region = handler.initializeRegion("abcdTAIL", position(4))
    val inserted = requireNotNull(handler.predictTyping(prediction("abcdTAIL", 2), "XY"))
    handler.onRealStateUpdated(realState(region, "abcdTAIL", 4))
    handler.onRealStateUpdated(realState(region, "abTAIL", 2))

    assertEquals(prediction("abXYcQdTAIL", 6), handler.predictTyping(inserted.copy(cursorPosition = position(5)), "Q"))
    handler.initializeRegion("abTAIL", position(2))
    assertEquals(prediction("abQAIL", 3), handler.predictTyping(prediction("abTAIL", 2), "Q"))
  }

  @ParameterizedTest
  @ValueSource(strings = ["text", "cursor", "line", "missing", "cursor outside"])
  fun `reset the editable end when initialization does not match the real state`(difference: String) {
    val region = handler.initializeRegion("abcdTAIL", position(4))
    val real = realState(region, "abcdTAIL", 2)
    handler.onRealStateUpdated(real)
    val initial = when (difference) {
      "text" -> prediction("abXYTAIL", 2)
      "cursor" -> prediction("abcdTAIL", 1)
      "line" -> prediction("abcdTAIL", 2).copy(startPosition = position(0, LINE + 1), cursorPosition = position(2, LINE + 1))
      "missing" -> {
        handler.onRealStateUpdated(real.copy(isLinePresent = false))
        prediction("abcdTAIL", 2)
      }
      "cursor outside" -> {
        handler.onRealStateUpdated(real.copy(cursorPosition = position(2, LINE + 1)))
        prediction("abcdTAIL", 2)
      }
      else -> error(difference)
    }
    assertEquals(TerminalTypeAheadRegion(initial.startPosition, null), handler.initializeRegion(initial.text, initial.cursorPosition))
    val column = initial.cursorPosition.columnIndex
    val expectedText = initial.text.take(column) + "X" + initial.text.drop(column + 1)
    assertEquals(initial.copy(text = expectedText, cursorPosition = initial.cursorPosition.copy(columnIndex = column + 1)),
                 handler.predictTyping(initial, "X"))
  }

  @Test
  fun `reuse real evidence when omitted spaces are padded to the cursor`() {
    val region = handler.initializeRegion("ab  ", position(4))
    handler.onRealStateUpdated(realState(region, "ab  ", 4))
    handler.initializeRegion("ab", position(4))

    assertEquals(prediction("abX  ", 3), handler.predictTyping(prediction("ab  ", 2), "X"))
  }

  @Test
  fun `discard predicted evidence when a new region starts without real output`() {
    handler.initializeRegion("abcdTAIL", position(4))
    handler.predictTyping(prediction("abcdTAIL", 2), "XY")
    handler.initializeRegion("abcdTAIL", position(2))

    assertEquals(prediction("abXdTAIL", 3), handler.predictTyping(prediction("abcdTAIL", 2), "X"))
  }

  @ParameterizedTest
  @ValueSource(strings = ["\n", "\t", "\u0000", "\u007f", "\u0085"])
  fun `rejected input preserves the model and the editable end`(input: String): Unit = timeoutRunBlocking {
    val model = TerminalTestUtil.createOutputModel()
    withContext(Dispatchers.EDT) {
      model.updateContent(0, outputPattern("before\nab<cursor>cdTAIL\nafter"))
    }
    val before = model.dumpState()
    handler.initializeRegion("abcdTAIL", position(4))
    val state = prediction("abcdTAIL", 2)

    assertNull(handler.predictTyping(state, "X${input}Y"))
    assertEquals(before, model.dumpState())
    assertEquals(prediction("abcdTAIL", 2), state)
    assertEquals(prediction("abXcdTAIL", 3), handler.predictTyping(state, "X"))
  }

  @Test
  fun `reject invalid cursor coordinates without changing the editable end`() {
    handler.initializeRegion("abcdTAIL", position(4))
    val before = prediction("abcdTAIL", 2)
    for (invalid in listOf(
      before.copy(cursorPosition = position(-1)),
      before.copy(cursorPosition = position(2, LINE + 1)),
      prediction("a🙂b", 2),
    )) {
      assertNull(handler.predictTyping(invalid, "X"))
      assertNull(handler.predictBackspace(invalid))
    }
    assertNull(handler.predictBackspace(before.copy(cursorPosition = position(0))))
    assertEquals(prediction("abXcdTAIL", 3), handler.predictTyping(before, "X"))
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("modelUpdates")
  fun `prepare and apply a local replacement`(
    name: String, before: String, text: String, column: Int, length: Int, after: String,
  ): Unit = timeoutRunBlocking {
    val model = TerminalTestUtil.createOutputModel()
    withContext(Dispatchers.EDT) {
      model.updateContent(0, outputPattern(before))
      model.updateScreenTopPosition(1, 0)
    }
    val snapshot = model.dumpState()
    handler.initializeRegion("abcd", position(4, 1))
    val prediction = prediction(text, column).copy(startPosition = position(0, 1), cursorPosition = position(column, 1))
    val update = handler.prepareModelUpdate(prediction, model)

    assertEquals(TerminalOffset.of(7), update.offset)
    assertEquals(length, update.length)
    assertEquals(text, update.text)
    assertEquals(if (text.endsWith('\n')) position(0, 2) else position(column, 1), update.cursorPosition)
    assertEquals(snapshot, model.dumpState())
    assertEquals(update, handler.prepareModelUpdate(prediction, model))
    applyUpdate(model, update)
    model.assertMatches(outputPattern(after))
    assertEquals(TerminalOffset.of(7), model.screenTopOffset)
    assertEquals(prediction("abXcd", 3), handler.predictTyping(prediction("abcd", 2), "X"))
  }

  @Test
  fun `prepare an update for an empty model`(): Unit = timeoutRunBlocking {
    val model = TerminalTestUtil.createOutputModel()
    val before = model.dumpState()
    handler.initializeRegion("", position(0, 0))
    val typed = requireNotNull(handler.predictTyping(prediction("", 0).copy(startPosition = position(0, 0),
                                                                          cursorPosition = position(0, 0)), "hi"))
    val update = handler.prepareModelUpdate(typed, model)

    assertEquals(TerminalOffset.ZERO, update.offset)
    assertEquals(0, update.length)
    assertEquals(emptyList<Any>(), update.styles)
    assertEquals(before, model.dumpState())
    applyUpdate(model, update)
    model.assertMatches(outputPattern("hi<cursor>"))
  }

  @Test
  fun `resolve absolute coordinates after scrollback trimming`(): Unit = timeoutRunBlocking {
    val model = TerminalTestUtil.createOutputModel(maxLength = 13)
    withContext(Dispatchers.EDT) {
      model.updateContent(0, "old\nkeep\nabcd\nend")
      model.updateCursorPosition(2, 2)
      model.updateScreenTopPosition(2, 0)
    }
    assertEquals(1L, model.trimmedLinesCount)
    assertEquals(4L, model.trimmedCharsCount)
    handler.initializeRegion("abcd", position(2, 2))
    val state = TerminalTypeAheadPrediction(23, 7, position(2, 2), "XY", position(4, 2))
    val before = model.dumpState()
    val update = handler.prepareModelUpdate(state, model)

    assertEquals(TerminalOffset.of(11), update.offset)
    assertEquals(2, update.length)
    assertEquals(before, model.dumpState())
    applyUpdate(model, update)
    model.assertMatches(outputPattern("keep\nabXY<cursor>\nend"))
    assertEquals(TerminalOffset.of(9), model.screenTopOffset)
  }

  private suspend fun applyUpdate(model: MutableTerminalOutputModel, update: TerminalTypeAheadModelUpdate) {
    withContext(Dispatchers.EDT) {
      model.replaceContent(update.offset, update.length, update.text, update.styles)
      model.updateCursorPosition(update.cursorPosition.lineIndex, update.cursorPosition.columnIndex)
    }
  }

  companion object {
    private const val LINE: Long = 4_294_967_296L

    private fun position(column: Int, line: Long = LINE): TerminalLogicalPosition = TerminalLogicalPosition(line, column)

    private fun prediction(text: String, cursor: Int): TerminalTypeAheadPrediction =
      TerminalTypeAheadPrediction(23, 7, position(0), text, position(cursor))

    private fun realState(region: TerminalTypeAheadRegion, text: String, cursor: Int): TerminalTypeAheadRealState =
      TerminalTypeAheadRealState(region, text, emptyList(), emptyList(), position(cursor), hasLineBreak = false, isLinePresent = true)

    @JvmStatic
    private fun typingCases(): List<Arguments> = listOf(
      Arguments.of("empty buffer", "", 0, 0, "xy", "xy"),
      Arguments.of("insert at start", "abcdTAIL", 4, 0, "XY", "XYabcdTAIL"),
      Arguments.of("insert inside input", "abcdTAIL", 4, 2, "XY", "abXYcdTAIL"),
      Arguments.of("overwrite at editable end", "abcdTAIL", 4, 4, "XY", "abcdXYIL"),
      Arguments.of("overwrite beyond editable end", "abcdTAIL", 2, 5, "XY", "abcdTXYL"),
      Arguments.of("append at text end", "abcd", 4, 4, "XY", "abcdXY"),
      Arguments.of("extend past suffix", "abTAIL", 2, 2, "123456", "ab123456"),
      Arguments.of("pad omitted cells", "ab", 4, 4, "X", "ab  X"),
      Arguments.of("empty input keeps omitted cells", "ab", 4, 4, "", "ab"),
      Arguments.of("retain spaces before a suffix", "ab  tail", 2, 2, "X", "abX tail"),
      Arguments.of("retain a typed space", "ab  ", 2, 2, " ", "ab  "),
      Arguments.of("insert a surrogate pair", "abcd", 4, 2, "🙂", "ab🙂cd"),
      Arguments.of("overwrite half a surrogate pair", "a🙂b", 1, 1, "X", "aX b"),
    )

    @JvmStatic
    private fun backspaceCases(): List<Arguments> = listOf(
      Arguments.of("empty buffer", "", 0, null, 0),
      Arguments.of("left boundary", "abcd", 0, null, 0),
      Arguments.of("only character", "x", 1, "", 0),
      Arguments.of("middle", "abcd", 2, "acd", 1),
      Arguments.of("end", "abcd", 4, "abc", 3),
      Arguments.of("omitted spaces", "ab", 4, "ab ", 3),
      Arguments.of("surrogate pair", "a🙂b", 3, "ab", 1),
    )

    @JvmStatic
    private fun realEdits(): List<Arguments> = listOf(
      Arguments.of("unchanged empty line", "", 0, "", 0, 0),
      Arguments.of("remove all input", "abc", 3, "", 0, 0),
      Arguments.of("inserted input", "abcdTAIL", 4, "abXYcdTAIL", 6, 6),
      Arguments.of("growth without cursor movement", "abTAIL", 2, "abLONGTAIL", 2, 2),
      Arguments.of("growth limited by cursor movement", "abTAIL", 2, "abXYZTAIL", 3, 3),
      Arguments.of("cursor moves forward", "abcdTAIL", 2, "abcdTAIL", 4, 4),
      Arguments.of("cursor moves backward", "abcdTAIL", 4, "abcdTAIL", 2, 4),
      Arguments.of("delete inside input", "abcdTAIL", 4, "abdTAIL", 2, 3),
      Arguments.of("delete in suffix", "abTAIL", 2, "abTA", 2, 2),
      Arguments.of("repeated characters", "aaaaTAIL", 4, "aaaTAIL", 2, 3),
      Arguments.of("erased trailing cells", "abc", 3, "ab   ", 2, 2),
      Arguments.of("accepted space", "abc", 3, "abc  ", 4, 4),
    )

    @JvmStatic
    private fun modelUpdates(): List<Arguments> = listOf(
      Arguments.of("replace the whole line", "before\nab<cursor>cd\nafter", "abXYcd", 4, 4, "before\nabXY<cursor>cd\nafter"),
      Arguments.of("reuse the existing separator", "before\nab<cursor>cd\nafter", "abcd\n", 2, 5, "before\nabcd\n<cursor>after"),
      Arguments.of("append a separator", "before\nab<cursor>cd", "abcd\n", 2, 4, "before\nabcd\n<cursor>"),
      Arguments.of("empty line", "before\n<cursor>\nafter", "X", 1, 0, "before\nX<cursor>\nafter"),
      Arguments.of("Enter on an empty line", "before\n<cursor>\nafter", "\n", 0, 1, "before\n\n<cursor>after"),
      Arguments.of("Enter on the empty last line", "before\n<cursor>", "\n", 0, 0, "before\n\n<cursor>"),
      Arguments.of("clip styles and keep neighboring links",
                   "<a href='https://before.test'>before</a>\n<s1>ab</s1><s2>cd</s2><cursor>\n<a href='https://after.test'>after</a>",
                   "a", 1, 4,
                   "<a href='https://before.test'>before</a>\n<s1>a</s1><cursor>\n<a href='https://after.test'>after</a>"),
      Arguments.of("do not extend styles over new text", "before\n<s1>ab</s1><cursor>", "abcd", 4, 2,
                   "before\n<s1>ab</s1>cd<cursor>"),
    )
  }
}
