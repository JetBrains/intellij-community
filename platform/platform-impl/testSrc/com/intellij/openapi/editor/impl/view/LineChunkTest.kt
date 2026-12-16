// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("SuspiciousPackagePrivateAccess")

package com.intellij.openapi.editor.impl.view

import com.intellij.openapi.application.EDT
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.impl.EditorImpl
import com.intellij.openapi.editor.markup.HighlighterLayer
import com.intellij.openapi.editor.markup.HighlighterTargetArea
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.awt.Font

/**
 * Checks that the layout of a [LineChunk] takes its text attributes from the view snapshot and from its font sources.
 */
@TestApplication
internal class LineChunkTest {
  @Test
  fun `a chunk layout reads the highlighter of its view snapshot`(): Unit = withEditor("a\nbc") { editor ->
    val view = editor.view
    val highlighter = RecordingHighlighter(editor.document.immutableCharSequence)
    val viewSnapshot = view.snapshotForTextLayout.withHighlighter(highlighter)
    val cache = view.textLayoutCache

    cache.getLineLayout(viewSnapshot, 1).forEachChunk {
      cache.ensureLayout(
        it,
        viewSnapshot,
        1,
        0,
      )
    }

    assertEquals(listOf(2), highlighter.iteratorStartOffsets)
  }

  @Test
  fun `a guarded block changes no font of a chunk layout`(): Unit = withEditor("abcdef") { editor ->
    val bold = TextAttributes(
      null,
      null,
      null,
      null,
      Font.BOLD,
    )
    editor.markupModel.addRangeHighlighter(
      0,
      4,
      HighlighterLayer.ADDITIONAL_SYNTAX,
      bold,
      HighlighterTargetArea.EXACT_RANGE,
    )
    editor.document.createGuardedBlock(1, 3)
    val view = editor.view
    val viewSnapshot = view.snapshotForTextLayout
    val cache = view.textLayoutCache
    var fragmentCount = 0

    cache.getLineLayout(viewSnapshot, 0).forEachChunk {
      val fragments = cache.ensureLayout(
        it,
        viewSnapshot,
        0,
        0,
      )
      fragmentCount += fragments.size
    }

    assertEquals(2, fragmentCount, "The bold text and the plain text must make one fragment each")
  }

  /**
   * Runs [test] on the EDT with a new editor of [text].
   */
  private fun withEditor(text: String, test: (EditorImpl) -> Unit): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      val factory = EditorFactory.getInstance()
      val document = factory.createDocument(text)
      val editor = factory.createEditor(document) as EditorImpl
      try {
        test(editor)
      } finally {
        factory.releaseEditor(editor)
      }
    }
  }
}
