// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.util.ui

import com.intellij.openapi.application.UI
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.ui.components.JBHtmlPane
import com.intellij.ui.components.JBHtmlPaneConfiguration
import com.intellij.ui.components.JBHtmlPaneStyleConfiguration
import kotlinx.coroutines.Dispatchers
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import javax.swing.text.ParagraphView
import javax.swing.text.View

/** The [ExtendableHTMLViewFactory.Extensions.WORD_WRAP] extension in a [JBHtmlPane]. */
@TestApplication
internal class HtmlWordWrapTest {
  @Test
  fun `a word wider than the pane wraps at a character`(): Unit = timeoutRunBlocking(context = Dispatchers.UI) {
    val word = "x".repeat(400)
    val pane = layOut("<p>$word</p>")

    assertThat(pane.paragraph(word).viewCount).describedAs("the rows of the word").isGreaterThan(1)
  }

  private fun layOut(body: String): JBHtmlPane =
    JBHtmlPane(
      JBHtmlPaneStyleConfiguration.builder().build(),
      JBHtmlPaneConfiguration.builder().extensions(ExtendableHTMLViewFactory.Extensions.WORD_WRAP).build(),
    ).apply {
      text = "<html><body>$body</body></html>"
      setSize(PANE_WIDTH, Int.MAX_VALUE / 2)
      ui.getRootView(this).setSize(PANE_WIDTH.toFloat(), (Int.MAX_VALUE / 2).toFloat())
    }

  private fun JBHtmlPane.paragraph(paragraphText: String): ParagraphView {
    val text = document.getText(0, document.length)
    return ui.getRootView(this).viewTree().filterIsInstance<ParagraphView>()
      .single { text.substring(it.startOffset, it.endOffset.coerceAtMost(text.length)).trim() == paragraphText }
  }

  private fun View.viewTree(): Sequence<View> = sequence {
    yield(this@viewTree)
    for (index in 0 until viewCount) yieldAll(getView(index).viewTree())
  }

  private companion object {
    /** The width of the pane, 42 em of a 13 px font. */
    const val PANE_WIDTH = 546
  }
}
