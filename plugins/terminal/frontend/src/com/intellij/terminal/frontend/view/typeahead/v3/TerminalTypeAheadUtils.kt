// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.frontend.view.typeahead.v3

// @spec community/plugins/terminal/openspec/specs/typeahead/spec.md

import com.intellij.terminal.frontend.view.typeahead.TerminalLogicalPosition
import com.intellij.terminal.frontend.view.typeahead.findLineStartOffset
import com.intellij.terminal.frontend.view.typeahead.logicalPositionToOffset
import org.jetbrains.plugins.terminal.block.output.TextStyleAdapter
import org.jetbrains.plugins.terminal.session.impl.StyleRange
import org.jetbrains.plugins.terminal.session.impl.TerminalContentUpdatedEvent
import org.jetbrains.plugins.terminal.session.impl.dto.Osc8HyperlinkDto
import org.jetbrains.plugins.terminal.session.impl.dto.StyleRangeDto
import org.jetbrains.plugins.terminal.session.impl.dto.toDto
import org.jetbrains.plugins.terminal.view.TerminalLineIndex
import org.jetbrains.plugins.terminal.view.TerminalOffset
import org.jetbrains.plugins.terminal.view.TerminalOutputModel

/** Removes trailing ASCII spaces after [cursorOffset], retaining spaces before the cursor. */
internal fun String.trimTrailingSpacesAfterCursor(cursorOffset: Int): String {
  var endOffset = length
  while (endOffset > cursorOffset && this[endOffset - 1] == ' ') endOffset--
  return substring(0, endOffset)
}

/** Prepares a local replacement. The caller applies it before the source model changes. */
internal fun prepareTypeAheadModelUpdate(
  prediction: TerminalTypeAheadPrediction,
  model: TerminalOutputModel,
  rightBorder: Int?,
): TerminalTypeAheadModelUpdate {
  val lineIndex = TerminalLineIndex.of(prediction.startPosition.lineIndex)
  val lineStart = model.getStartOfLine(lineIndex)
  val lineEnd = model.getEndOfLine(lineIndex)
  val hasLineBreak = prediction.text.endsWith('\n')
  val replaceOffset = lineStart + prediction.startPosition.columnIndex.toLong()
  val replaceEndOffset = if (rightBorder != null) {
    (lineStart + rightBorder.toLong()).coerceAtMost(lineEnd)
  }
  else if (hasLineBreak && lineIndex < model.lastLineIndex) {
    model.getStartOfLine(lineIndex + 1)
  }
  else {
    lineEnd
  }
  val textLength = prediction.text.length - if (hasLineBreak) 1 else 0
  return TerminalTypeAheadModelUpdate(
    offset = replaceOffset,
    length = (replaceEndOffset - replaceOffset).toInt(),
    text = prediction.text,
    styles = model.getStylesInRange(replaceOffset, minOf(replaceEndOffset, lineEnd, replaceOffset + textLength.toLong())),
    cursorPosition = if (hasLineBreak) TerminalLogicalPosition(prediction.startPosition.lineIndex + 1, 0) else prediction.cursorPosition,
  )
}

/** Prepares an event that restores the real region and cursor without changing the model. */
internal fun prepareRealLineRestore(
  state: TerminalTypeAheadRealState,
  model: TerminalOutputModel,
): TerminalContentUpdatedEvent {
  val lineIndex = TerminalLineIndex.of(state.region.startPosition.lineIndex)
  val lineStart = model.getStartOfLine(lineIndex)
  val lineEnd = model.getEndOfLine(lineIndex)
  val replaceEnd = if (state.region.endColumn != null) {
    (lineStart + state.region.endColumn.toLong()).coerceAtMost(lineEnd)
  }
  else if (!state.hasLineBreak && lineIndex < model.lastLineIndex) {
    model.getStartOfLine(lineIndex + 1)
  }
  else {
    lineEnd
  }
  val screenTopLine = model.getLineByOffset(model.screenTopOffset)
  return TerminalContentUpdatedEvent(
    text = model.getText(lineStart, model.endOffset).toString(),
    styles = model.getStylesInRange(lineStart, model.endOffset).map { it.toDto() },
    osc8Hyperlinks = model.getHyperlinksInRange(lineStart, model.endOffset),
    startLineLogicalIndex = state.region.startPosition.lineIndex,
    cursorLogicalLineIndex = state.cursorPosition.lineIndex,
    cursorColumnIndex = state.cursorPosition.columnIndex,
    screenTopLogicalLineIndex = screenTopLine.toAbsolute(),
    screenTopColumnIndex = (model.screenTopOffset - model.getStartOfLine(screenTopLine)).toInt(),
  ).replaceText(state.region.startPosition.columnIndex, (replaceEnd - lineStart).toInt(), state.text, state.styles, state.hyperlinks)
}

/** Returns the real region after the content update, with style and hyperlink offsets relative to the region. */
internal fun updateRealState(
  state: TerminalTypeAheadRealState,
  event: TerminalContentUpdatedEvent,
): TerminalTypeAheadRealState {
  val cursorPosition = TerminalLogicalPosition(event.cursorLogicalLineIndex, event.cursorColumnIndex)
  val relativeLineIndex = state.region.startPosition.lineIndex - event.startLineLogicalIndex
  if (relativeLineIndex < 0) {
    return state.copy(hasLineBreak = true, isLinePresent = true).withCursorPosition(cursorPosition)
  }

  val lineStart = event.findLineStartOffset(relativeLineIndex)
  if (lineStart == null) {
    return state.copy(
      text = "",
      styles = emptyList(),
      hyperlinks = emptyList(),
      hasLineBreak = false,
      isLinePresent = false,
    ).withCursorPosition(cursorPosition)
  }
  val lineBreak = event.text.indexOf('\n', lineStart)
  val lineEnd = if (lineBreak == -1) event.text.length else lineBreak
  val startOffset = lineStart + minOf(state.region.startPosition.columnIndex, lineEnd - lineStart)
  val endOffset = if (state.region.endColumn != null) {
    lineStart + minOf(state.region.endColumn, lineEnd - lineStart)
  }
  else {
    lineEnd
  }
  return state.copy(
    text = event.text.substring(startOffset, endOffset),
    styles = event.styles.mapNotNull { style ->
      val start = maxOf(style.startOffset, startOffset.toLong())
      val end = minOf(style.endOffset, endOffset.toLong())
      if (start < end) style.copy(startOffset = start - startOffset, endOffset = end - startOffset) else null
    },
    hyperlinks = event.osc8Hyperlinks.mapNotNull { link ->
      val start = maxOf(link.startOffset, startOffset.toLong())
      val end = minOf(link.endOffset, endOffset.toLong())
      if (start < end) link.copy(startOffset = start - startOffset, endOffset = end - startOffset) else null
    },
    hasLineBreak = lineBreak != -1,
    isLinePresent = true,
  ).withCursorPosition(cursorPosition)
}

/** Returns a state with the cursor and any spaces required before it on the tracked line. */
internal fun TerminalTypeAheadRealState.withCursorPosition(position: TerminalLogicalPosition): TerminalTypeAheadRealState {
  val cursorColumn = minOf(position.columnIndex, region.endColumn ?: position.columnIndex)
  return copy(
    text = if (isLinePresent && position.lineIndex == region.startPosition.lineIndex) {
      text.padEnd((cursorColumn - region.startPosition.columnIndex).coerceAtLeast(0))
    }
    else text,
    cursorPosition = position,
    hasLineBreak = hasLineBreak || position.lineIndex > region.startPosition.lineIndex,
  )
}

/** Prepares a content event that keeps the prediction visible without changing the model. */
internal fun preserveShownPrediction(
  event: TerminalContentUpdatedEvent,
  prediction: TerminalTypeAheadPrediction,
  model: TerminalOutputModel,
  rightBorder: Int?,
): TerminalContentUpdatedEvent {
  val hasLineBreak = prediction.text.endsWith('\n')
  val cursorPosition = if (hasLineBreak) {
    TerminalLogicalPosition(prediction.startPosition.lineIndex + 1, 0)
  }
  else {
    prediction.cursorPosition
  }
  val displayEvent = event.copy(
    cursorLogicalLineIndex = cursorPosition.lineIndex,
    cursorColumnIndex = cursorPosition.columnIndex,
  )
  val relativeLineIndex = prediction.startPosition.lineIndex - event.startLineLogicalIndex
  if (relativeLineIndex < 0) return displayEvent

  val lineStart = requireNotNull(event.findLineStartOffset(relativeLineIndex))
  val lineBreak = event.text.indexOf('\n', lineStart)
  val lineEnd = if (lineBreak == -1) event.text.length else lineBreak
  val replaceStart = lineStart + minOf(prediction.startPosition.columnIndex, lineEnd - lineStart)
  val replaceEnd = if (rightBorder != null) {
    lineStart + minOf(rightBorder, lineEnd - lineStart)
  }
  else if (hasLineBreak && lineBreak != -1) {
    lineEnd + 1
  }
  else {
    lineEnd
  }
  val padding = (prediction.startPosition.columnIndex - (lineEnd - lineStart)).coerceAtLeast(0)
  val replacementText = " ".repeat(padding) + prediction.text
  val shownStart = model.logicalPositionToOffset(prediction.startPosition)
  val shownTextLength = prediction.text.length - if (hasLineBreak) 1 else 0
  val shownStyles = model.getStylesInRange(shownStart, shownStart + shownTextLength.toLong()).map { style ->
    style.toDto().copy(
      startOffset = style.startOffset + padding,
      endOffset = style.endOffset + padding,
    )
  }
  return displayEvent.replaceText(replaceStart, replaceEnd, replacementText, shownStyles)
}

/** Clips existing styles to the range and returns offsets relative to [startOffset]. */
internal fun TerminalOutputModel.getStylesInRange(startOffset: TerminalOffset, endOffset: TerminalOffset): List<StyleRange> {
  if (startOffset >= endOffset) return emptyList()

  val documentStartOffset = (startOffset - this.startOffset).toInt()
  val documentEndOffset = (endOffset - this.startOffset).toInt()
  val highlightings = getHighlightings()
  return buildList {
    for (index in highlightings.findHighlightingIndex(documentStartOffset) until highlightings.size) {
      val highlighting = highlightings[index]
      if (highlighting.startOffset >= documentEndOffset) break
      val adapter = highlighting.textAttributesProvider as? TextStyleAdapter ?: continue
      add(StyleRange(
        startOffset = (highlighting.startOffset.coerceAtLeast(documentStartOffset) - documentStartOffset).toLong(),
        endOffset = (highlighting.endOffset.coerceAtMost(documentEndOffset) - documentStartOffset).toLong(),
        style = adapter.style,
        ignoreContrastAdjustment = adapter.ignoreContrastAdjustment,
      ))
    }
  }
}

/** Clips hyperlinks to the range and returns offsets relative to [startOffset]. */
internal fun TerminalOutputModel.getHyperlinksInRange(startOffset: TerminalOffset, endOffset: TerminalOffset): List<Osc8HyperlinkDto> {
  return getOsc8Hyperlinks().mapNotNull { link ->
    val start = maxOf(link.startOffset, startOffset)
    val end = minOf(link.endOffset, endOffset)
    if (start < end) Osc8HyperlinkDto(start - startOffset, end - startOffset, link.uri) else null
  }
}

/** Replaces a text range. The offsets in [replacementStyles] and [replacementHyperlinks] are relative to [replacementText]. */
internal fun TerminalContentUpdatedEvent.replaceText(
  startOffset: Int,
  endOffset: Int,
  replacementText: String,
  replacementStyles: List<StyleRangeDto>,
  replacementHyperlinks: List<Osc8HyperlinkDto> = emptyList(),
): TerminalContentUpdatedEvent {
  val shift = replacementText.length.toLong() - (endOffset - startOffset)
  val updatedStyles = buildList {
    for (style in styles) {
      if (style.startOffset < startOffset) {
        add(style.copy(endOffset = style.endOffset.coerceAtMost(startOffset.toLong())))
      }
    }
    for (style in replacementStyles) {
      add(style.copy(
        startOffset = style.startOffset + startOffset,
        endOffset = style.endOffset + startOffset,
      ))
    }
    for (style in styles) {
      if (style.endOffset > endOffset) {
        add(style.copy(
          startOffset = style.startOffset.coerceAtLeast(endOffset.toLong()) + shift,
          endOffset = style.endOffset + shift,
        ))
      }
    }
  }
  val hyperlinks = buildList {
    for (link in osc8Hyperlinks) {
      if (link.startOffset < startOffset) {
        add(link.copy(endOffset = link.endOffset.coerceAtMost(startOffset.toLong())))
      }
    }
    for (link in replacementHyperlinks) {
      add(link.copy(startOffset = link.startOffset + startOffset, endOffset = link.endOffset + startOffset))
    }
    for (link in osc8Hyperlinks) {
      if (link.endOffset > endOffset) {
        add(link.copy(
          startOffset = link.startOffset.coerceAtLeast(endOffset.toLong()) + shift,
          endOffset = link.endOffset + shift,
        ))
      }
    }
  }
  return copy(
    text = text.replaceRange(startOffset, endOffset, replacementText),
    styles = updatedStyles,
    osc8Hyperlinks = hyperlinks,
  )
}
