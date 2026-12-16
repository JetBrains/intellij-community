// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.frontend.view.typeahead.v3

import org.jetbrains.plugins.terminal.block.output.TextStyleAdapter
import org.jetbrains.plugins.terminal.session.impl.StyleRange
import org.jetbrains.plugins.terminal.session.impl.TerminalContentUpdatedEvent
import org.jetbrains.plugins.terminal.session.impl.dto.StyleRangeDto
import org.jetbrains.plugins.terminal.view.TerminalOffset
import org.jetbrains.plugins.terminal.view.TerminalOutputModel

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

/** Replaces a text range and its styles. The [replacementStyles] offsets are relative to [replacementText]. */
internal fun TerminalContentUpdatedEvent.replaceText(
  startOffset: Int,
  endOffset: Int,
  replacementText: String,
  replacementStyles: List<StyleRangeDto>,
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
