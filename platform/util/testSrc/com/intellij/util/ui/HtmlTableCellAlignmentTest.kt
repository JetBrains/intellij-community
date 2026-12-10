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
import java.awt.Color
import java.awt.geom.Rectangle2D
import java.awt.image.BufferedImage
import javax.swing.text.html.StyleSheet

/** The CSS `vertical-align` of a table cell in a [JBHtmlPane]. */
@TestApplication
internal class HtmlTableCellAlignmentTest {
  @Test
  fun `a cell without a vertical alignment centers its text in its row`(): Unit = timeoutRunBlocking(context = Dispatchers.UI) {
    val pane = layOut(row(cellStyle = ""))

    assertThat(pane.bounds(SHORT).y).isGreaterThan(pane.bounds(LONG).y)
  }

  @Test
  fun `a cell with the CSS vertical-align top shows its text at the top of its row`(): Unit =
    timeoutRunBlocking(context = Dispatchers.UI) {
      val pane = layOut(row(cellStyle = "vertical-align: top"))

      assertThat(pane.bounds(SHORT).y).isEqualTo(pane.bounds(LONG).y)
    }

  @Test
  fun `the CSS vertical-align top of a row applies to its cells`(): Unit = timeoutRunBlocking(context = Dispatchers.UI) {
    val pane = layOut(row(cellStyle = "", rowStyle = "vertical-align: top"))

    assertThat(pane.bounds(SHORT).y).isEqualTo(pane.bounds(LONG).y)
  }

  @Test
  fun `the CSS vertical-align of a cell overrides the value of its row`(): Unit = timeoutRunBlocking(context = Dispatchers.UI) {
    val pane = layOut(row(cellStyle = "vertical-align: middle", rowStyle = "vertical-align: top"))

    assertThat(pane.bounds(SHORT).y).isGreaterThan(pane.bounds(LONG).y)
  }

  @Test
  fun `a top-aligned cell paints its background over the full height of its row`(): Unit =
    timeoutRunBlocking(context = Dispatchers.UI) {
      val pane = layOut(row(cellStyle = "vertical-align: top; background-color: #ff0000"))
      val image = paint(pane)
      val short = pane.bounds(SHORT)
      val lastLine = pane.bounds(LONG_END)

      assertThat(lastLine.y).describedAs("the row has more than one line").isGreaterThan(short.maxY)
      assertThat(Color(image.getRGB(short.x.toInt() + 1, lastLine.centerY.toInt()))).isEqualTo(Color.RED)
    }

  @Test
  fun `a cell with the CSS vertical-align bottom shows its text at the bottom of its row`(): Unit =
    timeoutRunBlocking(context = Dispatchers.UI) {
      val pane = layOut(row(cellStyle = "vertical-align: bottom"))

      assertThat(pane.bounds(SHORT).y).isEqualTo(pane.bounds(LONG_END).y)
    }

  @Test
  fun `the CSS vertical-align of a cell replaces its valign attribute`(): Unit = timeoutRunBlocking(context = Dispatchers.UI) {
    val pane = layOut(row(cellStyle = "vertical-align: top", cellAttributes = "valign=\"bottom\""))

    assertThat(pane.bounds(SHORT).y).isEqualTo(pane.bounds(LONG).y)
  }

  @Test
  fun `a style sheet rule with a class aligns the cells of that class`(): Unit = timeoutRunBlocking(context = Dispatchers.UI) {
    val pane = layOut(row(cellStyle = "", cellAttributes = "class=\"name\""), styleSheet = "table td.name { vertical-align: top; }")

    assertThat(pane.bounds(SHORT).y).isEqualTo(pane.bounds(LONG).y)
  }

  @Test
  fun `a style sheet rule for a row aligns its cells`(): Unit = timeoutRunBlocking(context = Dispatchers.UI) {
    val pane = layOut(row(cellStyle = ""), styleSheet = "tr { vertical-align: top; }")

    assertThat(pane.bounds(SHORT).y).isEqualTo(pane.bounds(LONG).y)
  }

  @Test
  fun `a style sheet rule for another class keeps the cell centered`(): Unit = timeoutRunBlocking(context = Dispatchers.UI) {
    val pane = layOut(row(cellStyle = "", cellAttributes = "class=\"name\""), styleSheet = "td.other { vertical-align: top; }")

    assertThat(pane.bounds(SHORT).y).isGreaterThan(pane.bounds(LONG).y)
  }

  @Test
  fun `a style sheet rule for the table keeps its cells centered`(): Unit = timeoutRunBlocking(context = Dispatchers.UI) {
    val pane = layOut(row(cellStyle = ""), styleSheet = "table { vertical-align: top; }")

    assertThat(pane.bounds(SHORT).y).isGreaterThan(pane.bounds(LONG).y)
  }

  @Test
  fun `a style sheet rule added after the parse aligns the cells after the pane reloads its style sheets`(): Unit =
    timeoutRunBlocking(context = Dispatchers.UI) {
      var styleSheet = ""
      val pane = layOut(row(cellStyle = "")) { StyleSheetUtil.loadStyleSheet(styleSheet) }
      assertThat(pane.bounds(SHORT).y).describedAs("before the rule").isGreaterThan(pane.bounds(LONG).y)

      styleSheet = "td { vertical-align: top; }"
      pane.reloadCssStylesheets()

      assertThat(pane.bounds(SHORT).y).isEqualTo(pane.bounds(LONG).y)
    }

  private fun layOut(body: String, styleSheet: String = "", styleSheetProvider: () -> StyleSheet = { StyleSheet() }): JBHtmlPane =
    JBHtmlPane(
      JBHtmlPaneStyleConfiguration.builder().build(),
      JBHtmlPaneConfiguration.builder().customStyleSheet(styleSheet).customStyleSheetProvider { styleSheetProvider() }.build(),
    ).apply {
      text = "<html><body>$body</body></html>"
      setSize(PANE_WIDTH, Int.MAX_VALUE / 2)
      setSize(PANE_WIDTH, preferredSize.height)
    }

  private fun paint(pane: JBHtmlPane): BufferedImage {
    val image = BufferedImage(pane.width, pane.height, BufferedImage.TYPE_INT_ARGB)
    val graphics = image.createGraphics()
    try {
      pane.paint(graphics)
    }
    finally {
      graphics.dispose()
    }
    return image
  }

  private fun row(cellStyle: String, rowStyle: String = "", cellAttributes: String = ""): String =
    "<table><tr style=\"$rowStyle\"><td $cellAttributes style=\"$cellStyle\">$SHORT</td><td>$LONG_TEXT</td></tr></table>"

  private fun JBHtmlPane.bounds(word: String): Rectangle2D {
    val text = document.getText(0, document.length)
    return modelToView2D(text.indexOf(word))
  }

  private companion object {
    const val PANE_WIDTH = 300
    const val SHORT = "Short"
    const val LONG = "Long"
    const val LONG_END = "End"
    val LONG_TEXT = "$LONG ${"text of the second cell, ".repeat(8)}$LONG_END"
  }
}
