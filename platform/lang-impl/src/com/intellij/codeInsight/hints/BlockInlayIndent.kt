// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.hints

import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.ex.util.EditorUtil
import com.intellij.openapi.editor.impl.EditorImpl
import com.intellij.ui.paint.PaintUtil
import com.intellij.ui.scale.ScaleContext

/**
 * Returns the x of [textStartOffset] as `editor.offsetToXY(textStartOffset, false, false).x` returns it.
 * In batch mode, it returns [indentEndXWithoutMapping], with the limits of that function.
 * The text from [lineStartOffset] to [textStartOffset] must hold only spaces and tabs.
 * [lineStartOffset] is the start of a logical line.
 */
internal fun indentEndX(editor: Editor, lineStartOffset: Int, textStartOffset: Int): Int {
  if (editor.inlayModel.isInBatchMode) {
    return indentEndXWithoutMapping(editor, lineStartOffset, textStartOffset)
  }
  return editor.offsetToXY(textStartOffset, false, false).x
}

/**
 * Returns the x of [textStartOffset] as `editor.offsetToXY(textStartOffset, false, false).x` returns it.
 * Batch mode permits the call.
 * The text from [lineStartOffset] to [textStartOffset] must hold only spaces and tabs.
 * [lineStartOffset] is the start of a logical line.
 * The x is exact for a left-aligned line whose start is not folded and whose whitespace has the plain font.
 */
internal fun indentEndXWithoutMapping(editor: Editor, lineStartOffset: Int, textStartOffset: Int): Int {
  if (editor !is EditorImpl) {
    return editor.offsetToXY(textStartOffset, false, false).x
  }
  val view = editor.view
  val foldingModel = editor.foldingModel
  val text = editor.document.immutableCharSequence
  val spaceWidth = view.plainSpaceWidth
  val tabSize = view.tabSize
  val inlays = if (textStartOffset > lineStartOffset) {
    editor.inlayModel.getInlineElementsInRange(lineStartOffset, textStartOffset - 1)
  } else {
    emptyList()
  }
  val scaleContext = if (inlays.isEmpty()) null else ScaleContext.create(editor.contentComponent)
  var inlayIndex = 0
  var runStartX = if (lineStartOffset == 0) view.prefixTextWidthInPixels else 0f
  var runWidth = 0f
  var offset = lineStartOffset
  while (offset < textStartOffset) {
    while (inlayIndex < inlays.size && inlays[inlayIndex].offset < offset) {
      inlayIndex++
    }
    while (inlayIndex < inlays.size && inlays[inlayIndex].offset == offset) {
      val inlayWidth = PaintUtil.alignToInt(inlays[inlayIndex].widthInPixels.toDouble(), scaleContext!!)
      runStartX = (runStartX + runWidth + inlayWidth).toFloat()
      runWidth = 0f
      inlayIndex++
    }
    val foldRegion = foldingModel.getCollapsedRegionAtOffset(offset)
    if (foldRegion != null) {
      if (foldRegion.endOffset > textStartOffset) {
        break
      }
      val runEndX = runStartX + runWidth
      runStartX = runEndX + view.getCollapsedFoldRegionWidth(foldRegion)
      runWidth = 0f
      offset = foldRegion.endOffset
      continue
    }
    if (text[offset] == '\t') {
      runStartX = EditorUtil.nextTabStop(runStartX + runWidth, spaceWidth, tabSize)
      runWidth = 0f
    } else {
      runWidth += spaceWidth
    }
    offset++
  }
  return (view.insets.left + (runStartX + runWidth)).toInt()
}
