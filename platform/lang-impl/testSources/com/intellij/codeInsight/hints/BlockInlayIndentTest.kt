// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.hints

import com.intellij.codeInsight.hints.InlayPresentationFactory.Padding
import com.intellij.openapi.application.EDT
import com.intellij.openapi.editor.EditorCustomElementRenderer
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.Inlay
import com.intellij.openapi.editor.impl.DocumentImpl
import com.intellij.openapi.editor.impl.EditorImpl
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.ui.JreHiDpiUtil
import com.intellij.ui.scale.JBUIScale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

@TestApplication
internal class BlockInlayIndentTest {
  @ParameterizedTest
  @ValueSource(strings = ["a", "    a", "\ta", "\t\ta", "  \t a", " \t\t  a", "\t \t", "      "])
  fun `indent x without mapping matches the mapped x`(indentedLine: String): Unit = timeoutRunBlocking {
    withEditor("first\n$indentedLine\nlast") { editor ->
      assertIndentEndX(editor, line = 1)
    }
  }

  @ParameterizedTest
  @ValueSource(floats = [11f, 13f, 15f, 17f, 19f, 23f])
  fun `indent x matches the mapped x for a fractional space width`(fontSize: Float): Unit = timeoutRunBlocking {
    withEditor("\t\t  a\n   \t   a\n          a\n \t \t \t a") { editor ->
      editor.setFontSize(fontSize)
      for (line in 0 until editor.document.lineCount) {
        assertIndentEndX(editor, line)
      }
    }
  }

  @Test
  fun `indent x of the first line includes the prefix`(): Unit = timeoutRunBlocking {
    withEditor(" \t  a") { editor ->
      editor.setPrefixTextAndAttributes("> ", TextAttributes())
      assertIndentEndX(editor, line = 0)
    }
  }

  @Test
  fun `indent x includes the inline inlays before the text start`(): Unit = timeoutRunBlocking {
    withEditor("first\n  \t  a") { editor ->
      val lineStart = editor.document.getLineStartOffset(1)
      editor.inlayModel.addInlineElement(lineStart + 1, FixedWidthRenderer(7))
      editor.inlayModel.addInlineElement(lineStart + 3, FixedWidthRenderer(5))
      editor.inlayModel.addInlineElement(lineStart + 5, FixedWidthRenderer(100))
      assertIndentEndX(editor, line = 1)
    }
  }

  @ParameterizedTest
  @ValueSource(strings = ["", "..."])
  fun `indent x skips a collapsed fold inside the indent`(placeholder: String): Unit = timeoutRunBlocking {
    withEditor("first\n \t      a") { editor ->
      val lineStart = editor.document.getLineStartOffset(1)
      collapse(editor, lineStart + 3, lineStart + 6, placeholder)
      assertIndentEndX(editor, line = 1)
    }
  }

  @Test
  fun `indent x stops at a collapsed fold that covers the text start`(): Unit = timeoutRunBlocking {
    withEditor("first\n        abc") { editor ->
      val lineStart = editor.document.getLineStartOffset(1)
      collapse(editor, lineStart + 2, lineStart + 10, "...")
      assertIndentEndX(editor, line = 1)
    }
  }

  @Test
  fun `indent x aligns the inline inlays at a fractional scale`(): Unit = timeoutRunBlocking {
    val jreHiDpi = JreHiDpiUtil.test_jreHiDPI()
    val originalJreHiDpi = jreHiDpi.get()
    val originalSysScale = JBUIScale.sysScale()
    jreHiDpi.set(true)
    JBUIScale.setSystemScaleFactor(1.25f)
    try {
      withEditor("first\n \t  a") { editor ->
        val lineStart = editor.document.getLineStartOffset(1)
        editor.inlayModel.addInlineElement(lineStart, FixedWidthRenderer(10))
        repeat(3) {
          editor.inlayModel.addInlineElement(lineStart + 2, FixedWidthRenderer(10))
        }
        assertIndentEndX(editor, line = 1)
      }
    } finally {
      JBUIScale.setSystemScaleFactor(originalSysScale)
      jreHiDpi.set(originalJreHiDpi)
    }
  }

  @Test
  fun `padding provider indents a block inlay during a batch update`(): Unit = timeoutRunBlocking {
    withEditor("first\n\t\t  text") { editor ->
      val provider = BlockInlayWithIndentPaddingProvider(
        editor = editor,
        strategy = BlockInlayIndentStrategy.ATTACH_TO_FIRST_NON_BLANK_CHARACTER,
        indentSpecifiedInCharactersNumber = 0,
        extraLinesNumberPlaceholderAbove = 0,
        extraLinesNumberPlaceholderBelow = 0,
      )
      val lineStart = editor.document.getLineStartOffset(1)
      val inlay = editor.inlayModel.addBlockElement(lineStart, false, true, 0, FixedWidthRenderer(10))
      val padding = Padding(0, 0, 0, 0)
      val expected = provider.updateHorizontalPadding(inlay, padding).left
      var actual = -1
      editor.inlayModel.execute(true) {
        actual = provider.updateHorizontalPadding(inlay, padding).left
      }
      assertThat(actual).isEqualTo(expected).isGreaterThan(editor.contentInsets.left)
    }
  }

  private fun collapse(editor: EditorImpl, startOffset: Int, endOffset: Int, placeholder: String) {
    editor.foldingModel.runBatchFoldingOperation {
      val region = editor.foldingModel.addFoldRegion(startOffset, endOffset, placeholder)!!
      region.isExpanded = false
    }
  }

  private fun assertIndentEndX(editor: EditorImpl, line: Int) {
    val document = editor.document
    val lineStart = document.getLineStartOffset(line)
    val lineEnd = document.getLineEndOffset(line)
    var textStart = lineStart
    while (textStart < lineEnd && document.charsSequence[textStart].let { it == ' ' || it == '\t' }) {
      textStart++
    }
    val expected = editor.offsetToXY(textStart, false, false).x
    var actual = -1
    editor.inlayModel.execute(true) {
      actual = indentEndXWithoutMapping(editor, lineStart, textStart)
    }
    assertThat(actual).isEqualTo(expected)
  }

  private suspend fun withEditor(text: String, action: (EditorImpl) -> Unit) {
    withContext(Dispatchers.EDT) {
      val factory = EditorFactory.getInstance()
      val editor = factory.createEditor(DocumentImpl(text, true)) as EditorImpl
      try {
        editor.settings.setTabSize(4)
        action(editor)
      } finally {
        factory.releaseEditor(editor)
      }
    }
  }

  private class FixedWidthRenderer(private val width: Int) : EditorCustomElementRenderer {
    override fun calcWidthInPixels(inlay: Inlay<*>): Int {
      return width
    }
  }
}
