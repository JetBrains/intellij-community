// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.documentation

import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * Checks the HTML output of [DocumentationHtmlUtil.wrapInlineContentNextToParagraphs] in rendered docs.
 */
@TestApplication
internal class DocumentationHtmlParagraphsTest {
  @Test
  fun `plain text stays unchanged`() {
    assertWrapped("First line<br>Second <b>line</b>", "First line<br>Second <b>line</b>")
  }

  @Test
  fun `text next to a block without a paragraph stays unchanged`() {
    assertWrapped("<div>Text<ul><li>Item</li></ul>More text</div>", "<div>Text<ul><li>Item</li></ul>More text</div>")
  }

  @Test
  fun `first javadoc paragraph is wrapped`() {
    assertWrapped(
      "<div class='content'>\nFirst <code>line</code>\nof text\n<p>\nSecond paragraph\n</div>",
      "<div class=\"content\"><p>\nFirst <code>line</code>\nof text\n</p><p>\nSecond paragraph\n</p></div>",
    )
  }

  @Test
  fun `text after a paragraph and a list is wrapped`() {
    assertWrapped(
      "<div><p>Paragraph</p><ul><li>Item</li></ul>Tail <i>text</i></div>",
      "<div><p>Paragraph</p><ul><li>Item</li></ul><p>Tail <i>text</i></p></div>",
    )
  }

  @Test
  fun `line breaks between paragraphs are not wrapped`() {
    assertWrapped("<div><p>First</p><br>\n<p>Second</p></div>", "<div><p>First</p><br>\n<p>Second</p></div>")
  }

  @Test
  fun `text in a body with a paragraph is wrapped`() {
    assertWrapped("Title<p>Details", "<p>Title</p><p>Details</p>")
  }

  @Test
  fun `text next to a paragraph in an inline element is wrapped`() {
    assertWrapped(
      "<div><ul><li>Item</li></ul><span>Text<p>Paragraph</p></span></div>",
      "<div><ul><li>Item</li></ul><span><p>Text</p><p>Paragraph</p></span></div>",
    )
  }

  @Test
  fun `inline element with a paragraph is not wrapped`() {
    assertWrapped(
      "<div><p>A</p><span>Text<p>B</p></span></div>",
      "<div><p>A</p><span><p>Text</p><p>B</p></span></div>",
    )
  }

  @Test
  fun `inline element with a list is not wrapped`() {
    assertWrapped(
      "<div><p>A</p><span>Text<ul><li>x</li></ul></span></div>",
      "<div><p>A</p><span>Text<ul><li>x</li></ul></span></div>",
    )
  }

  @Test
  fun `summary is not wrapped`() {
    assertWrapped(
      "<details><summary>Title</summary><p>Body</p></details>",
      "<details><summary>Title</summary><p>Body</p></details>",
    )
  }

  private fun assertWrapped(input: String, expectedBody: String): Unit = timeoutRunBlocking {
    val actualBody = renderInlineDocumentation(input)
      .substringAfter("<body>")
      .substringBefore("</body>")
    assertThat(actualBody).isEqualTo(expectedBody)
  }
}
