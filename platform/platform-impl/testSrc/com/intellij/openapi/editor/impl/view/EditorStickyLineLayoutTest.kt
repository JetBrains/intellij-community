// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl.view

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.impl.EditorImpl
import com.intellij.openapi.editor.markup.FontSizeEm
import com.intellij.openapi.editor.markup.HighlighterLayer
import com.intellij.openapi.editor.markup.HighlighterTargetArea
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.testFramework.EditorTestUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.runInEdtAndWait
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

private const val TEXT = "a\nlong larger line of words here\nc"
private const val RESIZED_LINE = 1
private const val WRAP_COLUMNS = 15

/**
 * Checks that a paint of the sticky lines panel keeps the soft wraps and the line widths of the editor.
 * The panel lays out its lines at the editor font size in a cache of its own, see [LineChunk.layOut].
 */
@TestApplication
internal class EditorStickyLineLayoutTest {
  @Test
  fun `soft wraps that a sticky line paint recalculates keep the font size in em`(): Unit = withEditor { editor ->
    EditorTestUtil.configureSoftWraps(editor, WRAP_COLUMNS)
    val plainLineCount = editor.visibleLineCount
    resizeLine(editor)
    val resizedLineCount = editor.visibleLineCount
    assertThat(resizedLineCount).isGreaterThan(plainLineCount)
    editor.softWrapModel.onTextWidthsChanged()
    paintStickyLine(editor) {
      editor.softWrapModel.prepareToMapping()
    }
    assertThat(editor.visibleLineCount).isEqualTo(resizedLineCount)
  }

  @Test
  fun `a line width that a sticky line paint measures stays out of the width cache`(): Unit = withEditor { editor ->
    resizeLine(editor)
    val stickyWidth = paintStickyLine(editor) {
      resizedLineWidth(editor)
    }
    assertThat(resizedLineWidth(editor)).isGreaterThan(stickyWidth)
  }

  @Suppress("SuspiciousPackagePrivateAccess")
  @Test
  fun `the sticky cache keeps the editor font size outside a sticky line paint`(): Unit = withEditor { editor ->
    resizeLine(editor)
    val view = editor.view
    val stickyCache = paintStickyLine(editor) {
      view.textLayoutCache
    }
    val editorWidth = textWidth(view.textLayoutCache, view.snapshotForTextLayout)
    val stickyWidth = textWidth(stickyCache, view.snapshotForTextLayout)
    assertThat(stickyCache).isNotSameAs(view.textLayoutCache)
    assertThat(editorWidth).isGreaterThan(stickyWidth)
  }

  /**
   * Gives the width of the text of the line [RESIZED_LINE] in the layouts of [cache].
   */
  @Suppress("SuspiciousPackagePrivateAccess")
  private fun textWidth(cache: TextLayoutCache, viewSnapshot: EditorViewSnapshot): Float {
    val document = viewSnapshot.document()
    val length = document.lineEndOffset(RESIZED_LINE) - document.lineStartOffset(RESIZED_LINE)
    val layout = cache.getLineLayout(viewSnapshot, RESIZED_LINE)
    val fragments = layout.getFragmentsInVisualOrder(
      cache,
      viewSnapshot,
      RESIZED_LINE,
      0,
      length,
      0,
      0f,
      null,
    )
    var width = 0f
    fragments.forEachRemaining {
      width = it.endX
    }
    return width
  }

  /**
   * Gives the width of the line [RESIZED_LINE] that the editor measures for its size.
   */
  private fun resizedLineWidth(editor: EditorImpl): Int {
    val document = editor.document
    return editor.view.getMaxWidthInRange(document.getLineStartOffset(RESIZED_LINE), document.getLineEndOffset(RESIZED_LINE))
  }

  /**
   * Runs [action] as the sticky lines panel paints a line of [editor].
   */
  private fun <T> paintStickyLine(editor: EditorImpl, action: () -> T): T {
    editor.isStickyLinePainting = true
    try {
      return action()
    } finally {
      editor.isStickyLinePainting = false
    }
  }

  /**
   * Gives the text of the line [RESIZED_LINE] a font size in em with a forced highlighter, and lets the editor apply the change.
   */
  private fun resizeLine(editor: EditorImpl) {
    val attributes = TextAttributes()
    attributes.fontSizeEm = FontSizeEm.of(2f)
    val document = editor.document
    editor.markupModel.addRangeHighlighter(
      document.getLineStartOffset(RESIZED_LINE),
      document.getLineEndOffset(RESIZED_LINE),
      HighlighterLayer.ADDITIONAL_SYNTAX,
      attributes,
      HighlighterTargetArea.EXACT_RANGE,
    )
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
  }

  /**
   * Runs [test] on the EDT with an editor of [TEXT].
   */
  private fun withEditor(test: (EditorImpl) -> Unit) {
    runInEdtAndWait {
      val factory = EditorFactory.getInstance()
      val editor = factory.createEditor(factory.createDocument("")) as EditorImpl
      try {
        ApplicationManager.getApplication().runWriteAction {
          editor.document.setText(TEXT)
        }
        test(editor)
      } finally {
        factory.releaseEditor(editor)
      }
    }
  }
}
