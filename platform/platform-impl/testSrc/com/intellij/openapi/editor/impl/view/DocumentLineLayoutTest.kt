// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("SuspiciousPackagePrivateAccess")

package com.intellij.openapi.editor.impl.view

import com.intellij.openapi.editor.ex.DocumentText
import com.intellij.openapi.editor.ex.util.EmptyEditorHighlighter
import com.intellij.openapi.editor.highlighter.EditorHighlighter
import com.intellij.openapi.editor.highlighter.HighlighterIterator
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.psi.PlainTextTokenTypes
import com.intellij.psi.tree.IElementType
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
  fun `a line with RTL text runs the bidi text callback of the snapshot`() {
    var callbackRuns = 0
    val viewSnapshot = viewSnapshotOf("x\n$RTL_LINE", rtlEnabled = true, bidiTextFoundCallback = { callbackRuns++ })

    val layout = DocumentLineLayout.create(viewSnapshot, 1, false)

    assertFalse(layout.isLtr)
    assertEquals(1, callbackRuns)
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
  fun `with RTL disabled, a line with RTL text is left to right and the callback does not run`() {
    var callbackRuns = 0
    val viewSnapshot = viewSnapshotOf(RTL_LINE, rtlEnabled = false, bidiTextFoundCallback = { callbackRuns++ })

    val layout = DocumentLineLayout.create(viewSnapshot, 0, false)

    assertTrue(layout.isLtr)
    assertEquals(0, callbackRuns)
  }
}

private fun viewSnapshotOf(
  text: String,
  rtlEnabled: Boolean,
  highlighter: EditorHighlighter = RecordingHighlighter(text),
  bidiTextFoundCallback: Runnable = Runnable {},
): EditorViewSnapshot {
  return EditorViewSnapshot(
    fontRenderContext = FontRenderContext(null, false, false),
    document = DocumentText.createText(text),
    highlighter = highlighter,
    bidiTextFoundCallback = bidiTextFoundCallback,
    tabSize = 4,
    rtlEnabled = rtlEnabled,
    caretInsideTabs = false,
    insets = EditorInsets(0, 0, 0, 0),
  )
}

/**
 * A highlighter with one plain text token for the whole text. It records the start offset of each iterator.
 */
private class RecordingHighlighter(text: CharSequence) : EmptyEditorHighlighter(TextAttributes()) {
  val iteratorStartOffsets = mutableListOf<Int>()

  init {
    setText(text)
  }

  override fun createIterator(startOffset: Int): HighlighterIterator {
    iteratorStartOffsets.add(startOffset)
    val iterator = super.createIterator(startOffset)
    return object : HighlighterIterator by iterator {
      override fun getTokenType(): IElementType = PlainTextTokenTypes.PLAIN_TEXT
    }
  }
}
