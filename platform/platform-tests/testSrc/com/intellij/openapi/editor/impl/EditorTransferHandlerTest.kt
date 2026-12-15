// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl

import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.VisualPosition
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightModuleFixture
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.awt.Rectangle

private const val CHAR_WIDTH = EditorModelFixture.TEST_CHAR_WIDTH

@TestApplication
class EditorTransferHandlerTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }

  private val fixture by editorModelFixture(codeInsightModuleFixture(projectFixture))

  @Test
  fun testOutlineCoversTheSelectedText(): Unit = fixture.runTest {
    initText("abc\nabcdefgh\nab")
    editor.selectionModel.setSelection(1, 14)
    val origin = editor.visualPositionToXY(VisualPosition(0, 0))
    val lineHeight = editor.lineHeight
    val outline = outline(editor, Rectangle(origin.x, origin.y, 1000, 1000))
    assertEquals(
      Rectangle(origin.x, origin.y, 8 * CHAR_WIDTH, 3 * lineHeight),
      outline,
      "The outline must go from the start of the second line to the end of the longest line",
    )
  }

  @Test
  fun testOutlineIsClippedToTheVisibleArea(): Unit = fixture.runTest {
    initText("abcd\n".repeat(1000))
    editor.selectionModel.setSelection(0, editor.document.textLength)
    val origin = editor.visualPositionToXY(VisualPosition(0, 0))
    val lineHeight = editor.lineHeight
    val visibleArea = Rectangle(origin.x, origin.y + 10 * lineHeight, 1000, 5 * lineHeight)
    val outline = outline(editor, visibleArea)
    assertEquals(
      Rectangle(origin.x, visibleArea.y, 4 * CHAR_WIDTH, visibleArea.height),
      outline,
      "The outline must cover only the selected lines in the visible area",
    )
  }

  @Test
  fun testOutlineEndsAtTheLineOfTheLastSelectedCharacter(): Unit = fixture.runTest {
    initText("ab\nabcd\nabcdefgh")
    editor.selectionModel.setSelection(0, 8)
    val origin = editor.visualPositionToXY(VisualPosition(0, 0))
    val lineHeight = editor.lineHeight
    val outline = outline(editor, Rectangle(origin.x, origin.y, 1000, 1000))
    assertEquals(
      Rectangle(origin.x, origin.y, 4 * CHAR_WIDTH, 2 * lineHeight),
      outline,
      "A selection that ends after a line break must not add the next line to the outline",
    )
  }
}

@Suppress("SuspiciousPackagePrivateAccess")
private fun outline(editor: Editor, visibleArea: Rectangle): Rectangle {
  return EditorTransferHandler.visibleSelectionOutline(editor as EditorImpl, visibleArea)
}
