// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.markdown.utils

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class ClipboardHtmlMarkdownTest {

  /** Google Docs wraps its copy in a `b` that is not bold, and writes each format as an inline style. */
  @Test
  fun inlineStylesOfAGoogleDocsCopyGiveTheirMarkdown() {
    val html = """
      <meta charset="utf-8"><b style="font-weight:normal;" id="docs-internal-guid-1"><p dir="ltr" style="line-height:1.38;margin-top:0pt;">
      <span style="font-size:11pt;font-family:Arial,sans-serif;font-weight:400;font-style:normal;">Plain </span>
      <span style="font-size:11pt;font-family:Arial,sans-serif;font-weight:700;">bold</span><span style="font-family:Arial;font-weight:400;"> and </span>
      <span style="font-family:Arial;font-weight:400;font-style:italic;">italic</span><span style="font-family:Arial;"> and </span>
      <span style="font-family:'Courier New',monospace;">code</span><span style="font-family:Arial;"> and </span>
      <span style="text-decoration:line-through;">gone</span><span style="font-family:Arial;"> with </span>
      <a href="https://example.com/doc" style="text-decoration:none;"><span style="text-decoration:underline;">a link</span></a></p></b>
    """.trimIndent()

    assertThat(markdown(html)).isEqualTo("Plain **bold** and *italic* and `code` and ~~gone~~ with [a link](https://example.com/doc)")
  }

  /** Google Docs puts a paragraph into each item, and a nested list right into the outer list. */
  @Test
  fun aGoogleDocsListStaysTightAndKeepsItsNesting() {
    val html = "<ul><li><p><span>First</span></p></li><ul><li><p><span>Nested</span></p></li></ul><li><p><span>Second</span></p></li></ul>"

    assertThat(markdown(html)).isEqualTo("- First\n  - Nested\n- Second")
  }

  @Test
  fun blocksOfARenderedPageGiveTheirMarkdown() {
    val html = """
      <h2>Setup</h2><p>Run <code>make</code> first.</p><pre><code>make all
      make test</code></pre><blockquote><p>Note</p></blockquote><hr>
      <table><thead><tr><th>Key</th><th><b>Value</b></th></tr></thead><tbody><tr><td>a</td><td><strong>1</strong></td></tr></tbody></table>
      <ol start="3"><li>three</li><li>four</li></ol>
    """.trimIndent()

    assertThat(markdown(html)).isEqualTo(
      """
      ## Setup

      Run `make` first.

      ```
      make all
      make test
      ```

      > Note

      ---

      | Key | Value |
      | --- | --- |
      | a | **1** |

      3. three
      4. four
      """.trimIndent()
    )
  }

  /** Google Docs and Word write a paragraph for each line of a cell, and a web page puts blocks or lists into a cell. */
  @Test
  fun theBlocksOfATableCellStayApart() {
    val html = "<table><tr><th>Name</th><th>Notes</th></tr><tr><td><p>Line one</p><p>Line two</p></td><td><div>Alice</div><div>Admin</div></td></tr>" +
               "<tr><td><ul><li>a</li><li>b</li></ul></td><td><b>x</b></td></tr></table>"

    assertThat(markdown(html)).isEqualTo("| Name | Notes |\n| --- | --- |\n| Line one Line two | Alice Admin |\n| a b | **x** |")
  }

  @Test
  fun checkBoxesOfATaskListAreTaskMarkers() {
    val html = """<ul><li><input type="checkbox" checked disabled> Done</li><li><input type="checkbox" disabled> Todo</li></ul>"""

    assertThat(markdown(html)).isEqualTo("- [x] Done\n- [ ] Todo")
  }

  @Test
  fun linkKeepsOnlyWebAndMailDestinations() {
    val html = """<p><b>See</b> <a href="https://example.com">https://example.com</a>, <a href="/relative">this</a>, <a href="#top">top</a>, """ +
               """and <a href="mailto:me@example.com">mail</a>.</p>"""

    assertThat(markdown(html)).isEqualTo("**See** https://example.com, this, top, and [mail](mailto:me@example.com).")
  }

  @Test
  fun lineBreaksKeepTheirLinesAndTwoInARowEndAParagraph() {
    assertThat(markdown("<div>Hi <b>there</b><br>you<br><br>Bye</div>")).isEqualTo("Hi **there**\\\nyou\n\nBye")
  }

  @Test
  fun whiteSpaceCollapsesAsABrowserShowsIt() {
    assertThat(markdown("<p>\n  <b>one</b>\n  two&nbsp;&nbsp;three  </p>\n<p>  <i>four</i>  </p>")).isEqualTo("**one** two three\n\n*four*")
  }

  /** Safari puts a line break at the edges of a copy. Hidden text, styles, and scripts are no text of the copy. */
  @Test
  fun edgeLineBreaksAndHiddenContentAddNothing() {
    val html = """<style>p { color: red }</style><br class="Apple-interchange-newline"><p><i>shown</i><span style="display:none">hidden</span>""" +
               """<script>alert(1)</script></p><br class="Apple-interchange-newline">"""

    assertThat(markdown(html)).isEqualTo("*shown*")
  }

  @Test
  fun aLineBreakBeforeABlockAddsNoBackslash() {
    assertThat(markdown("<div><b>Title</b><br><ul><li>item</li></ul></div>")).isEqualTo("**Title**\n\n- item")
  }

  /** A copy from an IDE editor or from Visual Studio Code is one code block. Its plain text serves the paste. */
  @Test
  fun aCopyOfCodeOnlyGivesNoMarkdown() {
    val ide = """<html><head><meta http-equiv="content-type" content="text/html; charset=UTF-8"></head><body>""" +
              """<div style="background-color:#1e1f22;color:#bcbec4"><pre style="font-family:'JetBrains Mono',monospace;font-size:9.8pt;">""" +
              """<span style="color:#cf8e6d;">val </span>x = <span style="color:#2aacb8;">1</span><br>println(x)</pre></div></body></html>"""
    val vsCode = """<div style="color: #cccccc;font-family: Menlo, Monaco, 'Courier New', monospace;white-space: pre;">""" +
                 """<div><span style="color: #569cd6;">fun</span><span> main() {</span></div><div><span>    println()</span></div><div><span>}</span></div></div>"""

    assertThat(markdown(ide)).isNull()
    assertThat(markdown(vsCode)).isNull()
  }

  /** A code editor writes one line block for each line of its code block. */
  @Test
  fun aPreformattedBlockInAMonospacedFontIsACodeBlock() {
    val html = """<p><b>Run</b> this:</p><div style="font-family: Menlo, monospace; white-space: pre;"><div>fun main() {</div>""" +
               """<div>&nbsp;&nbsp;println()</div><div><br></div><div>}</div></div>"""

    assertThat(markdown(html)).isEqualTo("**Run** this:\n\n```\nfun main() {\n  println()\n\n}\n```")
  }

  @Test
  fun htmlWithoutFormattingGivesNoMarkdown() {
    assertThat(markdown("<p>Just <span style=\"font-weight:400\">text</span></p><p>More</p>", plainText = "Just text\n\nMore")).isNull()
  }

  /** A plain text copy in the IDE gives its text as the HTML flavor too. Its markup characters are text. */
  @Test
  fun anHtmlFlavorEqualToThePlainTextGivesNoMarkdown() {
    val text = "Wrap it in <b>bold</b> tags"

    assertThat(markdown(text, plainText = text)).isNull()
  }

  /** On Windows, the `String` HTML flavor of a browser copy starts with the CF_HTML header. */
  @Test
  fun theCfHtmlHeaderOfAWindowsCopyAddsNothing() {
    val html = cfHtml(YOUTRACK_ISSUE_LINK, lineSeparator = "\r\n")

    assertThat(markdown(html, plainText = "IJPL-263686")).isEqualTo("[IJPL-263686](https://youtrack.jetbrains.com/issue/IJPL-263686)")
  }

  /** The JDK can change the line separators of the header, so the header ends at its last line, not at its offset. */
  @Test
  fun aCfHtmlHeaderWithLineFeedsOnlyAddsNothing() {
    val html = cfHtml(YOUTRACK_ISSUE_LINK, lineSeparator = "\n")

    assertThat(markdown(html, plainText = "IJPL-263686")).isEqualTo("[IJPL-263686](https://youtrack.jetbrains.com/issue/IJPL-263686)")
  }

  private fun markdown(html: String, plainText: String? = null): String? = ClipboardHtmlMarkdown.of(html, plainText)

  /** The CF_HTML text of [fragment], with the header of a YouTrack copy on Windows. */
  private fun cfHtml(fragment: String, lineSeparator: String): String {
    val header = listOf(
      "Version:0.9",
      "StartHTML:0000000226",
      "EndHTML:0000000411",
      "StartFragment:0000000262",
      "EndFragment:0000000375",
      "SourceURL:https://youtrack.jetbrains.com/issue/IJPL-263686/Rework-the-Swing-bindings-of-the-code-review-collab-tools-UI",
    )
    return header.joinToString(lineSeparator, postfix = lineSeparator) +
           "<html><body>\r\n<!--StartFragment-->$fragment<!--EndFragment-->\r\n</body>\r\n</html>"
  }
}

private const val YOUTRACK_ISSUE_LINK = """<a href="https://youtrack.jetbrains.com/issue/IJPL-263686">IJPL-263686</a>"""
