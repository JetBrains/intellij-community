// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("SuspiciousPackagePrivateAccess")

package com.intellij.openapi.editor.impl.view

import com.intellij.openapi.application.EDT
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.ex.util.EmptyEditorHighlighter
import com.intellij.openapi.editor.impl.EditorImpl
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test

@TestApplication
internal class EditorViewSnapshotHighlighterTest {
  @Test
  fun `the snapshot follows a new highlighter of the editor`(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      val factory = EditorFactory.getInstance()
      val editor = factory.createEditor(factory.createDocument("text")) as EditorImpl
      try {
        assertSame(editor.highlighter, editor.view.publishedSnapshot.highlighter())
        val highlighter = EmptyEditorHighlighter(TextAttributes())
        editor.highlighter = highlighter

        assertSame(highlighter, editor.view.publishedSnapshot.highlighter())
      } finally {
        factory.releaseEditor(editor)
      }
    }
  }
}
