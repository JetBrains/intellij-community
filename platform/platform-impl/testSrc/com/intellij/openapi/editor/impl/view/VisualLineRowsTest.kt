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

/**
 * Checks the rows that [VisualLineRows] reads.
 */
@TestApplication
@Suppress("SuspiciousPackagePrivateAccess")
internal class VisualLineRowsTest {
  @Test
  fun `the rows of a soft-wrapped tall line are its line boxes`(): Unit = withEditor { editor ->
    EditorTestUtil.configureSoftWraps(editor, 20)
    val document = editor.document
    val attributes = TextAttributes()
    attributes.fontSizeEm = FontSizeEm.of(2f)
    editor.markupModel.addRangeHighlighter(
      document.getLineStartOffset(1),
      document.getLineEndOffset(1),
      HighlighterLayer.ADDITIONAL_SYNTAX,
      attributes,
      HighlighterTargetArea.EXACT_RANGE,
    )
    // with soft wraps, the editor applies a font change in its next event
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    val rows = VisualLineRows(document.documentText, editor.view, editor.softWrapModel.registeredSoftWraps)
    assertThat(editor.view.lineRooms.room(1).headroom).isPositive()
    for (visualLine in 0 until editor.visibleLineCount) {
      val box = editor.visualLineToYRange(visualLine)
      assertThat(rows.y(visualLine)).describedAs("the top of line $visualLine").isEqualTo(box[0])
      assertThat(rows.bottomY(visualLine)).describedAs("the bottom of line $visualLine").isEqualTo(box[1])
    }
  }

  /**
   * Runs [test] on the EDT with an editor of a short line, a long line and a short line.
   */
  private fun withEditor(test: (EditorImpl) -> Unit) {
    runInEdtAndWait {
      val factory = EditorFactory.getInstance()
      val editor = factory.createEditor(factory.createDocument("")) as EditorImpl
      try {
        ApplicationManager.getApplication().runWriteAction {
          editor.document.setText("a\n" + "word ".repeat(20) + "\nc")
        }
        test(editor)
      } finally {
        factory.releaseEditor(editor)
      }
    }
  }
}
