// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("SuspiciousPackagePrivateAccess")

package com.intellij.openapi.editor.impl.view

import com.intellij.openapi.application.EDT
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.FoldRegion
import com.intellij.openapi.editor.impl.DocumentImpl
import com.intellij.openapi.editor.impl.EditorImpl
import com.intellij.openapi.editor.markup.FontFamilies
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.UsePMarkerImplementation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.awt.image.BufferedImage
import javax.swing.BorderFactory

private const val HEBREW_LETTERS = "\u05d0\u05d1\u05d2"
private const val MISSING_FAMILY = "No Such Font Family"

@TestApplication
@UsePMarkerImplementation
internal class FoldRegionTextLayoutTest {
  @ParameterizedTest
  @ValueSource(booleans = [false, true])
  fun `font changes refresh fold layouts`(expanded: Boolean): Unit = timeoutRunBlocking {
    withEditor { editor ->
      val model = editor.foldingModel
      val region = addFoldRegion(editor, 0, 5, "placeholder")
      model.runBatchFoldingOperation { region.isExpanded = false }
      val layout = editor.view.getFoldRegionLayout(region)
      val width = layout.width
      assertSame(layout, editor.view.getFoldRegionLayout(region))
      model.runBatchFoldingOperation { region.isExpanded = expanded }

      editor.setFontSize(editor.colorsScheme.editorFontSize2D + 4)
      model.runBatchFoldingOperation { region.isExpanded = false }

      val updated = editor.view.getFoldRegionLayout(region)
      assertNotSame(layout, updated)
      assertTrue(updated.width > width)
      assertSame(updated, editor.view.getFoldRegionLayout(region))
    }
  }

  @Test
  fun `placeholder changes refresh only the changed fold layout`(): Unit = timeoutRunBlocking {
    withEditor { editor ->
      val model = editor.foldingModel
      val first = addFoldRegion(editor, 0, 5, ".")
      val second = addFoldRegion(editor, 6, 12, ".")
      model.runBatchFoldingOperation {
        first.isExpanded = false
        second.isExpanded = false
      }
      val firstLayout = editor.view.getFoldRegionLayout(first)
      val secondLayout = editor.view.getFoldRegionLayout(second)

      model.runBatchFoldingOperation { first.placeholderText = "longer placeholder" }

      val updated = editor.view.getFoldRegionLayout(first)
      assertNotSame(firstLayout, updated)
      assertTrue(updated.width > firstLayout.width)
      assertSame(secondLayout, editor.view.getFoldRegionLayout(second))
    }
  }

  @Test
  fun `a view change outside the text layout keeps the fold layout`(): Unit = timeoutRunBlocking {
    withEditor { editor ->
      val region = addFoldRegion(editor, 0, 5, "placeholder")
      editor.foldingModel.runBatchFoldingOperation { region.isExpanded = false }
      val layout = editor.view.getFoldRegionLayout(region)

      editor.contentComponent.border = BorderFactory.createEmptyBorder(3, 7, 0, 0)
      editor.view.setPaintCallback {}
      assertTrue(
        editor.view.resolveFontFamilies(listOf(FontFamilies.of(MISSING_FAMILY))),
        "The font family must be new to the view",
      )

      assertSame(
        layout,
        editor.view.getFoldRegionLayout(region),
        "Insets, a paint callback and resolved font families change no text layout input",
      )
    }
  }

  @Test
  fun `a font render context change refreshes fold layouts`(): Unit = timeoutRunBlocking {
    withEditor { editor ->
      val region = addFoldRegion(editor, 0, 5, "placeholder")
      editor.foldingModel.runBatchFoldingOperation { region.isExpanded = false }
      val layout = editor.view.getFoldRegionLayout(region)

      val graphics = BufferedImage(200, 50, BufferedImage.TYPE_INT_ARGB).createGraphics()
      try {
        graphics.scale(2.0, 2.0)
        graphics.clipRect(0, 0, 100, 25)
        editor.view.paint(graphics)
      }
      finally {
        graphics.dispose()
      }

      assertNotSame(
        layout,
        editor.view.getFoldRegionLayout(region),
        "A paint at a new scale gives a new font render context",
      )
    }
  }

  @Test
  fun `a placeholder with right-to-left text maps its visual columns to offsets`(): Unit = timeoutRunBlocking {
    withEditor { editor ->
      val region = addFoldRegion(editor, 0, 5, "ab $HEBREW_LETTERS")
      editor.foldingModel.runBatchFoldingOperation { region.isExpanded = false }
      val view = editor.view
      assertEquals(
        listOf(0, 1, 2, 3, 5, 4, 3),
        (0..6).map { view.visualColumnToOffsetInFoldRegion(region, it, false) },
        "The left-to-right run takes the visual columns 0 to 3, and the right-to-left run takes 3 to 6 in the reverse order",
      )
      assertEquals(
        6,
        view.visualColumnToOffsetInFoldRegion(region, 3, true),
        "The visual start of the right-to-left run is the end of its text",
      )
    }
  }

  @Test
  fun `a placeholder with right-to-left text maps its offsets to visual columns`(): Unit = timeoutRunBlocking {
    withEditor { editor ->
      val region = addFoldRegion(editor, 0, 5, "ab $HEBREW_LETTERS")
      editor.foldingModel.runBatchFoldingOperation { region.isExpanded = false }
      val view = editor.view
      assertEquals(
        listOf(0, 1, 2, 3, 5, 4, 3),
        (0..6).map { view.offsetToVisualColumnInFoldRegion(region, it, false) },
        "An offset inside the right-to-left run maps to its visual column, and the end of the run maps to its left edge",
      )
      assertEquals(
        listOf(0, 1, 2, 6, 5, 4, 6),
        (0..6).map { view.offsetToVisualColumnInFoldRegion(region, it, true) },
        "The start of the right-to-left run maps to its right edge, and the end of the text leaning forward maps to the end",
      )
    }
  }

  @Test
  fun `a tab in a placeholder takes one column`(): Unit = timeoutRunBlocking {
    withEditor { editor ->
      editor.settings.setTabSize(4)
      val region = addFoldRegion(editor, 0, 5, "a\tb")
      editor.foldingModel.runBatchFoldingOperation { region.isExpanded = false }
      val view = editor.view
      assertEquals(
        listOf(0, 1, 2, 3),
        (0..3).map { view.offsetToVisualColumnInFoldRegion(region, it, false) },
        "The placeholder lays out its tab as a glyph, so the tab takes one column",
      )
      assertEquals(
        listOf(0, 1, 2, 3),
        (0..3).map { view.visualColumnToOffsetInFoldRegion(region, it, true) },
        "Each column of the placeholder maps back to the offset of its character",
      )
    }
  }

  private fun addFoldRegion(editor: EditorImpl, start: Int, end: Int, placeholder: String): FoldRegion {
    lateinit var region: FoldRegion
    editor.foldingModel.runBatchFoldingOperation {
      region = editor.foldingModel.addFoldRegion(start, end, placeholder)!!
    }
    return region
  }

  private suspend fun withEditor(action: (EditorImpl) -> Unit) {
    withContext(Dispatchers.EDT) {
      val factory = EditorFactory.getInstance()
      val editor = factory.createEditor(DocumentImpl("first\nsecond", true)) as EditorImpl
      try {
        action(editor)
      }
      finally {
        factory.releaseEditor(editor)
      }
    }
  }
}
