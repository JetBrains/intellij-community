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
import java.awt.Graphics
import java.awt.Rectangle
import java.awt.Shape
import javax.swing.text.Element
import javax.swing.text.ParagraphView
import javax.swing.text.Position
import javax.swing.text.StyleConstants
import javax.swing.text.View
import javax.swing.text.html.HTML
import javax.swing.text.html.ImageView

/** The [ExtendableHTMLViewFactory.Extensions.WORD_WRAP] extension in a [JBHtmlPane]. */
@TestApplication
internal class HtmlWordWrapTest {
  @Test
  fun `a word wider than the pane wraps at a character`(): Unit = timeoutRunBlocking(context = Dispatchers.UI) {
    val word = "x".repeat(400)
    val pane = layOut("<p>$word</p>")

    assertThat(pane.paragraph(word).viewCount).describedAs("the rows of the word").isGreaterThan(1)
  }

  @Test
  fun `a paragraph keeps its CSS line height`(): Unit = timeoutRunBlocking(context = Dispatchers.UI) {
    val normal = layOut("<p style=\"margin: 0; padding: 0\">Text</p>").paragraphHeight("Text")
    val doubled = layOut("<p style=\"margin: 0; padding: 0; line-height: 200%\">Text</p>").paragraphHeight("Text")

    assertThat(doubled).isGreaterThan(normal * 1.5f)
  }

  @Test
  fun `the text of a centered table column stays in the middle of its cell`(): Unit =
    timeoutRunBlocking(context = Dispatchers.UI) {
      val pane = layOut("<table><tr><th>A long column title</th></tr><tr><td align=\"center\">x</td></tr></table>")
      val text = pane.document.getText(0, pane.document.length)
      val titleStart = pane.modelToView2D(text.indexOf("A long")).x
      val titleEnd = pane.modelToView2D(text.indexOf("title") + "title".length).x
      val cellText = pane.modelToView2D(text.indexOf("x")).x

      assertThat(cellText).isGreaterThan(titleStart + (titleEnd - titleStart) / 3)
    }

  @Test
  fun `a paragraph keeps its CSS width`(): Unit = timeoutRunBlocking(context = Dispatchers.UI) {
    val pane = layOut("<p style=\"width: 100px\">$SHORT_TEXT</p>")

    assertThat(pane.paragraph(SHORT_TEXT).viewCount).describedAs("the rows of the paragraph").isGreaterThan(1)
  }

  @Test
  fun `a short column of a table with one long column keeps its words whole`(): Unit =
    timeoutRunBlocking(context = Dispatchers.UI) {
      val pane = layOut(table("Area" to LONG_TEXT, "Project settings" to LONG_TEXT, "Schedule" to LONG_TEXT))
      val text = pane.document.getText(0, pane.document.length)

      val paragraphs = pane.cellParagraphs()
      assertThat(paragraphs).hasSize(8)
      for (paragraph in paragraphs) {
        val cellText = text.substring(paragraph.startOffset, paragraph.endOffset.coerceAtMost(text.length)).trim()
        for (row in 1 until paragraph.viewCount) {
          val rowStart = paragraph.getView(row).startOffset
          assertThat(text[rowStart - 1].isWhitespace())
            .describedAs("a row of '$cellText' starts inside a word").isTrue()
        }
      }
    }

  @Test
  fun `a phone number keeps its hyphens on one row in a document with a character above 255`(): Unit =
    timeoutRunBlocking(context = Dispatchers.UI) {
      val pane = layOut(table("+49-30-555-0102" to LONG_TEXT, "€98,500" to LONG_TEXT))

      assertThat(pane.paragraph("+49-30-555-0102").viewCount).describedAs("the rows of the phone number").isEqualTo(1)
    }

  @Test
  fun `a no-break space and a zero width space end a word of a table cell`(): Unit =
    timeoutRunBlocking(context = Dispatchers.UI) {
      val words = listOf("red green", "red\u00A0green", "red\u200Bgreen", "red-green")
      val pane = layOut(table(*words.map { it to LONG_TEXT }.toTypedArray()))
      val (spaced, noBreak, zeroWidth, hyphenated) = words.map { pane.paragraph(it).getMinimumSpan(View.X_AXIS) }

      assertThat(noBreak).describedAs("a no-break space").isEqualTo(spaced)
      assertThat(zeroWidth).describedAs("a zero width space").isEqualTo(spaced)
      assertThat(hyphenated).describedAs("a hyphen").isGreaterThan(spaced)
    }

  @Test
  fun `a word wider than 16 em wraps inside its cell`(): Unit = timeoutRunBlocking(context = Dispatchers.UI) {
    val pane = layOut(table("key" to "x".repeat(400)))

    val table = pane.ui.getRootView(pane).viewTree().first { it.tag() == HTML.Tag.TABLE }
    assertThat(table.getMinimumSpan(View.X_AXIS)).isLessThanOrEqualTo(PANE_WIDTH.toFloat())
  }

  @Test
  fun `a view whose forced break depends on the length stays in the row of its table cell`(): Unit =
    timeoutRunBlocking(context = Dispatchers.UI) {
      val pane = layOut("<table><tr><td>before <img src=\"image.png\"> after</td></tr></table>", LengthDependentImages)

      assertThat(pane.cellParagraphs().single().viewCount).describedAs("the rows of the cell").isEqualTo(1)
    }

  private fun layOut(body: String, vararg extensions: ExtendableHTMLViewFactory.Extension): JBHtmlPane =
    JBHtmlPane(
      JBHtmlPaneStyleConfiguration.builder().build(),
      JBHtmlPaneConfiguration.builder().extensions(*extensions, ExtendableHTMLViewFactory.Extensions.WORD_WRAP).build(),
    ).apply {
      text = "<html><body>$body</body></html>"
      setSize(PANE_WIDTH, Int.MAX_VALUE / 2)
      ui.getRootView(this).setSize(PANE_WIDTH.toFloat(), (Int.MAX_VALUE / 2).toFloat())
    }

  private fun table(vararg rows: Pair<String, String>): String =
    "<table><thead><tr><th>Name</th><th>Value</th></tr></thead><tbody>" +
    rows.joinToString("") { (name, value) -> "<tr><td>$name</td><td>$value</td></tr>" } +
    "</tbody></table>"

  private fun JBHtmlPane.paragraphHeight(paragraphText: String): Float =
    paragraph(paragraphText).getPreferredSpan(View.Y_AXIS)

  private fun JBHtmlPane.paragraph(paragraphText: String): ParagraphView {
    val text = document.getText(0, document.length)
    return ui.getRootView(this).viewTree().filterIsInstance<ParagraphView>()
      .single { text.substring(it.startOffset, it.endOffset.coerceAtMost(text.length)).trim() == paragraphText }
  }

  private fun JBHtmlPane.cellParagraphs(): List<ParagraphView> =
    ui.getRootView(this).viewTree()
      .filter { it.tag() == HTML.Tag.TD || it.tag() == HTML.Tag.TH }
      .flatMap { it.viewTree().filterIsInstance<ParagraphView>() }
      .toList()

  private fun View.viewTree(): Sequence<View> = sequence {
    yield(this@viewTree)
    for (index in 0 until viewCount) yieldAll(getView(index).viewTree())
  }

  private fun View.tag(): Any? = element.attributes.getAttribute(StyleConstants.NameAttribute)

  /** Replaces each image with a [LengthDependentBreakView]. */
  private object LengthDependentImages : ExtendableHTMLViewFactory.Extension {
    override fun invoke(element: Element, view: View): View? = if (view is ImageView) LengthDependentBreakView(element) else null
  }

  /** An inline view of a fixed size that forces a break when it is wider than the length, as a view that scales down. */
  private class LengthDependentBreakView(element: Element) : View(element) {
    override fun getPreferredSpan(axis: Int): Float = 16f

    override fun getBreakWeight(axis: Int, pos: Float, len: Float): Int = when {
      axis != X_AXIS -> BadBreakWeight
      getPreferredSpan(X_AXIS) > len -> ForcedBreakWeight
      else -> GoodBreakWeight
    }

    override fun paint(g: Graphics, allocation: Shape) = Unit

    override fun modelToView(pos: Int, a: Shape, b: Position.Bias?): Shape =
      a.bounds.let { Rectangle(if (pos == endOffset) it.x + it.width else it.x, it.y, 0, it.height) }

    override fun viewToModel(x: Float, y: Float, a: Shape, biasReturn: Array<Position.Bias>): Int {
      biasReturn[0] = Position.Bias.Forward
      return startOffset
    }
  }

  private companion object {
    /** The width of the pane, 42 em of a 13 px font. */
    const val PANE_WIDTH = 546

    /** A text that fits in one row of the pane. */
    const val SHORT_TEXT = "The migration moves the settings of each project"

    val LONG_TEXT = "$SHORT_TEXT to the new storage and keeps the old files as a backup. ".repeat(3)
  }
}
