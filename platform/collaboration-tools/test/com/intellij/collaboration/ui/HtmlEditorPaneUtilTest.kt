// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.collaboration.ui

import com.intellij.openapi.application.UI
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.util.ui.UIUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.awt.Rectangle
import java.awt.Shape
import java.awt.image.BufferedImage
import java.io.StringReader
import javax.swing.JEditorPane
import javax.swing.text.Element
import javax.swing.text.StyleConstants
import javax.swing.text.View
import javax.swing.text.html.HTML
import javax.swing.text.html.HTMLDocument
import javax.swing.text.html.HTMLEditorKit

@TestApplication
class HtmlEditorPaneUtilTest {
  @Test
  fun `content tooltip keeps the forced line break of br`() {
    val kit = HTMLEditorKit()
    val document = kit.createDefaultDocument() as HTMLDocument
    kit.read(StringReader("<html><body>title<br>description</body></html>"), document, 0)
    val brElement = findElement(document.defaultRootElement, HTML.Tag.BR.toString())!!
    val defaultView = kit.viewFactory.create(brElement)

    val view = HtmlEditorPaneUtil.CONTENT_TOOLTIP(brElement, defaultView) ?: defaultView

    assertThat(view.getBreakWeight(View.X_AXIS, 0f, 100f)).isEqualTo(View.ForcedBreakWeight)
  }

  @Test
  fun `a line in the bounds color separates the body rows of a table and not the header row from the text above`(): Unit =
    timeoutRunBlocking {
      withContext(Dispatchers.UI) {
        val pane = SimpleHtmlPane(addBrowserListener = false).apply {
          setHtmlBody("<p>Before</p>" + table("Area" to "Settings", "Schedule" to "Weekly", "Owner" to "Team"))
        }
        val image = layOutAndPaint(pane, NARROW_WIDTH)
        val rows = pane.rowBounds()
        val rule = UIUtil.getBoundsColor().rgb

        assertThat(rows).hasSize(4)
        val header = rows.first()
        assertThat((header.x until header.x + header.width).map { image.getRGB(it, header.y) })
          .describedAs("the top of the header row").doesNotContain(rule)
        for (row in rows.drop(1)) {
          for (x in listOf(row.x, row.x + row.width / 2, row.x + row.width - 1)) {
            assertThat(image.getRGB(x, row.y)).describedAs("the top of the row $row at x $x").isEqualTo(rule)
          }
        }
      }
    }

  // https://youtrack.jetbrains.com/issue/IJPL-264418
  @Test
  fun `the text of each table cell starts at the top of its row`(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.UI) {
      val pane = SimpleHtmlPane(addBrowserListener = false).apply {
        setHtmlBody(table("Area" to "Settings ".repeat(20) + "End"))
      }
      layOutAndPaint(pane, NARROW_WIDTH)
      val text = pane.document.getText(0, pane.document.length)
      val name = pane.modelToView2D(text.indexOf("Area"))
      val value = pane.modelToView2D(text.indexOf("Settings"))
      val valueEnd = pane.modelToView2D(text.indexOf("End"))

      assertThat(valueEnd.y).describedAs("the value has more than one line").isGreaterThan(value.maxY)
      assertThat(name.y).isEqualTo(value.y)
    }
  }

  @Test
  fun `a table cell keeps the alignment of its valign`(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.UI) {
      val pane = SimpleHtmlPane(addBrowserListener = false).apply {
        setHtmlBody("<table><tr><td valign=\"bottom\">Area</td><td>${"Settings ".repeat(20)}End</td></tr></table>")
      }
      layOutAndPaint(pane, NARROW_WIDTH)
      val text = pane.document.getText(0, pane.document.length)
      val name = pane.modelToView2D(text.indexOf("Area"))
      val valueEnd = pane.modelToView2D(text.indexOf("End"))

      assertThat(name.y).isEqualTo(valueEnd.y)
    }
  }

  private fun layOutAndPaint(pane: JEditorPane, width: Int): BufferedImage {
    pane.setSize(width, Int.MAX_VALUE / 2)
    pane.setSize(width, pane.preferredSize.height)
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

  private fun JEditorPane.rowBounds(): List<Rectangle> {
    val rows = mutableListOf<Rectangle>()
    fun collect(view: View, allocation: Shape) {
      if (view.tag() == HTML.Tag.TR) {
        rows.add(allocation.bounds)
        return
      }
      for (index in 0 until view.viewCount) {
        view.getChildAllocation(index, allocation)?.let { collect(view.getView(index), it) }
      }
    }
    collect(ui.getRootView(this), Rectangle(insets.left, insets.top, width - insets.left - insets.right, height - insets.top - insets.bottom))
    return rows
  }

  private fun table(vararg rows: Pair<String, String>): String =
    "<table><thead><tr><th>Name</th><th>Value</th></tr></thead><tbody>" +
    rows.joinToString("") { (name, value) -> "<tr><td>$name</td><td>$value</td></tr>" } +
    "</tbody></table>"

  private fun View.tag(): Any? = element.attributes.getAttribute(StyleConstants.NameAttribute)

  private fun findElement(element: Element, name: String): Element? {
    if (element.name == name) return element
    return (0 until element.elementCount).firstNotNullOfOrNull { findElement(element.getElement(it), name) }
  }

  private companion object {
    const val NARROW_WIDTH = 320
  }
}
