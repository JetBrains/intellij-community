// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("SuspiciousPackagePrivateAccess")

package com.intellij.openapi.editor.impl.view

import com.intellij.openapi.application.EDT
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.editor.impl.EditorImpl
import com.intellij.openapi.editor.registry.EditorRegistry
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.ui.ClientProperty
import com.intellij.ui.components.JBScrollPane
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

private const val SCROLL_BAR_WIDTH = 15

/**
 * The right-alignment math of a paint uses the state snapshot of the paint, also after a change of the live state.
 */
@TestApplication
internal class RightAlignmentSnapshotTest {
  @Test
  fun `a right-aligned corrector follows the alignment of its snapshot`(): Unit = withRightAlignedEditor { editor ->
    val view = editor.view
    val corrector = XCorrector.create(
      view,
      view.snapshot,
      editor.stateSnapshot,
      view.insets,
      editor.settingsSnapshot,
      EditorRegistry.current(),
    )
    val startX = corrector.startX(0)
    val emptyTextX = corrector.emptyTextX()
    editor.setHorizontalTextAlignment(EditorImpl.TEXT_ALIGNMENT_LEFT)

    assertEquals(startX, corrector.startX(0))
    assertEquals(emptyTextX, corrector.emptyTextX())
  }

  /**
   * The test sets the size of the scroll bar without a layout, so no event gives the view snapshot new content insets.
   * The scroll bar must stay out of the content insets.
   */
  @Test
  fun `the right margin follows the scroll bar side of its snapshot`(): Unit = withRightAlignedEditor { editor ->
    val scrollBar = editor.scrollPane.verticalScrollBar
    ClientProperty.put(scrollBar, JBScrollPane.IGNORE_SCROLLBAR_IN_INSETS, true)
    scrollBar.setSize(SCROLL_BAR_WIDTH, 100)
    val scrollBarOnTheRight = editor.stateSnapshot
    val marginX = editor.view.getRightAlignmentMarginX(scrollBarOnTheRight)
    editor.verticalScrollbarOrientation = EditorEx.VERTICAL_SCROLLBAR_LEFT

    assertEquals(marginX + SCROLL_BAR_WIDTH, editor.view.getRightAlignmentMarginX(editor.stateSnapshot))
    assertEquals(marginX, editor.view.getRightAlignmentMarginX(scrollBarOnTheRight))
  }

  /**
   * Runs [test] on the EDT with a new right-aligned editor that is 1000 pixels wide.
   */
  private fun withRightAlignedEditor(test: (EditorImpl) -> Unit): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      val factory = EditorFactory.getInstance()
      val editor = factory.createEditor(factory.createDocument("ab")) as EditorImpl
      try {
        editor.setHorizontalTextAlignment(EditorImpl.TEXT_ALIGNMENT_RIGHT)
        editor.contentComponent.setSize(1000, 100)
        test(editor)
      } finally {
        factory.releaseEditor(editor)
      }
    }
  }
}
