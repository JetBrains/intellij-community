// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("SuspiciousPackagePrivateAccess")

package com.intellij.openapi.editor.impl.view

import com.intellij.openapi.application.EDT
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.ex.MarkupModelEx
import com.intellij.openapi.editor.impl.EditorFilteringMarkupModelEx
import com.intellij.openapi.editor.impl.EditorImpl
import com.intellij.openapi.editor.markup.HighlighterTargetArea
import com.intellij.openapi.editor.markup.MarkupEditorFilter
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.util.ui.UIUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import java.awt.Font

@TestApplication
internal class HiddenHighlighterLayoutTest {
  @Test
  fun `a bold highlighter that the editor filter hides keeps the text layout`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    withEditor { editor ->
      val layout = layOutFirstLine(editor)
      addBoldHighlighter(editor, MarkupEditorFilter { false })
      removeAllHighlighters(editor)
      assertSame(layout, editor.view.textLayoutCache.getCachedLineLayout(0))
    }
  }

  @Test
  fun `a shown bold highlighter lays out the text again`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    withEditor { editor ->
      val layout = layOutFirstLine(editor)
      addBoldHighlighter(editor, MarkupEditorFilter.EMPTY)
      assertNotSame(layout, editor.view.textLayoutCache.getCachedLineLayout(0))
    }
  }

  @Test
  fun `a bold highlighter that the editor filter hides lays out the text again when it comes off the EDT`(): Unit = timeoutRunBlocking {
    val factory = EditorFactory.getInstance()
    val editor = withContext(Dispatchers.EDT) {
      factory.createEditor(factory.createDocument(TEXT)) as EditorImpl
    }
    try {
      val layout = withContext(Dispatchers.EDT) {
        layOutFirstLine(editor)
      }
      withContext(Dispatchers.Default) {
        addBoldHighlighter(editor, MarkupEditorFilter { false })
      }
      withContext(Dispatchers.EDT) {
        UIUtil.dispatchAllInvocationEvents()
        assertNotSame(layout, editor.view.textLayoutCache.getCachedLineLayout(0))
      }
    }
    finally {
      withContext(Dispatchers.EDT) {
        factory.releaseEditor(editor)
      }
    }
  }

  private fun layOutFirstLine(editor: EditorImpl): DocumentLineLayout {
    return editor.view.textLayoutCache.getLineLayout(editor.view.snapshot, 0)
  }

  private fun addBoldHighlighter(editor: EditorImpl, filter: MarkupEditorFilter) {
    documentMarkup(editor).addRangeHighlighterAndChangeAttributes(null, 0, 5, 0, HighlighterTargetArea.EXACT_RANGE, false) {
      it.textAttributes = TextAttributes(null, null, null, null, Font.BOLD)
      it.editorFilter = filter
    }
  }

  private fun removeAllHighlighters(editor: EditorImpl) {
    documentMarkup(editor).removeAllHighlighters()
  }

  private fun documentMarkup(editor: EditorImpl): MarkupModelEx {
    return (editor.filteredDocumentMarkupModel as EditorFilteringMarkupModelEx).delegate
  }

  private fun withEditor(action: (EditorImpl) -> Unit) {
    val factory = EditorFactory.getInstance()
    val editor = factory.createEditor(factory.createDocument(TEXT)) as EditorImpl
    try {
      action(editor)
    }
    finally {
      factory.releaseEditor(editor)
    }
  }

  private companion object {
    const val TEXT = "first\nsecond"
  }
}
