// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.documentation

import com.intellij.codeInsight.documentation.render.DocRenderPassFactory
import com.intellij.openapi.application.UI
import com.intellij.openapi.application.readAction
import com.intellij.openapi.util.TextRange
import com.intellij.platform.backend.documentation.DocumentationTarget
import com.intellij.platform.backend.documentation.InlineDocumentation
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.awt.Dimension
import java.awt.Rectangle
import java.awt.Shape
import javax.swing.text.ParagraphView
import javax.swing.text.View

/**
 * Lays out HTML in [DocumentationEditorPane] and compares the text rows with each other.
 * The tests compare rows, not pixel values, so they do not depend on the font of the machine.
 *
 * By default, the HTML goes through [DocumentationManager.decorate], as in the documentation popup.
 * With `rendered = true`, the HTML goes through [DocRenderPassFactory.calcText], as in rendered docs.
 */
@TestApplication
internal class DocumentationPaneLayoutTest {
  @Test
  fun `first javadoc paragraph has the line height of the next paragraph`(): Unit = timeoutRunBlocking {
    val paragraphs = layOut("$DEFINITION<div class='content'>\n$TEXT_1\n<p>\n$TEXT_2\n</div>").content()
    assertThat(paragraphs).describedAs(dump(paragraphs)).hasSize(2)
    assertMultipleRows(paragraphs)
    assertThat(paragraphs.flatten().map { it.height }.distinct()).describedAs(dump(paragraphs)).hasSize(1)
  }

  @Test
  fun `first javadoc paragraph in rendered docs has the line height of the next paragraph`(): Unit = timeoutRunBlocking {
    val paragraphs = layOut("<div class='content'>\n$TEXT_1\n<p>\n$TEXT_2\n</div>", rendered = true)
    assertThat(paragraphs).describedAs(dump(paragraphs)).hasSize(2)
    assertMultipleRows(paragraphs)
    assertThat(paragraphs.flatten().map { it.height }.distinct()).describedAs(dump(paragraphs)).hasSize(1)
  }

  @Test
  fun `gaps between paragraphs are equal`(): Unit = timeoutRunBlocking {
    val paragraphs = layOut("$DEFINITION<div class='content'>\n$TEXT_1\n<p>\n$TEXT_2\n<p>\n$TEXT_3\n</div>").content()
    assertThat(paragraphs).describedAs(dump(paragraphs)).hasSize(3)
    val gaps = paragraphs.zipWithNext { previous, next -> next.first().top - previous.last().bottom }
    assertThat(gaps.distinct()).describedAs(dump(paragraphs)).hasSize(1)
    assertThat(gaps.first()).describedAs(dump(paragraphs)).isPositive()
  }

  @Test
  fun `text after a list has the line height of paragraphs`(): Unit = timeoutRunBlocking {
    val paragraphs = layOut("$DEFINITION<div class='content'><p>$TEXT_1</p><ul><li>Short item</li></ul>$TEXT_2<p>$TEXT_3</div>").content()
    assertThat(paragraphs).describedAs(dump(paragraphs)).hasSize(4)
    assertMultipleRows(listOf(paragraphs[2]))
    assertThat(paragraphs.flatten().map { it.height }.distinct()).describedAs(dump(paragraphs)).hasSize(1)
  }

  @Test
  fun `list items have the line height of paragraphs`(): Unit = timeoutRunBlocking {
    val paragraphs = layOut("$DEFINITION<div class='content'><p>$TEXT_1</p><ul><li>$TEXT_2</li><li>Short item</li></ul></div>").content()
    assertThat(paragraphs).describedAs(dump(paragraphs)).hasSize(3)
    assertMultipleRows(paragraphs.take(2))
    assertThat(paragraphs.flatten().map { it.height }.distinct()).describedAs(dump(paragraphs)).hasSize(1)
  }

  @Test
  fun `code block keeps its own line height`(): Unit = timeoutRunBlocking {
    val paragraphs = layOut("$DEFINITION<div class='content'><p>$TEXT_1</p><pre><code>$CODE</code></pre><p>$TEXT_2</p></div>").content()
    val rows = paragraphs.flatten()
    val codeRows = rows.filter { it.text.startsWith("val ") }
    val textRows = rows - codeRows.toSet()
    assertThat(codeRows).describedAs(dump(paragraphs)).hasSize(CODE.lines().size)
    assertThat(codeRows.map { it.height }.distinct()).describedAs(dump(paragraphs)).hasSize(1)
    assertThat(codeRows.zipWithNext { previous, next -> next.top - previous.top }.distinct())
      .describedAs(dump(paragraphs))
      .containsExactly(codeRows.first().height)
    assertThat(textRows.map { it.height }.distinct()).describedAs(dump(paragraphs)).hasSize(1)
  }

  @Test
  fun `inline code changes only the height of its row`(): Unit = timeoutRunBlocking {
    val paragraphs = layOut("$DEFINITION<div class='content'><p>$TEXT_1 Use <code>inlineCode</code> here. $TEXT_2</p></div>").content()
    assertThat(paragraphs).describedAs(dump(paragraphs)).hasSize(1)
    val (codeRows, textRows) = paragraphs.single().partition { "inlineCode" in it.text }
    assertThat(codeRows).describedAs(dump(paragraphs)).hasSize(1)
    assertThat(textRows.map { it.height }.distinct()).describedAs(dump(paragraphs)).hasSize(1)
    assertThat(codeRows.single().height).describedAs(dump(paragraphs)).isGreaterThanOrEqualTo(textRows.first().height)
  }

  @Test
  fun `kdoc div after a list has the line height of paragraphs`(): Unit = timeoutRunBlocking {
    // The KDoc renderer replaces `<div>` with `<span>`.
    val paragraphs = layOut("$DEFINITION<div class='content'>$KDOC_LIST\n<span>\n$TEXT_1\n<p>\n$TEXT_2\n</span></div>").content()
    assertThat(paragraphs).describedAs(dump(paragraphs)).hasSize(4)
    assertMultipleRows(paragraphs.drop(2))
    assertThat(paragraphs.flatten().map { it.height }.distinct()).describedAs(dump(paragraphs)).hasSize(1)
  }

  @Test
  fun `kdoc div with a list adds no space before the list`(): Unit = timeoutRunBlocking {
    val reference = layOut("$DEFINITION<div class='content'>$KDOC_LIST\n$TEXT_1\n<p>\n$TEXT_2\n</div>")
    val paragraphs = layOut("$DEFINITION<div class='content'><span>\n$KDOC_LIST\n$TEXT_1\n<p>\n$TEXT_2\n</span></div>")
    assertThat(paragraphs.content()).describedAs(dump(paragraphs)).hasSize(4)
    assertThat(paragraphs.content().first().first().top).describedAs("${dump(paragraphs)}\n${dump(reference)}")
      .isEqualTo(reference.content().first().first().top)
    assertThat(paragraphs.content().flatten().map { it.height }.distinct()).describedAs(dump(paragraphs)).hasSize(1)
  }

  @Test
  fun `plain text keeps the default line height`(): Unit = timeoutRunBlocking {
    val plain = layOut(TEXT_1, rendered = true)
    val paragraph = layOut("<p>$TEXT_1</p>", rendered = true)
    assertMultipleRows(plain)
    assertThat(plain.flatten().map { it.height }.distinct()).describedAs(dump(plain)).hasSize(1)
    assertThat(plain.first().first().height).describedAs("${dump(plain)}\n${dump(paragraph)}")
      .isLessThan(paragraph.first().first().height)
  }

  @Test
  fun `plain text with line breaks keeps the default line height`(): Unit = timeoutRunBlocking {
    val defaultHeight = layOut(TEXT_1, rendered = true).first().first().height
    val paragraphs = layOut("First line<br>Second line<br>$TEXT_2", rendered = true)
    assertThat(paragraphs.flatten().map { it.height }.distinct()).describedAs(dump(paragraphs)).containsExactly(defaultHeight)
  }

  @Test
  fun `plain text next to a list keeps the default line height`(): Unit = timeoutRunBlocking {
    val defaultHeight = layOut(TEXT_1, rendered = true).first().first().height
    val paragraphs = layOut("<div>$TEXT_1<ul><li>Short item</li></ul>$TEXT_2</div>", rendered = true)
    assertThat(paragraphs).describedAs(dump(paragraphs)).hasSize(3)
    assertThat(listOf(paragraphs[0], paragraphs[2]).flatten().map { it.height }.distinct())
      .describedAs(dump(paragraphs))
      .containsExactly(defaultHeight)
  }

  @Test
  fun `plain text before a paragraph has the line height of the paragraph`(): Unit = timeoutRunBlocking {
    val paragraphs = layOut("$TEXT_1<p>$TEXT_2", rendered = true)
    assertThat(paragraphs).describedAs(dump(paragraphs)).hasSize(2)
    assertThat(paragraphs.flatten().map { it.height }.distinct()).describedAs(dump(paragraphs)).hasSize(1)
  }
}

private const val PANE_WIDTH = 300

private const val DEFINITION = "<div class='definition'><pre>public class Foo</pre></div>"

private const val TEXT_1 = "Register all domains for the platform account on the given standard account. " +
                           "There is a question here on whether disabled domains should propagate and possibly override them."

private const val TEXT_2 = "Unlike other entry points, this one is not called by the service endpoint. " +
                           "Rather, this is called through a queue scheduler when an account change is made."

private const val TEXT_3 = "The scheduler will add the request back into the queue for later processing " +
                           "when an error occurs during the processing of the request."

private const val CODE = "val first = 1\nval second = 2\nval third = 3"

private const val KDOC_LIST = "<ul>\n      <li>First item\n      <li>Second item\n</ul>"

private class Row(val top: Int, val height: Int, val text: String) {
  val bottom: Int get() = top + height

  override fun toString(): String = "$top+$height '$text'"
}

/**
 * Returns the non-blank text rows of each paragraph in the document order.
 */
private suspend fun layOut(content: String, rendered: Boolean = false): List<List<Row>> {
  val html = "<html><body>$content</body></html>"
  val text =
    if (rendered) renderInlineDocumentation(html)
    else DocumentationManager.decorate(html, null, null)
  return withContext(Dispatchers.UI) { layOutInPane(text) }
}

private fun layOutInPane(text: String): List<List<Row>> {
  val pane = object : DocumentationEditorPane(emptyMap(), { null }, { null }) {}
  return try {
    pane.text = text
    pane.size = Dimension(PANE_WIDTH, Short.MAX_VALUE.toInt())
    val rootView = pane.ui.getRootView(pane)
    rootView.setSize(pane.width.toFloat(), pane.height.toFloat())
    val paragraphs = mutableListOf<List<Row>>()
    collectParagraphs(rootView, Rectangle(0, 0, pane.width, pane.height), paragraphs)
    paragraphs.filter { it.isNotEmpty() }
  }
  finally {
    pane.dispose()
  }
}

/**
 * Returns [html] as rendered docs show it.
 */
internal suspend fun renderInlineDocumentation(html: String): String =
  readAction { DocRenderPassFactory.calcText(TextDocumentation(html)) }

private class TextDocumentation(private val html: String) : InlineDocumentation {
  override fun getDocumentationRange(): TextRange = TextRange.EMPTY_RANGE

  override fun getDocumentationOwnerRange(): TextRange? = null

  override fun renderText(): String = html

  override fun getOwnerTarget(): DocumentationTarget? = null
}

/**
 * Drops the paragraph of [DEFINITION].
 */
private fun List<List<Row>>.content(): List<List<Row>> {
  assertThat(first().first().text).describedAs(dump(this)).isEqualTo("public class Foo")
  return drop(1)
}

private fun collectParagraphs(view: View, allocation: Shape, paragraphs: MutableList<List<Row>>) {
  if (view is ParagraphView) {
    paragraphs += (0 until view.viewCount).mapNotNull { index ->
      val bounds = view.getChildAllocation(index, allocation)?.bounds ?: return@mapNotNull null
      val row = view.getView(index)
      val text = view.document.getText(row.startOffset, row.endOffset - row.startOffset)
        .replace("\u200B", "")
        .trim()
      if (text.isEmpty()) null else Row(bounds.y, bounds.height, text)
    }
    return
  }
  for (index in 0 until view.viewCount) {
    val childAllocation = view.getChildAllocation(index, allocation) ?: continue
    collectParagraphs(view.getView(index), childAllocation, paragraphs)
  }
}

private fun assertMultipleRows(paragraphs: List<List<Row>>) {
  for (paragraph in paragraphs) {
    assertThat(paragraph).describedAs(dump(paragraphs)).hasSizeGreaterThan(1)
  }
}

private fun dump(paragraphs: List<List<Row>>): String =
  paragraphs.withIndex().joinToString("\n") { (index, rows) -> "paragraph $index:\n  " + rows.joinToString("\n  ") }
