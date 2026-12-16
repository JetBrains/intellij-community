// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("SuspiciousPackagePrivateAccess")

package com.intellij.openapi.editor.impl.view

import com.intellij.openapi.application.EDT
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.impl.EditorImpl
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * Checks that the layout of a [LineChunk] takes its text attributes from the view snapshot.
 */
@TestApplication
internal class LineChunkTest {
  @Test
  fun `a chunk layout reads the highlighter of its view snapshot`(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      val factory = EditorFactory.getInstance()
      val editor = factory.createEditor(factory.createDocument("a\nbc")) as EditorImpl
      try {
        val view = editor.view
        val highlighter = RecordingHighlighter(editor.document.immutableCharSequence)
        val viewSnapshot = view.snapshotForTextLayout.withHighlighter(highlighter)
        val cache = view.textLayoutCache

        cache.getLineLayout(viewSnapshot, 1).forEachChunk {
          cache.ensureLayout(it, viewSnapshot, 1, 0)
        }

        assertEquals(listOf(2), highlighter.iteratorStartOffsets)
      } finally {
        factory.releaseEditor(editor)
      }
    }
  }
}
