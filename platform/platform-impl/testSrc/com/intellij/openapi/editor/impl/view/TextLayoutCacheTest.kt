// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("SuspiciousPackagePrivateAccess")

package com.intellij.openapi.editor.impl.view

import com.intellij.openapi.application.EDT
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.impl.EditorImpl
import com.intellij.testFramework.LoggedErrorProcessor
import com.intellij.testFramework.MockFontLayoutService
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

private const val CHAR_WIDTH = 10
private const val TAB_AND_CHARACTER = "\tb"
private const val TABS_LINE = "a\tb\tc\td"

/**
 * More lines than the chunk cache of an editor that is not showing keeps, so their layout drops the chunks of the first line.
 */
private const val LINES_OVER_CACHE_LIMIT = 12

/**
 * Checks that [TextLayoutCache] reports a change of a text layout input that comes without a reset of the cache.
 * It also checks that a reader of a line gets the same fragments when the cache drops the layout of a chunk.
 * Each character of [MockFontLayoutService] is [CHAR_WIDTH] pixels wide.
 */
@TestApplication
internal class TextLayoutCacheTest {
  @Test
  fun `a layout input change without a reset is reported`(): Unit = withEditor { editor ->
    editor.settings.setTabSize(4)
    editor.offsetToXY(1)
    val changed = editor.view.snapshotForTextLayout.withTabSize(8).textLayoutInputs()
    val error = LoggedErrorProcessor.executeAndReturnLoggedError {
      editor.view.textLayoutCache.checkLayoutInputs(changed)
    }
    editor.reinitSettings()
    assertTrue(error.message!!.contains("tab fragment"), "The message must name the tab fragment, but it was '${error.message}'")
  }

  @Test
  fun `a settings change resets the cache before the next layout`(): Unit = withEditor { editor ->
    editor.settings.setTabSize(4)
    assertEquals(4 * CHAR_WIDTH, editor.offsetToXY(1).x)
    editor.settings.setTabSize(8)
    assertEquals(8 * CHAR_WIDTH, editor.offsetToXY(1).x, "The layout after the reset uses the new tab size, and the check reports nothing")
  }

  @Test
  fun `an iteration of a line goes on after the cache drops the layout of its chunk`(): Unit =
    withEditor(TABS_LINE + "\nx".repeat(LINES_OVER_CACHE_LIMIT)) { editor ->
      val expected = fragmentsOf(editor, 0).asSequence().map { it.describe() }.toList()
      val fragments = fragmentsOf(editor, 0)
      val actual = mutableListOf(fragments.next().describe())

      for (line in 1..LINES_OVER_CACHE_LIMIT) {
        fragmentsOf(editor, line).forEachRemaining {}
      }
      assertFalse(isLaidOut(editor, 0), "The layout of the other lines must drop the chunk of the first line")
      fragments.forEachRemaining { actual.add(it.describe()) }

      assertEquals(expected, actual)
      assertFalse(isLaidOut(editor, 0), "The iteration keeps the fragments that it read, so it does not lay out the dropped chunk again")
    }

  /**
   * Returns the fragments of the whole logical line in visual order. The chunks are laid out during the iteration.
   */
  private fun fragmentsOf(editor: EditorImpl, line: Int): Iterator<PositionedLineFragment> {
    val view = editor.view
    val viewSnapshot = view.snapshotForTextLayout
    val document = viewSnapshot.document()
    val length = document.lineEndOffset(line) - document.lineStartOffset(line)
    val layout = view.textLayoutCache.getLineLayout(viewSnapshot, line)
    return layout.getFragmentsInVisualOrder(view, viewSnapshot, line, 0, length, 0, 0f, null)
  }

  private fun isLaidOut(editor: EditorImpl, line: Int): Boolean {
    var laidOut = false
    editor.view.textLayoutCache.getCachedLineLayout(line)!!.forEachChunk { laidOut = laidOut || it.isLaidOut }
    return laidOut
  }

  private fun PositionedLineFragment.describe(): String = "$startOffset: $startX-$endX"

  /**
   * Runs [test] on the EDT with a new editor of [text]. The editor uses [MockFontLayoutService].
   */
  private fun withEditor(text: String = TAB_AND_CHARACTER, test: (EditorImpl) -> Unit): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      FontLayoutService.setInstance(MockFontLayoutService(CHAR_WIDTH, 10, 2))
      try {
        val factory = EditorFactory.getInstance()
        val editor = factory.createEditor(factory.createDocument(text)) as EditorImpl
        try {
          test(editor)
        } finally {
          factory.releaseEditor(editor)
        }
      } finally {
        FontLayoutService.setInstance(null)
      }
    }
  }
}
