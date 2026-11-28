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
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

private const val CHAR_WIDTH = 10
private const val TAB_AND_CHARACTER = "\tb"

/**
 * Checks that [TextLayoutCache] reports a change of a text layout input that comes without a reset of the cache.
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

  /**
   * Runs [test] on the EDT with a new editor of [TAB_AND_CHARACTER]. The editor uses [MockFontLayoutService].
   */
  private fun withEditor(test: (EditorImpl) -> Unit): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      FontLayoutService.setInstance(MockFontLayoutService(CHAR_WIDTH, 10, 2))
      try {
        val factory = EditorFactory.getInstance()
        val editor = factory.createEditor(factory.createDocument(TAB_AND_CHARACTER)) as EditorImpl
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
