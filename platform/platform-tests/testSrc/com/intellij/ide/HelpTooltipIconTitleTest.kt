// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide

import com.intellij.openapi.application.UI
import com.intellij.openapi.util.text.HtmlChunk
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.ui.components.JBHtmlPane
import com.intellij.util.ui.JBUI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.text.View

/** An HTML title with an `<icon>` element: a [JBHtmlPane] draws it, so the icon shows and the title keeps its own width. */
@TestApplication
internal class HelpTooltipIconTitleTest {
  private val folderLine = HtmlChunk.div().children(HtmlChunk.tag("icon").attr("src", "AllIcons.Nodes.Folder"), HtmlChunk.text("folder"))

  @Test
  fun `a title with an icon draws the icon`() {
    val title = titleOf(HelpTooltip().setTitle(folderLine.wrapWith(HtmlChunk.html())))

    assertThat(title).isInstanceOf(JBHtmlPane::class.java)
    assertThat(viewsOf(title as JBHtmlPane).map { it.javaClass.simpleName }).contains("JBIconView")
  }

  @Test
  fun `a title with an icon keeps its own width beyond the width of a help tooltip`() {
    val path = HtmlChunk.div("width: 400px").addText("~/Projects/coffee-shop/README.md")
    val title = titleOf(HelpTooltip().setTitle(HtmlChunk.fragment(folderLine, path).wrapWith(HtmlChunk.html())))

    assertThat(title.preferredSize.width).isGreaterThanOrEqualTo(JBUI.scale(400))
  }

  @Test
  fun `a title with no icon stays a label`() {
    assertThat(titleOf(HelpTooltip().setPlainTextTitle("Run tests"))).isInstanceOf(JLabel::class.java)
  }

  private fun titleOf(tooltip: HelpTooltip): JComponent = timeoutRunBlocking {
    withContext(Dispatchers.UI) {
      tooltip.createTipPanel().getComponent(0) as JComponent
    }
  }

  private fun viewsOf(pane: JBHtmlPane): List<View> = timeoutRunBlocking {
    withContext(Dispatchers.UI) {
      val result = ArrayList<View>()
      fun visit(view: View) {
        result.add(view)
        for (i in 0 until view.viewCount) visit(view.getView(i))
      }
      visit(pane.ui.getRootView(pane))
      result
    }
  }
}
