// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl

import com.intellij.mock.MockFocusManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.InlayProperties
import com.intellij.openapi.editor.addComponentInlay
import com.intellij.testFramework.EditorTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import java.awt.Component
import java.awt.Dimension
import java.awt.KeyboardFocusManager
import javax.swing.JComponent

@TestApplication
class ComponentInlayTest {
  /**
   * A component can report a negative preferred size before it joins the Swing hierarchy.
   * `ComposePanel` does this. The block inlay model rejects a negative size, so the size must clamp to zero.
   */
  @Test
  @Timeout(30)
  fun `negative preferred size clamps to zero when the inlay is added`(): Unit = timeoutRunBlocking {
    val size = withEditor { editor ->
      val inlay = editor.addComponentInlay(0, InlayProperties(), FixedPreferredSizeComponent(Dimension(-1, -1)))!!
      Dimension(inlay.widthInPixels, inlay.heightInPixels)
    }

    assertThat(size).isEqualTo(Dimension(0, 0))
  }

  @Test
  @Timeout(30)
  fun `negative preferred size clamps to zero during layout`(): Unit = timeoutRunBlocking {
    val (sizeBefore, sizeAfter) = withEditor { editor ->
      val component = FixedPreferredSizeComponent(Dimension(100, 50))
      val inlay = editor.addComponentInlay(0, InlayProperties(), component)!!
      val sizeBefore = Dimension(inlay.widthInPixels, inlay.heightInPixels)

      component.reportedSize = Dimension(-1, -1)
      component.parent.doLayout()

      sizeBefore to Dimension(inlay.widthInPixels, inlay.heightInPixels)
    }

    assertThat(sizeBefore).isEqualTo(Dimension(100, 50))
    assertThat(sizeAfter).isEqualTo(Dimension(0, 0))
  }

  @Test
  @Timeout(30)
  fun `focused editor scrolls with the caret when an inlay above the caret grows`(): Unit = timeoutRunBlocking {
    val scrollOffset = withEditor(LINES_TEXT) { editor ->
      withFocusOwner(editor.contentComponent) {
        growInlayAboveCaret(editor, caretLine = 5)
      }
    }

    assertThat(scrollOffset).isEqualTo(INLAY_HEIGHT_GROWTH)
  }

  @Test
  @Timeout(30)
  fun `unfocused editor does not scroll when an inlay above the caret grows`(): Unit = timeoutRunBlocking {
    val scrollOffset = withEditor(LINES_TEXT) { editor ->
      growInlayAboveCaret(editor, caretLine = 5)
    }

    assertThat(scrollOffset).isEqualTo(0)
  }

  @Test
  @Timeout(30)
  fun `focused editor does not scroll when an inlay above the caret grows and the caret is out of view`(): Unit = timeoutRunBlocking {
    val scrollOffset = withEditor(LINES_TEXT) { editor ->
      withFocusOwner(editor.contentComponent) {
        growInlayAboveCaret(editor, caretLine = 50)
      }
    }

    assertThat(scrollOffset).isEqualTo(0)
  }

  /**
   * Adds an inlay below the second line, puts the caret on [caretLine], grows the inlay, and returns the vertical scroll offset.
   * The viewport shows the top of the document and ten lines.
   */
  private fun growInlayAboveCaret(editor: EditorImpl, caretLine: Int): Int {
    EditorTestUtil.setEditorVisibleSize(editor, 80, 10)
    val component = FixedPreferredSizeComponent(Dimension(100, INLAY_HEIGHT))
    editor.addComponentInlay(editor.document.getLineStartOffset(1), InlayProperties(), component)!!
    editor.caretModel.moveToOffset(editor.document.getLineStartOffset(caretLine))

    component.reportedSize = Dimension(100, INLAY_HEIGHT + INLAY_HEIGHT_GROWTH)
    component.parent.doLayout()

    return editor.scrollingModel.verticalScrollOffset
  }

  private suspend fun <T> withEditor(text: String = "abc", action: suspend (EditorImpl) -> T): T {
    return withContext(Dispatchers.EDT) {
      val editorFactory = EditorFactory.getInstance()
      val editor = editorFactory.createEditor(DocumentImpl(text, true)) as EditorImpl
      try {
        action(editor)
      }
      finally {
        editorFactory.releaseEditor(editor)
      }
    }
  }

  private inline fun <T> withFocusOwner(focusOwner: Component, action: () -> T): T {
    val focusManager = KeyboardFocusManager.getCurrentKeyboardFocusManager()
    KeyboardFocusManager.setCurrentKeyboardFocusManager(MockFocusManager(focusOwner))
    try {
      return action()
    }
    finally {
      KeyboardFocusManager.setCurrentKeyboardFocusManager(focusManager)
    }
  }

  private class FixedPreferredSizeComponent(var reportedSize: Dimension) : JComponent() {
    override fun getPreferredSize(): Dimension = Dimension(reportedSize)

    override fun getMinimumSize(): Dimension = Dimension(reportedSize)
  }

  private companion object {
    val LINES_TEXT: String = "line\n".repeat(100)
    const val INLAY_HEIGHT: Int = 50
    const val INLAY_HEIGHT_GROWTH: Int = 200
  }
}
