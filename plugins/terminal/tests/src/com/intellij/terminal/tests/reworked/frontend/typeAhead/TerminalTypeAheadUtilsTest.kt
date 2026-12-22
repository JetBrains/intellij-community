// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.tests.reworked.frontend.typeAhead

import com.intellij.openapi.application.EDT
import com.intellij.terminal.frontend.view.typeahead.TerminalLogicalPosition
import com.intellij.terminal.frontend.view.typeahead.v3.TerminalTypeAheadModelUpdate
import com.intellij.terminal.frontend.view.typeahead.v3.TerminalTypeAheadPrediction
import com.intellij.terminal.frontend.view.typeahead.v3.TerminalTypeAheadRealState
import com.intellij.terminal.frontend.view.typeahead.v3.TerminalTypeAheadRegion
import com.intellij.terminal.frontend.view.typeahead.v3.getHyperlinksInRange
import com.intellij.terminal.frontend.view.typeahead.v3.getStylesInRange
import com.intellij.terminal.frontend.view.typeahead.v3.prepareRealLineRestore
import com.intellij.terminal.frontend.view.typeahead.v3.prepareTypeAheadModelUpdate
import com.intellij.terminal.frontend.view.typeahead.v3.preserveShownPrediction
import com.intellij.terminal.frontend.view.typeahead.v3.replaceText
import com.intellij.terminal.frontend.view.typeahead.v3.trimTrailingSpacesAfterCursor
import com.intellij.terminal.frontend.view.typeahead.v3.updateRealState
import com.intellij.terminal.frontend.view.typeahead.v3.withCursorPosition
import com.intellij.terminal.tests.reworked.util.TerminalTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.jediterm.terminal.TerminalColor
import com.jediterm.terminal.TextStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.plugins.terminal.session.impl.Osc8Hyperlink
import org.jetbrains.plugins.terminal.session.impl.StyleRange
import org.jetbrains.plugins.terminal.session.impl.TerminalContentUpdatedEvent
import org.jetbrains.plugins.terminal.session.impl.TerminalOutputModelState
import org.jetbrains.plugins.terminal.session.impl.dto.Osc8HyperlinkDto
import org.jetbrains.plugins.terminal.session.impl.dto.StyleRangeDto
import org.jetbrains.plugins.terminal.session.impl.dto.TerminalColorDto
import org.jetbrains.plugins.terminal.session.impl.dto.TextStyleDto
import org.jetbrains.plugins.terminal.view.TerminalOffset
import org.jetbrains.plugins.terminal.view.TerminalOutputModel
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource

@TestApplication
internal class TerminalTypeAheadUtilsTest {
  @ParameterizedTest(name = "{0}")
  @MethodSource("trimCases")
  fun `trimTrailingSpacesAfterCursor retains significant characters`(name: String, text: String, cursor: Int, expected: String) {
    assertEquals(expected, text.trimTrailingSpacesAfterCursor(cursor))
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("cursorCases")
  fun `withCursorPosition pads only the present tracked region`(
    name: String,
    state: TerminalTypeAheadRealState,
    cursor: TerminalLogicalPosition,
    expectedText: String,
    expectedLineBreak: Boolean,
  ) {
    assertEquals(
      state.copy(text = expectedText, cursorPosition = cursor, hasLineBreak = expectedLineBreak),
      state.withCursorPosition(cursor),
    )
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("realStateCases")
  fun `updateRealState extracts the tracked region`(
    name: String,
    state: TerminalTypeAheadRealState,
    event: TerminalContentUpdatedEvent,
    expectedText: String,
    expectedLineBreak: Boolean,
    expectedLinePresent: Boolean,
  ) {
    assertEquals(
      state.copy(
        text = expectedText,
        cursorPosition = TerminalLogicalPosition(event.cursorLogicalLineIndex, event.cursorColumnIndex),
        hasLineBreak = expectedLineBreak,
        isLinePresent = expectedLinePresent,
      ),
      updateRealState(state, event),
    )
  }

  @Test
  fun `updateRealState clips and rebases styles and hyperlinks`() {
    val state = realState(endColumn = 6)
    val event = event("top\nabcdefgh\ntail").copy(
      styles = listOf(redDto(0, 4), blueDto(4, 8), redDto(9, 12), blueDto(13, 17)),
      osc8Hyperlinks = listOf(link(0, 4), link(4, 8, OTHER_URI), link(9, 12), link(13, 17)),
    )

    assertEquals(
      state.copy(
        text = "cdef",
        styles = listOf(blueDto(0, 2), redDto(3, 4)),
        hyperlinks = listOf(link(0, 2, OTHER_URI), link(3, 4)),
        hasLineBreak = true,
      ),
      updateRealState(state, event),
    )
  }

  @Test
  fun `updateRealState clears metadata when the tracked line disappears`() {
    val state = realState().copy(styles = listOf(redDto(0, 3)), hyperlinks = listOf(link(0, 3)), hasLineBreak = true)
    val event = event("only one line").copy(cursorColumnIndex = 8)

    assertEquals(
      state.copy(text = "", styles = emptyList(), hyperlinks = emptyList(), cursorPosition = position(1, 8),
                 hasLineBreak = false, isLinePresent = false),
      updateRealState(state, event),
    )
  }

  @Test
  fun `updateRealState retains metadata when the event starts below the region`() {
    val state = realState().copy(styles = listOf(redDto(0, 3)), hyperlinks = listOf(link(0, 3)))
    val event = event("next").copy(startLineLogicalIndex = LINE + 2, cursorLogicalLineIndex = LINE + 3, cursorColumnIndex = 1)

    assertEquals(
      state.copy(cursorPosition = position(3, 1), hasLineBreak = true),
      updateRealState(state, event),
    )
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("rangeCases")
  fun `getStylesInRange clips styles and skips unstyled gaps`(
    name: String,
    start: Int,
    end: Int,
    expectedStyles: List<StyleRange>,
    expectedLinks: List<Osc8HyperlinkDto>,
  ): Unit = timeoutRunBlocking {
    val actual = withModel("abcdefghij", listOf(red(1, 4), blue(6, 9))) { model ->
      model.getStylesInRange(offset(start), offset(end))
    }
    assertEquals(expectedStyles, actual)
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("rangeCases")
  fun `getHyperlinksInRange clips links and returns relative offsets`(
    name: String,
    start: Int,
    end: Int,
    expectedStyles: List<StyleRange>,
    expectedLinks: List<Osc8HyperlinkDto>,
  ): Unit = timeoutRunBlocking {
    val actual = withModel("abcdefghij", hyperlinks = listOf(link(1, 4), link(6, 9, OTHER_URI))) { model ->
      model.getHyperlinksInRange(offset(start), offset(end))
    }
    assertEquals(expectedLinks, actual)
  }

  @Test
  fun `range helpers return no metadata for an empty model`(): Unit = timeoutRunBlocking {
    val actual = withModel("") { model ->
      model.getStylesInRange(offset(0), offset(0)) to model.getHyperlinksInRange(offset(0), offset(0))
    }
    assertEquals(emptyList<StyleRange>() to emptyList<Osc8HyperlinkDto>(), actual)
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("modelUpdateCases")
  fun `prepareTypeAheadModelUpdate calculates the replacement and cursor`(
    name: String,
    modelText: String,
    text: String,
    border: Int?,
    expectedLength: Int,
    expectedStyles: List<StyleRange>,
    expectedCursor: TerminalLogicalPosition,
  ): Unit = timeoutRunBlocking {
    val prediction = prediction(text)
    val actual = withModel(modelText, listOf(red(4, 7), blue(7, 10))) { model ->
      prepareTypeAheadModelUpdate(prediction, model, border)
    }
    assertEquals(TerminalTypeAheadModelUpdate(offset(6), expectedLength, text, expectedStyles, expectedCursor), actual)
  }

  @ParameterizedTest
  @MethodSource("emptyModelCases")
  fun `prepareTypeAheadModelUpdate inserts into an empty model`(
    text: String,
    expectedCursor: TerminalLogicalPosition,
  ): Unit = timeoutRunBlocking {
    val prediction = prediction(text).copy(startPosition = position(0, 0), cursorPosition = position(0, 0))
    val actual = withModel("") { model -> prepareTypeAheadModelUpdate(prediction, model, null) }
    assertEquals(TerminalTypeAheadModelUpdate(offset(0), 0, text, emptyList(), expectedCursor), actual)
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("restoreCases")
  fun `prepareRealLineRestore restores the region and line boundary`(
    name: String,
    modelText: String,
    state: TerminalTypeAheadRealState,
    expectedText: String,
  ): Unit = timeoutRunBlocking {
    val actual = withModel(modelText, screenTopOffset = 5) { model -> prepareRealLineRestore(state, model) }
    assertEquals(
      event(expectedText).copy(
        startLineLogicalIndex = LINE + 1,
        cursorLogicalLineIndex = state.cursorPosition.lineIndex,
        cursorColumnIndex = state.cursorPosition.columnIndex,
        screenTopLogicalLineIndex = LINE + 1,
        screenTopColumnIndex = 1,
      ),
      actual,
    )
  }

  @Test
  fun `prepareRealLineRestore retains real trailing spaces and their metadata`(): Unit = timeoutRunBlocking {
    val state = realState("r  ", endColumn = 4).copy(
      styles = listOf(blueDto(0, 1), redDto(1, 3)),
      hyperlinks = listOf(link(1, 3)),
      cursorPosition = position(1, 3),
    )
    val actual = withModel(
      "top\nabXXef\ntail",
      styles = listOf(red(4, 10), blue(11, 15)),
      hyperlinks = listOf(link(4, 10, OTHER_URI), link(11, 15)),
      screenTopOffset = 5,
    ) { model -> prepareRealLineRestore(state, model) }

    assertEquals(
      event("abr  ef\ntail").copy(
        styles = listOf(redDto(0, 2), blueDto(2, 3), redDto(3, 5), redDto(5, 7), blueDto(8, 12)),
        osc8Hyperlinks = listOf(link(0, 2, OTHER_URI), link(3, 5), link(5, 7, OTHER_URI), link(8, 12)),
        startLineLogicalIndex = LINE + 1,
        cursorColumnIndex = 3,
        screenTopLogicalLineIndex = LINE + 1,
        screenTopColumnIndex = 1,
      ),
      actual,
    )
  }

  @Test
  fun `prepareRealLineRestore restores an empty model`(): Unit = timeoutRunBlocking {
    val state = realState("").copy(region = TerminalTypeAheadRegion(position(0, 0), null), cursorPosition = position(0, 0))
    val actual = withModel("") { model -> prepareRealLineRestore(state, model) }
    assertEquals(event("").copy(cursorLogicalLineIndex = LINE, cursorColumnIndex = 0, screenTopColumnIndex = 0), actual)
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("preserveCases")
  fun `preserveShownPrediction replaces only the tracked part of an event`(
    name: String,
    event: TerminalContentUpdatedEvent,
    prediction: TerminalTypeAheadPrediction,
    border: Int?,
    expectedText: String,
    expectedCursor: TerminalLogicalPosition,
  ): Unit = timeoutRunBlocking {
    val actual = withModel("top\nabXYZ\ntail") { model -> preserveShownPrediction(event, prediction, model, border) }
    assertEquals(
      event.copy(text = expectedText, cursorLogicalLineIndex = expectedCursor.lineIndex, cursorColumnIndex = expectedCursor.columnIndex),
      actual,
    )
  }

  @Test
  fun `preserveShownPrediction pads before styles and removes speculative hyperlinks`(): Unit = timeoutRunBlocking {
    val event = event("top\na\ntail").copy(
      styles = listOf(blueDto(4, 5), blueDto(6, 10)),
      osc8Hyperlinks = listOf(link(4, 5), link(6, 10)),
    )
    val prediction = prediction("XY").copy(startPosition = position(1, 3))
    val actual = withModel("top\na  XY\ntail", styles = listOf(red(7, 8), blue(8, 9))) { model ->
      preserveShownPrediction(event, prediction, model, null)
    }

    assertEquals(
      event.copy(
        text = "top\na  XY\ntail",
        styles = listOf(blueDto(4, 5), redDto(7, 8), blueDto(8, 9), blueDto(10, 14)),
        osc8Hyperlinks = listOf(link(4, 5), link(10, 14)),
        cursorColumnIndex = 5,
      ),
      actual,
    )
  }

  @Test
  fun `preserveShownPrediction reuses styles without styling the transition`(): Unit = timeoutRunBlocking {
    val event = event("top\nabcd\ntail").copy(osc8Hyperlinks = listOf(link(4, 8), link(9, 13)))
    val actual = withModel("top\nabXY\ntail", styles = listOf(red(6, 9))) { model ->
      preserveShownPrediction(event, prediction("XY\n"), model, null)
    }
    assertEquals(
      event.copy(text = "top\nabXY\ntail", styles = listOf(redDto(6, 8)),
                 osc8Hyperlinks = listOf(link(4, 6), link(9, 13)), cursorLogicalLineIndex = LINE + 2, cursorColumnIndex = 0),
      actual,
    )
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("replacementCases")
  fun `replaceText transforms content and preserves event coordinates`(
    name: String,
    text: String,
    start: Int,
    end: Int,
    replacement: String,
    expected: String,
  ) {
    val event = event(text)
    assertEquals(event.copy(text = expected), event.replaceText(start, end, replacement, emptyList()))
    assertEquals(event(text), event)
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("replacementMetadataCases")
  fun `replaceText splits and shifts styles and hyperlinks`(
    name: String,
    replacement: String,
    expectedText: String,
    expectedTailStart: Long,
    expectedTailEnd: Long,
  ) {
    val event = event("abcdefghij").copy(
      styles = listOf(redDto(0, 2), blueDto(2, 8), redDto(8, 10)),
      osc8Hyperlinks = listOf(link(0, 2), link(2, 8, OTHER_URI), link(8, 10)),
    )
    val actual = event.replaceText(4, 6, replacement, emptyList())
    assertEquals(
      event.copy(
        text = expectedText,
        styles = listOf(redDto(0, 2), blueDto(2, 4), blueDto(expectedTailStart, expectedTailEnd),
                        redDto(expectedTailEnd, expectedTailEnd + 2)),
        osc8Hyperlinks = listOf(link(0, 2), link(2, 4, OTHER_URI), link(expectedTailStart, expectedTailEnd, OTHER_URI),
                                link(expectedTailEnd, expectedTailEnd + 2)),
      ),
      actual,
    )
  }

  @Test
  fun `replaceText replaces enclosed metadata and translates replacement offsets`() {
    val event = event("abcdefghij").copy(
      styles = listOf(redDto(0, 2), blueDto(2, 5), redDto(5, 8), blueDto(8, 10)),
      osc8Hyperlinks = listOf(link(0, 2), link(2, 5), link(5, 8), link(8, 10)),
    )
    assertEquals(
      event.copy(text = "abXYZij", styles = listOf(redDto(0, 2), redDto(3, 5), blueDto(5, 7)),
                 osc8Hyperlinks = listOf(link(0, 2), link(3, 5, OTHER_URI), link(5, 7))),
      event.replaceText(2, 8, "XYZ", listOf(redDto(1, 3)), listOf(link(1, 3, OTHER_URI))),
    )
  }

  @Test
  fun `replaceText removes all metadata with the whole text`() {
    val event = event("abc").copy(styles = listOf(redDto(0, 3)), osc8Hyperlinks = listOf(link(0, 3)))
    assertEquals(event.copy(text = "", styles = emptyList(), osc8Hyperlinks = emptyList()),
                 event.replaceText(0, 3, "", emptyList()))
  }

  @Test
  fun `replaceText splits metadata at an insertion point`() {
    val event = event("abcd").copy(styles = listOf(redDto(0, 4)), osc8Hyperlinks = listOf(link(0, 4)))
    assertEquals(
      event.copy(text = "ab🙂cd", styles = listOf(redDto(0, 2), blueDto(2, 4), redDto(4, 6)),
                 osc8Hyperlinks = listOf(link(0, 2), link(2, 4, OTHER_URI), link(4, 6))),
      event.replaceText(2, 2, "🙂", listOf(blueDto(0, 2)), listOf(link(0, 2, OTHER_URI))),
    )
  }

  private suspend fun <T> withModel(
    text: String,
    styles: List<StyleRange> = emptyList(),
    hyperlinks: List<Osc8HyperlinkDto> = emptyList(),
    screenTopOffset: Int = 0,
    action: (TerminalOutputModel) -> T,
  ): T {
    val (result, before, after) = withContext(Dispatchers.EDT) {
      val model = TerminalTestUtil.createOutputModel()
      model.restoreFromState(TerminalOutputModelState(
        text = text,
        trimmedLinesCount = LINE,
        trimmedCharsCount = OFFSET,
        firstLineTrimmedCharsCount = 0,
        cursorOffset = text.length,
        screenTopOffset = screenTopOffset,
        highlightings = styles.map { it.copy(startOffset = it.startOffset + OFFSET, endOffset = it.endOffset + OFFSET) },
        osc8Hyperlinks = hyperlinks.map { Osc8Hyperlink(it.startOffset + OFFSET, it.endOffset + OFFSET, it.uri) },
      ))
      val before = model.dumpState() to model.modificationStamp
      val result = action(model)
      Triple(result, before, model.dumpState() to model.modificationStamp)
    }
    assertEquals(before, after, "The helper must leave the model unchanged")
    return result
  }

  companion object {
    private const val LINE = 3_000_000_000L
    private const val OFFSET = 4_000_000_000L
    private const val URI = "https://example.com/a?q=hello%20world#part"
    private const val OTHER_URI = "file:///tmp/test.txt"
    private val RED = TextStyle(TerminalColor(1), null)
    private val BLUE = TextStyle(TerminalColor(4), null)
    private val RED_DTO = TextStyleDto(TerminalColorDto(1, null), null, emptyList())
    private val BLUE_DTO = TextStyleDto(TerminalColorDto(4, null), null, emptyList())

    private fun position(line: Int, column: Int): TerminalLogicalPosition = TerminalLogicalPosition(LINE + line, column)
    private fun offset(relative: Int): TerminalOffset = TerminalOffset.of(OFFSET + relative)
    private fun red(start: Long, end: Long): StyleRange = StyleRange(start, end, RED, ignoreContrastAdjustment = false)
    private fun blue(start: Long, end: Long): StyleRange = StyleRange(start, end, BLUE, ignoreContrastAdjustment = true)
    private fun redDto(start: Long, end: Long): StyleRangeDto = StyleRangeDto(start, end, RED_DTO, ignoreContrastAdjustment = false)
    private fun blueDto(start: Long, end: Long): StyleRangeDto = StyleRangeDto(start, end, BLUE_DTO, ignoreContrastAdjustment = true)
    private fun link(start: Long, end: Long, uri: String = URI): Osc8HyperlinkDto = Osc8HyperlinkDto(start, end, uri)

    private fun prediction(text: String): TerminalTypeAheadPrediction =
      TerminalTypeAheadPrediction(1, 2, position(1, 2), text, position(1, 5))

    private fun realState(text: String = "old", endColumn: Int? = null): TerminalTypeAheadRealState = TerminalTypeAheadRealState(
      region = TerminalTypeAheadRegion(position(1, 2), endColumn),
      text = text,
      styles = emptyList(),
      hyperlinks = emptyList(),
      cursorPosition = position(1, 2),
      hasLineBreak = false,
      isLinePresent = true,
    )

    private fun event(text: String): TerminalContentUpdatedEvent = TerminalContentUpdatedEvent(
      text = text,
      styles = emptyList(),
      startLineLogicalIndex = LINE,
      cursorLogicalLineIndex = LINE + 1,
      cursorColumnIndex = 2,
      screenTopLogicalLineIndex = LINE,
      screenTopColumnIndex = 1,
    )

    @JvmStatic
    private fun trimCases(): List<Arguments> = listOf(
      Arguments.of("empty", "", 0, ""),
      Arguments.of("no trailing spaces", "abc", 1, "abc"),
      Arguments.of("all spaces", "   ", 0, ""),
      Arguments.of("cursor inside spaces", "   ", 2, "  "),
      Arguments.of("cursor at end", "ab  ", 4, "ab  "),
      Arguments.of("cursor before tail", "ab   ", 2, "ab"),
      Arguments.of("cursor inside tail", "ab   ", 3, "ab "),
      Arguments.of("cursor at start", "ab   ", 0, "ab"),
      Arguments.of("cursor beyond text", "ab  ", 8, "ab  "),
      Arguments.of("maximum cursor", "ab  ", Int.MAX_VALUE, "ab  "),
      Arguments.of("non-space suffix", "ab  c  ", 2, "ab  c"),
      Arguments.of("tab", "ab\t  ", 0, "ab\t"),
      Arguments.of("newline", "ab \n  ", 0, "ab \n"),
      Arguments.of("carriage return", "ab\r  ", 0, "ab\r"),
      Arguments.of("nonbreaking space", "ab\u00a0  ", 0, "ab\u00a0"),
      Arguments.of("Unicode", "я🙂  ", 3, "я🙂"),
    )

    @JvmStatic
    private fun cursorCases(): List<Arguments> = listOf(
      Arguments.of("pad an empty region", realState(""), position(1, 5), "   ", false),
      Arguments.of("pad after text", realState("a"), position(1, 6), "a   ", false),
      Arguments.of("cursor at text end", realState("abc"), position(1, 5), "abc", false),
      Arguments.of("cursor inside text", realState("abc"), position(1, 3), "abc", false),
      Arguments.of("cursor before region", realState("abc"), position(1, 0), "abc", false),
      Arguments.of("hard border", realState("a", 5), position(1, Int.MAX_VALUE), "a  ", false),
      Arguments.of("zero width", realState("", 2), position(1, 9), "", false),
      Arguments.of("earlier line", realState("a"), position(0, 8), "a", false),
      Arguments.of("later line", realState("a"), position(2, 8), "a", true),
      Arguments.of("existing separator", realState("a").copy(hasLineBreak = true), position(1, 3), "a", true),
      Arguments.of("missing line", realState("").copy(isLinePresent = false), position(1, 8), "", false),
      Arguments.of("UTF-16 columns", realState("🙂"), position(1, 5), "🙂 ", false),
    )

    @JvmStatic
    private fun realStateCases(): List<Arguments> = listOf(
      Arguments.of("middle line", realState(), event("top\nabcdef\ntail"), "cdef", true, true),
      Arguments.of("last line", realState(), event("top\nabcdef"), "cdef", false, true),
      Arguments.of("bounded region", realState(endColumn = 4), event("top\nabcdef\ntail"), "cd", true, true),
      Arguments.of("border beyond line", realState(endColumn = 20), event("top\nabc"), "c", false, true),
      Arguments.of("start beyond line", realState(), event("top\na"), "", false, true),
      Arguments.of("zero width", realState(endColumn = 2), event("top\nabc"), "", false, true),
      Arguments.of("empty trailing line", realState(), event("top\n"), "", false, true),
      Arguments.of("empty middle line", realState(), event("top\n\ntail"), "", true, true),
      Arguments.of("removed line", realState(), event("top"), "", false, false),
      Arguments.of("empty event", realState(), event(""), "", false, false),
      Arguments.of("event starts at region", realState(), event("abcdef").copy(startLineLogicalIndex = LINE + 1), "cdef", false, true),
      Arguments.of("event starts below region", realState(), event("next").copy(startLineLogicalIndex = LINE + 2), "old", true, true),
      Arguments.of("cursor pads text", realState(), event("top\nabc").copy(cursorColumnIndex = 6), "c   ", false, true),
      Arguments.of("cursor proves separator", realState(), event("top\nabc").copy(cursorLogicalLineIndex = LINE + 2), "c", true, true),
      Arguments.of("special characters", realState(), event("top\nab🙂\tя  "), "🙂\tя  ", false, true),
    )

    @JvmStatic
    private fun rangeCases(): List<Arguments> = listOf(
      Arguments.of("whole model", 0, 10, listOf(red(1, 4), blue(6, 9)), listOf(link(1, 4), link(6, 9, OTHER_URI))),
      Arguments.of("clip both ends", 2, 8, listOf(red(0, 2), blue(4, 6)), listOf(link(0, 2), link(4, 6, OTHER_URI))),
      Arguments.of("inside a range", 2, 3, listOf(red(0, 1)), listOf(link(0, 1))),
      Arguments.of("exact boundaries", 1, 4, listOf(red(0, 3)), listOf(link(0, 3))),
      Arguments.of("unstyled gap", 4, 6, emptyList<StyleRange>(), emptyList<Osc8HyperlinkDto>()),
      Arguments.of("before first range", 0, 1, emptyList<StyleRange>(), emptyList<Osc8HyperlinkDto>()),
      Arguments.of("after last range", 9, 10, emptyList<StyleRange>(), emptyList<Osc8HyperlinkDto>()),
      Arguments.of("empty range", 2, 2, emptyList<StyleRange>(), emptyList<Osc8HyperlinkDto>()),
      Arguments.of("reversed range", 8, 2, emptyList<StyleRange>(), emptyList<Osc8HyperlinkDto>()),
      Arguments.of("end of model", 10, 10, emptyList<StyleRange>(), emptyList<Osc8HyperlinkDto>()),
    )

    @JvmStatic
    private fun modelUpdateCases(): List<Arguments> = listOf(
      Arguments.of("shorter text", "top\nabcdef\ntail", "XY", null, 4, listOf(red(0, 1), blue(1, 2)), position(1, 5)),
      Arguments.of("longer text", "top\nabcdef\ntail", "XYZ123", null, 4, listOf(red(0, 1), blue(1, 4)), position(1, 5)),
      Arguments.of("empty prediction", "top\nabcdef\ntail", "", null, 4, emptyList<StyleRange>(), position(1, 5)),
      Arguments.of("replace separator", "top\nabcdef\ntail", "XY\n", null, 5, listOf(red(0, 1), blue(1, 2)), position(2, 0)),
      Arguments.of("add separator", "top\nabcdef", "XY\n", null, 4, listOf(red(0, 1), blue(1, 2)), position(2, 0)),
      Arguments.of("separator only", "top\nabcdef\ntail", "\n", null, 5, emptyList<StyleRange>(), position(2, 0)),
      Arguments.of("hard border", "top\nabcdef\ntail", "XYZ", 4, 2, listOf(red(0, 1), blue(1, 2)), position(1, 5)),
      Arguments.of("border before separator", "top\nabcdef\ntail", "XY\n", 6, 4, listOf(red(0, 1), blue(1, 2)), position(2, 0)),
      Arguments.of("border beyond end", "top\nabcdef\ntail", "XYZ123", 20, 4, listOf(red(0, 1), blue(1, 4)), position(1, 5)),
      Arguments.of("zero width", "top\nabcdef\ntail", "X", 2, 0, emptyList<StyleRange>(), position(1, 5)),
      Arguments.of("UTF-16 length", "top\nabcdef\ntail", "🙂", null, 4, listOf(red(0, 1), blue(1, 2)), position(1, 5)),
    )

    @JvmStatic
    private fun emptyModelCases(): List<Arguments> = listOf(
      Arguments.of("", position(0, 0)),
      Arguments.of("x", position(0, 0)),
      Arguments.of("\n", position(1, 0)),
      Arguments.of("🙂\n", position(1, 0)),
    )

    @JvmStatic
    private fun restoreCases(): List<Arguments> = listOf(
      Arguments.of("retain real separator", "top\nabXY\ntail", realState("r").copy(hasLineBreak = true), "abr\ntail"),
      Arguments.of("remove predicted separator", "top\nabXY\ntail", realState("r"), "abrtail"),
      Arguments.of("restore last line", "top\nabXY", realState("r"), "abr"),
      Arguments.of("bounded region", "top\nabXYef\ntail", realState("r", 4), "abref\ntail"),
      Arguments.of("border beyond end", "top\nabXY\ntail", realState("r", 20), "abr\ntail"),
      Arguments.of("empty real text", "top\nabXY", realState(""), "ab"),
      Arguments.of("zero width", "top\nabXY", realState("r", 2), "abrXY"),
      Arguments.of("special characters", "top\nabXY", realState("🙂\tя  "), "ab🙂\tя  "),
      Arguments.of("cursor outside region", "top\nabXY\ntail", realState("r").copy(cursorPosition = position(2, 3), hasLineBreak = true),
                   "abr\ntail"),
    )

    @JvmStatic
    private fun preserveCases(): List<Arguments> = listOf(
      Arguments.of("replace suffix", event("top\nabcdef\ntail"), prediction("XY"), null, "top\nabXY\ntail", position(1, 5)),
      Arguments.of("bounded region", event("top\nabcdef\ntail"), prediction("X"), 4, "top\nabXef\ntail", position(1, 5)),
      Arguments.of("border beyond end", event("top\nabcd"), prediction("X"), 20, "top\nabX", position(1, 5)),
      Arguments.of("zero width", event("top\nabcd"), prediction("X"), 2, "top\nabXcd", position(1, 5)),
      Arguments.of("replace separator", event("top\nabcd\ntail"), prediction("XY\n"), null, "top\nabXY\ntail", position(2, 0)),
      Arguments.of("add separator", event("top\nabcd"), prediction("XY\n"), null, "top\nabXY\n", position(2, 0)),
      Arguments.of("bounded transition", event("top\nabcdef\ntail"), prediction("XY\n"), 4, "top\nabXY\nef\ntail", position(2, 0)),
      Arguments.of("pad to origin", event("top\na\ntail"), prediction("XY"), null, "top\na XY\ntail", position(1, 5)),
      Arguments.of("empty prediction", event("top\nabcd\ntail"), prediction(""), null, "top\nab\ntail", position(1, 5)),
      Arguments.of("empty tracked line", event("top\n"), prediction("X"), null, "top\n  X", position(1, 5)),
      Arguments.of("event below region",
                   event("tail").copy(startLineLogicalIndex = LINE + 2),
                   prediction("XY"),
                   null,
                   "tail",
                   position(1, 5)),
      Arguments.of("transition above event", event("tail").copy(startLineLogicalIndex = LINE + 2), prediction("XY\n"), null,
                   "tail", position(2, 0)),
      Arguments.of("empty event", event("").copy(startLineLogicalIndex = LINE + 1), prediction("X"), null, "  X", position(1, 5)),
      Arguments.of("Unicode", event("top\nabcd"), prediction("🙂"), null, "top\nab🙂", position(1, 5)),
    )

    @JvmStatic
    private fun replacementCases(): List<Arguments> = listOf(
      Arguments.of("middle replacement", "abcdef", 2, 4, "XY", "abXYef"),
      Arguments.of("longer replacement", "abcdef", 2, 4, "WXYZ", "abWXYZef"),
      Arguments.of("shorter replacement", "abcdef", 2, 4, "X", "abXef"),
      Arguments.of("delete", "abcdef", 2, 4, "", "abef"),
      Arguments.of("insert at start", "abc", 0, 0, "X", "Xabc"),
      Arguments.of("insert at end", "abc", 3, 3, "X", "abcX"),
      Arguments.of("insert in middle", "abc", 1, 1, "X", "aXbc"),
      Arguments.of("whole text", "abc", 0, 3, "X", "X"),
      Arguments.of("empty input", "", 0, 0, "X", "X"),
      Arguments.of("empty replacement", "", 0, 0, "", ""),
      Arguments.of("UTF-16 pair", "a🙂b", 1, 3, "X", "aXb"),
      Arguments.of("control characters", "abc", 1, 2, "\t\n\u001b", "a\t\n\u001bc"),
    )

    @JvmStatic
    private fun replacementMetadataCases(): List<Arguments> = listOf(
      Arguments.of("grow", "XYZ", "abcdXYZghij", 7L, 9L),
      Arguments.of("shrink", "X", "abcdXghij", 5L, 7L),
      Arguments.of("same length", "XY", "abcdXYghij", 6L, 8L),
      Arguments.of("delete", "", "abcdghij", 4L, 6L),
    )
  }
}
