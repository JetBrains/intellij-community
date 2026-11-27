// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ui.components.impl

import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.UI
import com.intellij.openapi.editor.DefaultLanguageHighlighterColors
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.colors.EditorColorsScheme
import com.intellij.openapi.editor.impl.EditorImpl
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.testFramework.LeakHunter
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.ui.components.JBHtmlPane
import com.intellij.ui.components.JBHtmlPaneConfiguration
import com.intellij.ui.components.JBHtmlPaneStyleConfiguration
import com.intellij.util.PairProcessor
import com.intellij.util.ref.DebugReflectionUtil
import com.intellij.util.ui.html.visitViews
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.awt.Color
import java.awt.Font
import java.util.function.Predicate
import javax.swing.text.LabelView
import javax.swing.text.html.HTMLDocument
import javax.swing.text.html.StyleSheet

@TestApplication
internal class EditorColorsSchemeStyleSheetTest {
  @Test
  fun `editor color class gets the foreground of the scheme`(): Unit = timeoutRunBlocking {
    val foreground = withContext(Dispatchers.UI) {
      val pane = renderedPane(KEYWORD_HTML) { schemeWithKeywordColor() }
      val keywordViews = mutableListOf<LabelView>()
      visitViews(pane.ui.getRootView(pane)) {
        if (it is LabelView && it.document.getText(it.startOffset, it.endOffset - it.startOffset) == KEYWORD_TEXT) {
          keywordViews.add(it)
        }
      }
      keywordViews.single().foreground
    }

    assertThat(foreground).isEqualTo(KEYWORD_COLOR)
  }

  @Test
  fun `pane keeps the scheme that its style sheet holds weakly`(): Unit = timeoutRunBlocking {
    val pane = withContext(Dispatchers.UI) {
      renderedPane(KEYWORD_HTML) { schemeWithKeywordColor() }
    }

    assertThat(reaches(pane, EditorColorsScheme::class.java) { it.hasKeywordColor() })
      .describedAs("The pane must keep the scheme strongly, because only the pane holds the scheme of this test.")
      .isTrue()
  }

  @Test
  fun `shared style sheet does not keep the editor of the pane that rendered last`(): Unit = timeoutRunBlocking {
    val livePane = withContext(Dispatchers.UI) {
      renderedPane(PARAGRAPH_HTML) { EditorColorsManager.getInstance().globalScheme }
    }
    val (releasedEditor, releasedStyleSheet) = withContext(Dispatchers.EDT) {
      val editorFactory = EditorFactory.getInstance()
      val editor = editorFactory.createViewer(editorFactory.createDocument("text"))
      try {
        editor to (renderedPane(PARAGRAPH_HTML) { editor.colorsScheme }.document as HTMLDocument).styleSheet
      }
      finally {
        editorFactory.releaseEditor(editor)
      }
    }

    assertThat(reaches(livePane, StyleSheet::class.java) { it === releasedStyleSheet })
      .describedAs("The open pane must keep the style sheet of the released pane through a shared style sheet." +
                   " Without this link, the test proves nothing.")
      .isTrue()
    LeakHunter.checkLeak(livePane, EditorImpl::class.java) { it === releasedEditor }
  }
}

private const val KEYWORD_TEXT = "keyword"
private const val KEYWORD_HTML = "<span class='editor-color-DEFAULT_KEYWORD'>$KEYWORD_TEXT</span>"
private const val PARAGRAPH_HTML = "<p>text</p>"
private val KEYWORD_COLOR = Color(0x12, 0x34, 0x56)

private fun schemeWithKeywordColor(): EditorColorsScheme =
  (EditorColorsManager.getInstance().globalScheme.clone() as EditorColorsScheme).apply {
    setAttributes(DefaultLanguageHighlighterColors.KEYWORD, TextAttributes(KEYWORD_COLOR, null, null, null, Font.PLAIN))
  }

private fun EditorColorsScheme.hasKeywordColor(): Boolean =
  getAttributes(DefaultLanguageHighlighterColors.KEYWORD)?.foregroundColor == KEYWORD_COLOR

private fun renderedPane(html: String, colorsScheme: () -> EditorColorsScheme): JBHtmlPane {
  val pane = JBHtmlPane(
    JBHtmlPaneStyleConfiguration.builder().colorSchemeProvider(colorsScheme).build(),
    JBHtmlPaneConfiguration.builder().build(),
  )
  pane.text = html
  pane.preferredSize
  return pane
}

private fun <T : Any> reaches(root: Any, type: Class<T>, isTarget: (T) -> Boolean): Boolean =
  !DebugReflectionUtil.walkObjects(Int.MAX_VALUE, mapOf(root to "root"), type, Predicate { true },
                                   PairProcessor { value, _ -> !isTarget(value) })
