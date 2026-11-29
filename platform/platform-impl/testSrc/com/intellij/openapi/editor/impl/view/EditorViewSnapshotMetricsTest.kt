// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl.view

import com.intellij.openapi.editor.ex.DocumentText
import com.intellij.openapi.editor.ex.util.EmptyEditorHighlighter
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.testFramework.junit5.TestApplication
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.awt.font.FontRenderContext

/**
 * Checks that the getters of the metrics of [EditorViewSnapshot] need a snapshot with metrics.
 */
@TestApplication
internal class EditorViewSnapshotMetricsTest {
  @Test
  fun `each metric getter fails on a snapshot without metrics`() {
    val snapshot = snapshotWithoutMetrics()
    val getters = mapOf<String, () -> Any>(
      "plainSpaceWidth" to snapshot::plainSpaceWidth,
      "lineHeight" to snapshot::lineHeight,
      "descent" to snapshot::descent,
      "charHeight" to snapshot::charHeight,
      "capHeight" to snapshot::capHeight,
      "caretHeight" to snapshot::caretHeight,
      "caretTopOverhang" to snapshot::caretTopOverhang,
      "ascent" to snapshot::ascent,
      "topOverhang" to snapshot::topOverhang,
      "bottomOverhang" to snapshot::bottomOverhang,
      "maxCharWidth" to snapshot::maxCharWidth,
      "gridCellWidth" to snapshot::gridCellWidth,
      "tabFragment" to snapshot::tabFragment,
      "textLayoutInputs" to snapshot::textLayoutInputs,
    )
    for ([name, getter] in getters) {
      val failure = assertThrows<IllegalStateException>(name) {
        val _ = getter()
      }
      assertTrue(failure.message!!.contains("must have metrics"), "$name: ${failure.message}")
    }
  }

  @Test
  fun `the metrics of a snapshot without metrics are the sentinel`() {
    assertSame(EditorViewMetrics.UNINITIALIZED, snapshotWithoutMetrics().metrics())
  }

  private fun snapshotWithoutMetrics(): EditorViewSnapshot {
    return EditorViewSnapshot(
      fontRenderContext = FontRenderContext(null, false, false),
      document = DocumentText.createText(""),
      highlighter = EmptyEditorHighlighter(TextAttributes()),
      bidiTextFoundCallback = {},
      tabSize = 4,
      rtlEnabled = false,
      caretInsideTabs = false,
      insets = EditorInsets(0, 0, 0, 0),
    )
  }
}
