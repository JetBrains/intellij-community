// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.hint

import com.intellij.openapi.application.EDT
import com.intellij.openapi.editor.EditorCustomElementRenderer
import com.intellij.openapi.editor.Inlay
import com.intellij.openapi.editor.colors.EditorColors
import com.intellij.openapi.editor.colors.impl.DefaultColorsScheme
import com.intellij.openapi.editor.colors.impl.EditorColorsSchemeImpl
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.openapi.fileTypes.PlainTextFileType
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightProjectFixture
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.ui.HintHint
import com.intellij.ui.ScreenUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.awt.Color
import java.awt.Dimension
import java.awt.Graphics
import java.awt.Point
import java.awt.Rectangle
import java.awt.event.ActionEvent
import java.awt.event.KeyEvent
import javax.swing.JComponent
import javax.swing.JRootPane
import javax.swing.KeyStroke

@TestApplication
class EditorFragmentComponentTest {
  private val projectFixture = codeInsightProjectFixture()
  private val myFixture by codeInsightFixture(projectFixture)

  /**
   * Test for IJPL-189674 Extract method breaks editor background
   */
  @Test
  fun testBackgroundColorIsRestoredWhenFragmentCreationFailsForInvalidLineRange(): Unit = timeoutRunBlocking {
    val originalBackground = Color(0x12, 0x34, 0x56)
    val previewBackground = Color(0x65, 0x43, 0x21)
    myFixture.configureByText(PlainTextFileType.INSTANCE, "line1\nline2")
    withContext(Dispatchers.EDT) {
      val editor = myFixture.editor as EditorEx
      val invalidStartLine = editor.document.lineCount
      val invalidEndLine = invalidStartLine + 1
      val scheme = object : EditorColorsSchemeImpl(DefaultColorsScheme()) {
        init {
          initFonts()
        }
      }
      scheme.setColor(EditorColors.CARET_ROW_COLOR, previewBackground)
      editor.colorsScheme = scheme
      editor.setBackgroundColor(originalBackground)
      assertThrows(IndexOutOfBoundsException::class.java) {
        EditorFragmentComponent.createEditorFragmentComponent(
          editor,
          invalidStartLine,
          invalidEndLine,
          true,
          true,
        )
      }
      assertEquals(originalBackground, editor.backgroundColor)
    }
  }

  /**
   * Test for IJPL-192327 memory leak via EditorFragmentComponent image
   */
  @Test
  fun testReleaseImagesDropsSnapshotComponent(): Unit = timeoutRunBlocking {
    myFixture.configureByText(PlainTextFileType.INSTANCE, "line1\nline2")
    withContext(Dispatchers.EDT) {
      val editor = myFixture.editor

      val fragmentComponent = EditorFragmentComponent.createEditorFragmentComponent(editor, 0, 1, true, false)
      assertEquals(1, fragmentComponent.componentCount)

      val hint = EditorFragmentComponent.createEditorFragmentHintForTest(fragmentComponent)
      hint.hide(false)
      assertEquals(0, fragmentComponent.componentCount)
    }
  }

  /**
   * Test for IJPL-192327 memory leak via EditorFragmentComponent image
   */
  @Test
  fun testReleaseImagesWhenEscHidesHint(): Unit = timeoutRunBlocking {
    myFixture.configureByText(PlainTextFileType.INSTANCE, "line1\nline2")
    withContext(Dispatchers.EDT) {
      val editor = myFixture.editor

      val fragmentComponent = EditorFragmentComponent.createEditorFragmentComponent(editor, 0, 1, true, false)
      val hint = EditorFragmentComponent.createEditorFragmentHintForTest(fragmentComponent)

      val rootPane = JRootPane()
      rootPane.size = Dimension(100, 100)
      rootPane.layeredPane.size = rootPane.size
      val parentComponent = object : JComponent() {
        override fun isShowing(): Boolean = true
      }
      parentComponent.size = rootPane.size
      rootPane.contentPane.add(parentComponent)

      hint.show(parentComponent, 0, 0, null, HintHint(parentComponent, Point()))
      val escapeAction = fragmentComponent.getActionForKeyStroke(KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0))
      assertNotNull(escapeAction)
      escapeAction.actionPerformed(ActionEvent(fragmentComponent, ActionEvent.ACTION_PERFORMED, null))
      PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()

      assertEquals(0, fragmentComponent.componentCount)
    }
  }

  @Test
  fun testFragmentImageHeightIsBoundedByScreenHeight(): Unit = timeoutRunBlocking {
    myFixture.configureByText(PlainTextFileType.INSTANCE, "line1\nline2")
    withContext(Dispatchers.EDT) {
      val editor = myFixture.editor

      val screenHeight = ScreenUtil.getScreenRectangle(editor.component).height
      val heightLimit = if (screenHeight > 0) screenHeight else 200
      if (screenHeight <= 0) {
        editor.component.size = Dimension(100, heightLimit)
      }
      editor.inlayModel.addBlockElement(0, true, false, 0, object : EditorCustomElementRenderer {
        override fun calcWidthInPixels(inlay: Inlay<*>): Int = 1

        override fun calcHeightInPixels(inlay: Inlay<*>): Int = heightLimit + editor.lineHeight

        override fun paint(inlay: Inlay<*>, g: Graphics, targetRegion: Rectangle, textAttributes: TextAttributes) { }
      })

      val visualHeight = editor.visualLineToY(1) - editor.visualLineToY(0)
      assertTrue(visualHeight > heightLimit)

      val fragmentComponent = EditorFragmentComponent.createEditorFragmentComponent(editor, 0, 1, true, false)
      assertEquals(heightLimit, fragmentComponent.getComponent(0).preferredSize.height)
    }
  }
}
