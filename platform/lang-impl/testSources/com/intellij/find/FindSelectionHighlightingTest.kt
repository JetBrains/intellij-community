// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.find

import com.intellij.codeInsight.highlighting.BackgroundHighlighter
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.impl.NonBlockingReadActionImpl
import com.intellij.openapi.editor.colors.EditorColors
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@TestApplication
internal class FindSelectionHighlightingTest {
  private val projectFixture = projectFixture(openAfterCreation = true)
  private val findFixture = findInEditorFixture(projectFixture)

  @Test
  fun `closing find clears highlights after navigating to a match`(): Unit = timeoutRunBlocking {
    val fixture = findFixture.get()
    withContext(Dispatchers.EDT) {
      fixture.init("foo foo foo\nbar bar")
      val editor = fixture.editor
      editor.settings.isHighlightSelectionOccurrences = true
      val selection = editor.selectionModel
      BackgroundHighlighter.runWithEnabledListenersInTest(projectFixture.get()) {
        fixture.initFind()
        fixture.setTextToFind("foo")
        fixture.nextOccurrence()
        val firstMatchStart = selection.selectionStart
        fixture.nextOccurrence()
        assertNotEquals(firstMatchStart, selection.selectionStart)
        assertEquals("foo", selection.selectedText)
        NonBlockingReadActionImpl.waitForAsyncTaskCompletion()

        fixture.closeFind()
        NonBlockingReadActionImpl.waitForAsyncTaskCompletion()
        assertTrue(editor.markupModel.allHighlighters.none { it.textAttributesKey == EditorColors.IDENTIFIER_UNDER_CARET_ATTRIBUTES })

        selection.setSelection(12, 15)
        NonBlockingReadActionImpl.waitForAsyncTaskCompletion()
        assertEquals(1, editor.markupModel.allHighlighters.count { it.textAttributesKey == EditorColors.IDENTIFIER_UNDER_CARET_ATTRIBUTES })
      }
    }
  }
}
