// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.markdown.utils

import org.jetbrains.annotations.ApiStatus
import javax.swing.text.html.HTML

/**
 * Writes [SemanticNode]s as Markdown. It keeps the headings, paragraphs, lists, task markers, block quotes, code blocks,
 * tables, rules, links, emphasis, strikethrough, and inline code of the nodes.
 *
 * Markdown has no underline, subscript, or superscript, so such text keeps only its characters. A text that starts a
 * line as a block marker would, such as `1.` or `#`, gets a backslash before the marker.
 */
@ApiStatus.Internal
object SemanticMarkdown {

  /** The Markdown blocks of [nodes], separated by a blank line. */
  fun blocks(nodes: List<SemanticNode>): String = blockList(nodes).joinToString("\n\n")

  /** Each Markdown block of [nodes]. A run of inline nodes between the blocks is a paragraph of its own. */
  private fun blockList(nodes: List<SemanticNode>): List<String> {
    val blocks = ArrayList<String>()
    val inlineRun = ArrayList<SemanticNode>()
    fun flushInline() {
      if (inlineRun.isEmpty()) return
      paragraph(inlineRun).takeIf(String::isNotBlank)?.let(blocks::add)
      inlineRun.clear()
    }
    for (node in nodes) {
      when (node) {
        is SemanticNode.Block -> {
          flushInline()
          block(node).takeIf(String::isNotBlank)?.let(blocks::add)
        }
        SemanticNode.Rule -> {
          flushInline()
          blocks.add("---")
        }
        is SemanticNode.Text, is SemanticNode.TaskMarker, SemanticNode.LineBreak -> inlineRun.add(node)
      }
    }
    flushInline()
    return blocks
  }

  private fun block(block: SemanticNode.Block): String = when (block.tag) {
    HTML.Tag.H1, HTML.Tag.H2, HTML.Tag.H3, HTML.Tag.H4, HTML.Tag.H5, HTML.Tag.H6 -> {
      val level = block.tag.toString().removePrefix("h").toInt()
      "#".repeat(level) + " " + inline(block.children, lineBreak = " ")
    }
    HTML.Tag.UL, HTML.Tag.OL -> list(block)
    HTML.Tag.BLOCKQUOTE -> blocks(block.children).lines().joinToString("\n") { if (it.isEmpty()) ">" else "> $it" }
    HTML.Tag.PRE -> fence(codeText(block.children).removeSuffix("\n"))
    HTML.Tag.TABLE -> table(block)
    else -> blocks(block.children)
  }

  /**
   * A list. A loose list, whose items hold paragraphs, has a blank line between its items. A line of an item after
   * its first line is indented to the item text, so it stays in the item.
   */
  private fun list(list: SemanticNode.Block): String {
    val items = list.children.filterIsInstance<SemanticNode.Block>()
    val loose = items.any { item -> item.children.any { it is SemanticNode.Block && it.tag == HTML.Tag.P } }
    return items.mapIndexed { index, item ->
      val marker = if (list.tag == HTML.Tag.OL) "${list.number + index}. " else "- "
      val content = blockList(item.children).joinToString(if (loose) "\n\n" else "\n")
      val indent = " ".repeat(marker.length)
      content.lines().withIndex().joinToString("\n") { (line, text) ->
        when {
          line == 0 -> marker + text
          text.isEmpty() -> ""
          else -> indent + text
        }
      }
    }.joinToString(if (loose) "\n\n" else "\n")
  }

  /**
   * A table. Its first row is the header row, as Markdown has no table without one. A row with fewer cells gets
   * empty cells. A line break in a cell is a space.
   */
  private fun table(table: SemanticNode.Block): String {
    val captions = table.children.filter { it is SemanticNode.Block && it.tag == HTML.Tag.CAPTION }
    val rows = table.children.filterIsInstance<SemanticNode.Block>().filter { it.tag == HTML.Tag.TR }.map { row ->
      row.children.filterIsInstance<SemanticNode.Block>().map { cell -> inline(cell.children, lineBreak = " ").replace("|", "\\|") }
    }
    if (rows.isEmpty()) return blocks(captions)
    val columns = rows.maxOf { it.size }
    fun row(cells: List<String>) = (cells + List(columns - cells.size) { "" }).joinToString(" | ", prefix = "| ", postfix = " |")
    val lines = buildList {
      add(row(rows.first()))
      add(row(List(columns) { "---" }))
      rows.drop(1).forEach { add(row(it)) }
    }
    return (listOfNotNull(blocks(captions).takeIf(String::isNotEmpty)) + lines.joinToString("\n")).joinToString("\n\n")
  }

  /** A fenced code block of [code]. The fence is longer than any run of backticks in the code. */
  fun fence(code: String): String {
    val fence = "`".repeat(maxOf(3, longestBacktickRun(code) + 1))
    return "$fence\n$code\n$fence"
  }

  private fun codeText(nodes: List<SemanticNode>): String = buildString {
    for (node in nodes) {
      when (node) {
        is SemanticNode.Text -> append(node.text)
        SemanticNode.LineBreak -> append('\n')
        is SemanticNode.Block -> append(codeText(node.children))
        is SemanticNode.TaskMarker, SemanticNode.Rule -> Unit
      }
    }
  }

  /**
   * The Markdown of the inline [nodes] as the lines of a paragraph. A line that would start a block, such as a list
   * item, gets a backslash before its marker.
   */
  fun paragraph(nodes: List<SemanticNode>): String =
    inline(nodes, HARD_LINE_BREAK).lines().joinToString("\n", transform = ::escapeBlockStart)

  /**
   * The inline Markdown of [nodes]. A hard line break is written as [lineBreak]. A nested block, which only a table
   * cell can hold, gives its inline Markdown too. A line break parts it from the text next to it.
   */
  private fun inline(nodes: List<SemanticNode>, lineBreak: String): String {
    val segments = ArrayList<Segment>()
    flattenInline(nodes, segments)
    while (segments.lastOrNull()?.isLineBreak() == true) segments.removeLast()
    return marked(segments, depth = 0, lineBreak)
  }

  /** A run of inline text, or a line break when [marks] is `null`. Adjacent runs with the same marks share a segment. */
  private class Segment(val text: StringBuilder, val marks: List<InlineMark>?) {
    fun isLineBreak(): Boolean = marks == null
  }

  private fun flattenInline(nodes: List<SemanticNode>, out: MutableList<Segment>) {
    for (node in nodes) {
      when (node) {
        is SemanticNode.Text -> {
          val last = out.lastOrNull()
          if (last?.marks == node.marks) last.text.append(node.text) else out.add(Segment(StringBuilder(node.text), node.marks))
        }
        is SemanticNode.TaskMarker -> out.add(Segment(StringBuilder(if (node.checked) "[x] " else "[ ] "), emptyList()))
        SemanticNode.LineBreak -> out.add(Segment(StringBuilder(), null))
        is SemanticNode.Block -> {
          breakAfterText(out)
          flattenInline(node.children, out)
          breakAfterText(out)
        }
        SemanticNode.Rule -> Unit
      }
    }
  }

  /** Adds a line break after the text of [out]. A block at the start or after a line break adds none. */
  private fun breakAfterText(out: MutableList<Segment>) {
    if (out.lastOrNull()?.isLineBreak() == false) out.add(Segment(StringBuilder(), null))
  }

  /** Writes [segments], grouped by their mark at [depth], so that adjacent runs of one link or emphasis share it. */
  private fun marked(segments: List<Segment>, depth: Int, lineBreak: String): String = buildString {
    var index = 0
    while (index < segments.size) {
      val mark = segments[index].marks?.getOrNull(depth)
      var groupEnd = index + 1
      if (mark != null) {
        while (groupEnd < segments.size && segments[groupEnd].marks?.getOrNull(depth) == mark) groupEnd++
        append(wrap(mark, segments.subList(index, groupEnd), depth, lineBreak))
      }
      else {
        val segment = segments[index]
        append(if (segment.marks == null) lineBreak else segment.text)
      }
      index = groupEnd
    }
  }

  private fun wrap(mark: InlineMark, group: List<Segment>, depth: Int, lineBreak: String): String {
    when (mark.name) {
      InlineMark.CODE -> return codeSpan(group.joinToString("") { it.text })
      InlineMark.LINK -> return "[${marked(group, depth + 1, lineBreak)}](${linkDestination(mark.href.orEmpty())})"
    }
    val inner = marked(group, depth + 1, lineBreak)
    val delimiter = DELIMITERS[mark.name] ?: return inner
    // A delimiter next to white space does not open or close emphasis, so the white space goes outside.
    val coreStart = inner.length - inner.trimStart().length
    val coreEnd = inner.trimEnd().length
    if (coreStart >= coreEnd) return inner
    return inner.substring(0, coreStart) + delimiter + inner.substring(coreStart, coreEnd) + delimiter + inner.substring(coreEnd)
  }

  private fun codeSpan(code: String): String {
    val fence = "`".repeat(longestBacktickRun(code) + 1)
    val padding = if (code.startsWith('`') || code.endsWith('`')) " " else ""
    return "$fence$padding$code$padding$fence"
  }

  private fun linkDestination(href: String): String =
    if (href.any { it.isWhitespace() || it == '(' || it == ')' || it == '<' || it == '>' }) "<${href.replace(">", "%3E")}>" else href

  private fun longestBacktickRun(text: String): Int {
    var longest = 0
    var current = 0
    for (char in text) {
      current = if (char == '`') current + 1 else 0
      longest = maxOf(longest, current)
    }
    return longest
  }

  /** [line] with a backslash before a marker at its start that would make it a heading, a quote, or a list item. */
  private fun escapeBlockStart(line: String): String {
    val match = BLOCK_START.find(line) ?: return line
    val marker = match.groups.drop(1).firstNotNullOf { it }.range.first
    return line.substring(0, marker) + "\\" + line.substring(marker)
  }

  private val DELIMITERS: Map<String, String> = mapOf(
    InlineMark.STRONG to "**",
    InlineMark.EMPHASIS to "*",
    InlineMark.STRIKETHROUGH to "~~",
  )

  /**
   * A block marker at the start of a line: a heading, a quote, a bullet, or the number of an ordered item. The group
   * that matched starts at the character that gets the backslash.
   */
  private val BLOCK_START = Regex("""^ {0,3}(?:([#]{1,6}|[-+*])(?=\s|$)|(>)|\d{1,9}([.)])(?=\s|$))""")
}

/** A Markdown hard line break. A backslash survives the trim of trailing white space, and two spaces do not. */
private const val HARD_LINE_BREAK = "\\\n"
