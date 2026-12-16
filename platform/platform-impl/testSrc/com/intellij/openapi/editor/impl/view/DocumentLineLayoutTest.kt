// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("SuspiciousPackagePrivateAccess")

package com.intellij.openapi.editor.impl.view

import com.intellij.openapi.editor.ex.DocumentText
import com.intellij.openapi.editor.highlighter.EditorHighlighter
import com.intellij.testFramework.junit5.TestApplication
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.awt.font.FontRenderContext

private const val RTL_LINE = "a \u05d0\u05d1 b"

/**
 * Checks that the layout of a document line takes the document text and the bidi inputs from the view snapshot.
 */
@TestApplication
internal class DocumentLineLayoutTest {
  @Test
  fun `a line with RTL text needs bidi runs`() {
    val viewSnapshot = viewSnapshotOf("x\n$RTL_LINE", rtlEnabled = true)

    val layout = DocumentLineLayout.create(viewSnapshot, 1, false)

    assertFalse(layout.isLtr)
    assertTrue(layout.hasBidiText())
  }

  @Test
  fun `a line with RTL text reads the snapshot highlighter from the line start`() {
    val text = "x\n$RTL_LINE"
    val highlighter = RecordingHighlighter(text)
    val viewSnapshot = viewSnapshotOf(text, rtlEnabled = true, highlighter = highlighter)

    DocumentLineLayout.create(viewSnapshot, 1, false)

    assertEquals(listOf(2), highlighter.iteratorStartOffsets)
  }

  @Test
  fun `a long line has its chunks from the start, and a chunk ends at a code point boundary`() {
    val text = "x".repeat(LineBidiRun.CHUNK_CHARACTERS - 1) + "\ud83d\ude00" + "y"
    val viewSnapshot = viewSnapshotOf(text, rtlEnabled = false)
    val layout = DocumentLineLayout.create(viewSnapshot, 0, false)
    val chunks = mutableListOf<Pair<Int, Int>>()

    layout.forEachChunk {
      chunks.add(it.startOffset to it.endOffset)
    }

    val border = LineBidiRun.CHUNK_CHARACTERS - 1
    assertEquals(listOf(0 to border, border to text.length), chunks)
  }

  @Test
  fun `with RTL disabled, a line with RTL text is left to right and needs no bidi runs`() {
    val viewSnapshot = viewSnapshotOf(RTL_LINE, rtlEnabled = false)

    val layout = DocumentLineLayout.create(viewSnapshot, 0, false)

    assertTrue(layout.isLtr)
    assertFalse(layout.hasBidiText())
  }
}

private fun viewSnapshotOf(
  text: String,
  rtlEnabled: Boolean,
  highlighter: EditorHighlighter = RecordingHighlighter(text),
): EditorViewSnapshot {
  return EditorViewSnapshot(
    fontRenderContext = FontRenderContext(null, false, false),
    document = DocumentText.createText(text),
    highlighter = highlighter,
    tabSize = 4,
    rtlEnabled = rtlEnabled,
    caretInsideTabs = false,
    insets = EditorInsets(0, 0, 0, 0),
  )
}
