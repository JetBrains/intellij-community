// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("SuspiciousPackagePrivateAccess")

package com.intellij.openapi.editor.impl

import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightModuleFixture
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

private const val RTL_TEXT = "אב"

/**
 * Checks that the editor hears about a text that needs bidi runs, in a document line and in a text outside the document.
 */
@TestApplication
internal class EditorBidiTextTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }

  private val fixture by editorModelFixture(codeInsightModuleFixture(projectFixture))

  @Test
  fun `a layout of a line with RTL text marks the editor`(): Unit = fixture.runTest {
    initText("abc\na $RTL_TEXT b")
    editor.settings.isRtlEnabled = true
    val rtlLineStart = editor.document.getLineStartOffset(1)

    editor.offsetToXY(rtlLineStart + 1)

    assertEquals(true, editor.getUserData(EditorImpl.CONTAINS_BIDI_TEXT))
  }

  @Test
  fun `a layout of a fold placeholder with RTL text marks the editor`(): Unit = fixture.runTest {
    initText("abc def")
    editor.settings.isRtlEnabled = true
    editor.offsetToXY(1)
    assertNull(editor.getUserData(EditorImpl.CONTAINS_BIDI_TEXT))
    addCollapsedFoldRegion(1, 3, RTL_TEXT)

    editor.offsetToXY(5)

    assertEquals(true, editor.getUserData(EditorImpl.CONTAINS_BIDI_TEXT))
  }
}
