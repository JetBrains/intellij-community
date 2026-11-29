// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmName("LogicalPositionAssertions")
@file:Suppress("SuspiciousPackagePrivateAccess")

package com.intellij.openapi.editor.impl.view

import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.LogicalPosition
import com.intellij.openapi.editor.ex.DocumentEx
import com.intellij.openapi.editor.impl.EditorViewAccessor
import org.junit.jupiter.api.Assertions.assertEquals

/**
 * Checks that [editor] converts each offset and each logical position of its document text as a new index does.
 */
fun assertLogicalPositionsMatchText(editor: Editor) {
  val text = (editor.document as DocumentEx).documentText
  val tabSize = EditorViewAccessor.getView(editor).tabSize
  val expected = LogicalPositionIndex(text, tabSize)
  for (offset in 0..text.length()) {
    val expectedPosition = expected.offsetToLogicalPosition(offset)
    assertEquals(expectedPosition, editor.offsetToLogicalPosition(offset), "offset $offset")
  }
  for (line in 0 until text.lineCount()) {
    val lineLength = text.lineEndOffset(line) - text.lineStartOffset(line)
    for (column in 0..lineLength * tabSize + 1) {
      val position = LogicalPosition(line, column)
      val expectedOffset = expected.logicalPositionToOffset(position)
      assertEquals(expectedOffset, editor.logicalPositionToOffset(position), "position $position")
    }
  }
}
