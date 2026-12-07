// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.markdown.utils

import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.util.text.StringUtil
import org.jetbrains.annotations.ApiStatus
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.TextNode
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.Transferable
import java.awt.datatransfer.UnsupportedFlavorException
import java.io.IOException
import java.io.Reader
import javax.swing.text.html.HTML

private val LOG = logger<ClipboardHtmlMarkdown>()

/**
 * The Markdown of the HTML flavor of a paste. A copy from a browser, a word processor, a chat app, or the Air transcript
 * carries such a flavor. The Markdown keeps the headings, paragraphs, lists, task markers, block quotes, code blocks,
 * tables, rules, links, bold, italic, strikethrough, and inline code of the copied text, see [SemanticMarkdown].
 *
 * An inline style counts as its tag. A bold `font-weight`, an italic `font-style`, a `line-through` text decoration,
 * and a monospaced `font-family` give bold, italic, strikethrough, and inline code. A preformatted block in a
 * monospaced font is a code block. Google Docs and Visual Studio Code write their HTML this way.
 *
 * A link keeps only an `http`, `https`, or `mailto` destination. Another destination, such as a relative path or a
 * page anchor, has no meaning outside the copied page, so its text stays without the link. A link whose text is its
 * destination stays a bare URL. An image keeps only its alternative text.
 */
@ApiStatus.Internal
object ClipboardHtmlMarkdown {

  /**
   * The Markdown of the HTML flavor of [transferable], see [of]. It is `null` when [transferable] has no HTML flavor or
   * when the read fails. The whole HTML document comes first, because a Windows copy of a list item keeps its list
   * there. The IDE gives its own HTML as a reader.
   */
  fun of(transferable: Transferable): String? {
    val html = html(transferable) ?: return null
    return of(html, plainText(transferable))
  }

  /**
   * The Markdown of [html], or `null` when the plain text flavor [plainText] of the same paste serves the paste as well.
   * That is so when the HTML holds no formatting that Markdown keeps, or when all its text is code. A copy from an IDE
   * editor is such a code block. It is also so when the HTML is [plainText] itself, as the HTML flavor of a plain text
   * copy in the IDE is.
   *
   * On Windows, a `String` HTML flavor starts with the CF_HTML header, such as `Version:0.9` and `StartHTML:…`.
   * The JDK removes this header only from a `Reader` or `InputStream` HTML flavor. This function removes it too.
   */
  fun of(html: String, plainText: String?): String? {
    if (html.length > MAX_HTML_LENGTH || html == plainText) return null
    val nodes = HtmlReader().read(Jsoup.parse(withoutCfHtmlHeader(html)).body())
    if (!nodes.any(SemanticNode::isFormatted) || nodes.isAllCode()) return null
    return SemanticMarkdown.blocks(nodes).takeIf(String::isNotBlank)
  }

  /** Whether [transferable] has an HTML flavor. It reads no data of the transfer. */
  fun hasHtml(transferable: Transferable): Boolean = htmlFlavors(transferable).isNotEmpty()

  private fun htmlFlavors(transferable: Transferable): List<DataFlavor> =
    transferable.transferDataFlavors.orEmpty().filter { it?.isMimeTypeEqual(HTML_MIME_TYPE) == true }

  private fun html(transferable: Transferable): String? {
    val flavors = htmlFlavors(transferable)
    val flavor = flavors.firstOrNull { it == DataFlavor.allHtmlFlavor }
                 ?: flavors.firstOrNull { it.representationClass == String::class.java }
                 ?: flavors.firstOrNull { Reader::class.java.isAssignableFrom(it.representationClass) }
                 ?: return null
    return try {
      when (val data = transferable.getTransferData(flavor)) {
        is String -> data
        is Reader -> data.use(Reader::readText)
        else -> null
      }
    }
    catch (_: UnsupportedFlavorException) {
      null
    }
    catch (e: IOException) {
      LOG.warn("Failed to get HTML data from clipboard", e)
      null
    }
  }

  private fun plainText(transferable: Transferable): String? {
    if (!transferable.isDataFlavorSupported(DataFlavor.stringFlavor)) return null
    return try {
      transferable.getTransferData(DataFlavor.stringFlavor) as? String
    }
    catch (_: UnsupportedFlavorException) {
      null
    }
    catch (e: IOException) {
      LOG.warn("Failed to get text data from clipboard", e)
      null
    }
  }
}

private const val HTML_MIME_TYPE = "text/html"

/** An HTML text above this length stays plain text. Its parse would delay the paste. */
private const val MAX_HTML_LENGTH = 1_000_000

/**
 * The CF_HTML header of a Windows clipboard: a `Version:` line and the `Key:value` lines after it. The header ends at
 * the first line that is not such a line, which is the HTML. The `StartHTML` offset is not used, because the JDK can
 * change the line separators of the header.
 */
private val CF_HTML_HEADER = Regex("""\A\s*Version:\S*(?:\s+[A-Za-z]+:\S*)*\s*""")

private fun withoutCfHtmlHeader(html: String): String = html.replaceFirst(CF_HTML_HEADER, "")

/** Reads an HTML body into [SemanticNode]s. */
private class HtmlReader {

  fun read(body: Element): List<SemanticNode> = NodeSink().also { children(body, InlineStyle(), it) }.finish()

  private fun children(element: Element, style: InlineStyle, out: NodeSink) {
    for (child in element.childNodes()) {
      when (child) {
        is TextNode -> out.text(child.wholeText, style)
        is Element -> element(child, style, out)
        else -> Unit
      }
    }
  }

  private fun element(element: Element, parentStyle: InlineStyle, out: NodeSink) {
    val name = element.normalName()
    val css = element.css()
    if (name in SKIPPED_TAGS || element.isHidden(css)) return
    val style = parentStyle.of(element, css)
    when {
      name == "br" -> if (!element.hasClass(SAFARI_EDGE_LINE_BREAK_CLASS)) out.lineBreak()
      name == "hr" -> out.rule()
      name == "img" -> element.attr("alt").takeIf(String::isNotBlank)?.let { out.text(it, style) }
      name == "input" -> if (element.attr("type").equals("checkbox", ignoreCase = true)) out.taskMarker(element.hasAttr("checked"))
      name == "pre" || name in CONTAINER_TAGS && style.code && css["white-space"] in PREFORMATTED_SPACES -> out.block(codeBlock(element))
      name in HEADING_TAGS -> out.block(block(element, HEADING_TAGS.getValue(name), style.copy(inHeading = true)))
      name in LIST_TAGS -> out.block(list(element, style))
      name == "table" -> out.block(table(element, style))
      name == "blockquote" -> out.block(block(element, HTML.Tag.BLOCKQUOTE, style))
      name == "p" -> out.block(block(element, HTML.Tag.P, style))
      name in CONTAINER_TAGS -> out.block(block(element, HTML.Tag.DIV, style))
      else -> children(element, style, out)
    }
  }

  private fun block(element: Element, tag: HTML.Tag, style: InlineStyle): SemanticNode.Block =
    SemanticNode.Block(tag, NodeSink().also { children(element, style, it) }.finish())

  /**
   * A list. A list right inside a list belongs to the item above it, as Google Docs writes a nested list. An item whose
   * only block is one paragraph has that paragraph as its text, so the list stays tight.
   */
  private fun list(element: Element, style: InlineStyle): SemanticNode.Block {
    val items = ArrayList<SemanticNode.Block>()
    for (child in element.children()) {
      val css = child.css()
      if (child.normalName() in SKIPPED_TAGS || child.isHidden(css)) continue
      val childStyle = style.of(child, css)
      if (child.normalName() in LIST_TAGS) {
        val parent = items.removeLastOrNull()
        items.add(SemanticNode.Block(HTML.Tag.LI, parent?.children.orEmpty() + list(child, childStyle)))
        continue
      }
      val children = block(child, HTML.Tag.LI, childStyle).children
      val paragraph = children.filter { it is SemanticNode.Block && it.tag == HTML.Tag.P }.singleOrNull() as? SemanticNode.Block
      val tight = if (paragraph != null) children.flatMap { if (it === paragraph) paragraph.children else listOf(it) } else children
      items.add(SemanticNode.Block(HTML.Tag.LI, tight))
    }
    val ordered = element.normalName() == "ol"
    val number = if (ordered) element.attr("start").trim().toIntOrNull() ?: 1 else 1
    return SemanticNode.Block(if (ordered) HTML.Tag.OL else HTML.Tag.UL, items.filter { it.hasText() }, number)
  }

  /** A table with its caption and its rows. The row groups add no block. A header cell holds no bold of its own. */
  private fun table(element: Element, style: InlineStyle): SemanticNode.Block {
    val parts = ArrayList<SemanticNode>()
    fun collect(group: Element) {
      for (child in group.children()) {
        when (child.normalName()) {
          "caption" -> parts.add(block(child, HTML.Tag.CAPTION, style.of(child, child.css())))
          "thead", "tbody", "tfoot" -> collect(child)
          "tr" -> parts.add(SemanticNode.Block(HTML.Tag.TR, child.children().filter { it.normalName() in CELL_TAGS }.map { cell ->
            val header = cell.normalName() == "th"
            val cellStyle = style.of(cell, cell.css()).let { if (header) it.copy(inHeading = true) else it }
            block(cell, if (header) HTML.Tag.TH else HTML.Tag.TD, cellStyle)
          }))
        }
      }
    }
    collect(element)
    return SemanticNode.Block(HTML.Tag.TABLE, parts)
  }

  /** A code block with the text of [element]. Each line block inside it, as a code editor writes one line, ends a line. */
  private fun codeBlock(element: Element): SemanticNode.Block {
    val code = StringBuilder()
    fun collect(parent: Element) {
      for (child in parent.childNodes()) {
        when {
          child is TextNode -> code.append(child.wholeText)
          child !is Element -> Unit
          child.normalName() == "br" -> code.append('\n')
          child.normalName() in SKIPPED_TAGS || child.isHidden(child.css()) -> Unit
          child.normalName() in CONTAINER_TAGS || child.normalName() == "p" -> {
            if (code.isNotEmpty() && !code.endsWith('\n')) code.append('\n')
            collect(child)
            if (!code.endsWith('\n')) code.append('\n')
          }
          else -> collect(child)
        }
      }
    }
    collect(element)
    val text = StringUtil.convertLineSeparators(code.toString()).replace(NO_BREAK_SPACE, ' ').trimEnd('\n')
    return SemanticNode.Block(HTML.Tag.PRE, listOf(SemanticNode.Text(text, emptyList())))
  }
}

/**
 * Collects the nodes of one block. It collapses white space as a browser shows it. A run of white space is one space,
 * and a line or a block neither starts nor ends with a space. Two line breaks in a row end a paragraph.
 */
private class NodeSink {
  private val nodes = ArrayList<SemanticNode>()
  private var lineStart = true

  fun text(raw: String, style: InlineStyle) {
    val marks = style.marks()
    if (!style.keepsLineBreaks) {
      append(raw, marks)
      return
    }
    StringUtil.convertLineSeparators(raw).split('\n').forEachIndexed { index, line ->
      if (index > 0) lineBreak()
      append(line, marks)
    }
  }

  private fun append(raw: String, marks: List<InlineMark>) {
    var text = WHITE_SPACE.replace(raw.replace(NO_BREAK_SPACE, ' '), " ")
    if (lineStart || (nodes.lastOrNull() as? SemanticNode.Text)?.text?.endsWith(' ') == true) text = text.trimStart()
    if (text.isEmpty()) return
    nodes.add(SemanticNode.Text(text, marks))
    lineStart = false
  }

  /**
   * A line break after the inline text. A second break in a row ends the paragraph. A break with no inline text before
   * it is dropped, because a block or the start of a block ends a line already.
   */
  fun lineBreak() {
    trimLineEnd()
    when (nodes.lastOrNull()) {
      is SemanticNode.Text, is SemanticNode.TaskMarker -> nodes.add(SemanticNode.LineBreak)
      SemanticNode.LineBreak -> nodes[nodes.lastIndex] = PARAGRAPH_BREAK
      else -> Unit
    }
    lineStart = true
  }

  fun taskMarker(checked: Boolean) {
    nodes.add(SemanticNode.TaskMarker(checked))
    lineStart = true
  }

  fun rule() {
    dropLineEnd()
    nodes.add(SemanticNode.Rule)
    lineStart = true
  }

  /** Adds [block]. A block without text adds only its rules. */
  fun block(block: SemanticNode.Block) {
    dropLineEnd()
    if (block.hasText()) nodes.add(block) else block.children.filterTo(nodes) { it == SemanticNode.Rule }
    lineStart = true
  }

  fun finish(): List<SemanticNode> {
    dropLineEnd()
    return nodes
  }

  /** Drops the line breaks and the white space at the end of the inline text. A break before a block writes a backslash. */
  private fun dropLineEnd() {
    trimLineEnd()
    while (nodes.lastOrNull().let { it == SemanticNode.LineBreak || it === PARAGRAPH_BREAK }) {
      nodes.removeLast()
      trimLineEnd()
    }
  }

  private fun trimLineEnd() {
    val last = nodes.lastOrNull() as? SemanticNode.Text ?: return
    val trimmed = last.text.trimEnd()
    if (trimmed.isEmpty()) nodes.removeLast() else nodes[nodes.lastIndex] = SemanticNode.Text(trimmed, last.marks)
  }
}

/**
 * The inline formatting that an element passes to its text. [inHeading] drops the bold of a heading or a header cell,
 * because their text shows bold anyway. [keepsLineBreaks] keeps each line break of the text, as a `pre-wrap` style does.
 */
private data class InlineStyle(
  val href: String? = null,
  val strong: Boolean = false,
  val emphasis: Boolean = false,
  val strikethrough: Boolean = false,
  val code: Boolean = false,
  val keepsLineBreaks: Boolean = false,
  val inHeading: Boolean = false,
) {
  fun marks(): List<InlineMark> = buildList {
    href?.let { add(InlineMark(InlineMark.LINK, it)) }
    if (strong && !inHeading) add(InlineMark(InlineMark.STRONG))
    if (emphasis) add(InlineMark(InlineMark.EMPHASIS))
    if (strikethrough) add(InlineMark(InlineMark.STRIKETHROUGH))
    if (code) add(InlineMark(InlineMark.CODE))
  }

  /** The style of the text of [element]: its tag first, then its inline [css], which overrides the tag. */
  fun of(element: Element, css: Map<String, String>): InlineStyle {
    val name = element.normalName()
    val codeTag = name in CODE_TAGS
    var strong = strong || name in STRONG_TAGS
    var emphasis = emphasis || name in EMPHASIS_TAGS
    var strikethrough = strikethrough || name in STRIKETHROUGH_TAGS
    var code = code || codeTag
    css["font-weight"]?.let(::isBold)?.let { strong = it }
    css["font-style"]?.let(::isItalic)?.let { emphasis = it }
    if ((css["text-decoration"] ?: css["text-decoration-line"])?.contains("line-through") == true) strikethrough = true
    css["font-family"]?.takeUnless { it == "inherit" }?.let { family -> code = codeTag || MONOSPACED_FAMILY.containsMatchIn(family) }
    val keepsLineBreaks = css["white-space"]?.let { it in PREFORMATTED_SPACES || it == "pre-line" } ?: keepsLineBreaks
    val href = if (name == "a") linkDestination(element) else href
    return InlineStyle(href, strong, emphasis, strikethrough, code, keepsLineBreaks, inHeading)
  }
}

/** The destination of the link [element], or `null` when the Markdown keeps its text only. */
private fun linkDestination(element: Element): String? {
  val href = element.attr("href").trim()
  if (LINK_SCHEMES.none { href.startsWith(it, ignoreCase = true) }) return null
  val text = element.text().trim()
  return href.takeUnless { text == href || text == href.removeSuffix("/") || "mailto:$text" == href }
}

/** Whether the CSS font [weight] is bold, or `null` when the weight is unknown. */
private fun isBold(weight: String): Boolean? = when (weight) {
  "bold", "bolder" -> true
  "normal", "lighter" -> false
  else -> weight.toIntOrNull()?.let { it >= 600 }
}

/** Whether the CSS [fontStyle] is italic, or `null` when the style is unknown. */
private fun isItalic(fontStyle: String): Boolean? = when {
  fontStyle == "normal" -> false
  fontStyle.startsWith("italic") || fontStyle.startsWith("oblique") -> true
  else -> null
}

/** The declarations of the inline style of [this] element, by their lowercase property name. */
private fun Element.css(): Map<String, String> {
  val style = attr("style")
  if (style.isBlank()) return emptyMap()
  return style.split(';').mapNotNull { declaration ->
    val colon = declaration.indexOf(':')
    if (colon <= 0) return@mapNotNull null
    val value = declaration.substring(colon + 1).trim().lowercase().removeSuffix("!important").trim()
    declaration.substring(0, colon).trim().lowercase() to value
  }.toMap()
}

private fun Element.isHidden(css: Map<String, String>): Boolean = hasAttr("hidden") || css["display"] == "none"

/** Whether [this] node or a node inside it has formatting that the plain text has not. */
private fun SemanticNode.isFormatted(): Boolean = when (this) {
  is SemanticNode.Block -> tag in FORMATTED_BLOCKS || children.any { it.isFormatted() }
  is SemanticNode.Text -> marks.isNotEmpty()
  is SemanticNode.TaskMarker, SemanticNode.Rule -> true
  SemanticNode.LineBreak -> false
}

/** Whether all the text of [this] list is code: a code block or inline code. */
private fun List<SemanticNode>.isAllCode(): Boolean {
  fun SemanticNode.codeOnly(inPre: Boolean): Boolean = when (this) {
    is SemanticNode.Block -> children.all { it.codeOnly(inPre || tag == HTML.Tag.PRE) }
    is SemanticNode.Text -> inPre || marks.any { it.name == InlineMark.CODE }
    is SemanticNode.TaskMarker, SemanticNode.Rule -> false
    SemanticNode.LineBreak -> true
  }
  return all { it.codeOnly(inPre = false) }
}

/**
 * The end of a paragraph that two line breaks in a row give. A block without text has no Markdown, and still ends the
 * run of inline nodes before it, see [SemanticMarkdown.blocks].
 */
private val PARAGRAPH_BREAK = SemanticNode.Block(HTML.Tag.DIV, emptyList())

/** The class of the line break that Safari puts at the start or the end of a copied range. */
private const val SAFARI_EDGE_LINE_BREAK_CLASS = "Apple-interchange-newline"

private const val NO_BREAK_SPACE = ' '

private val WHITE_SPACE = Regex("""[ \t\n\r\u000c]+""")

private val LINK_SCHEMES = listOf("http://", "https://", "mailto:")

private val MONOSPACED_FAMILY = Regex("""mono|courier|consolas|menlo|monaco|inconsolata|fira code|source code|lucida console""")

private val PREFORMATTED_SPACES = setOf("pre", "pre-wrap", "break-spaces")

private val FORMATTED_BLOCKS: Set<HTML.Tag> = setOf(
  HTML.Tag.H1, HTML.Tag.H2, HTML.Tag.H3, HTML.Tag.H4, HTML.Tag.H5, HTML.Tag.H6,
  HTML.Tag.UL, HTML.Tag.OL, HTML.Tag.BLOCKQUOTE, HTML.Tag.PRE, HTML.Tag.TABLE,
)

private val HEADING_TAGS: Map<String, HTML.Tag> = mapOf(
  "h1" to HTML.Tag.H1, "h2" to HTML.Tag.H2, "h3" to HTML.Tag.H3, "h4" to HTML.Tag.H4, "h5" to HTML.Tag.H5, "h6" to HTML.Tag.H6,
)

private val LIST_TAGS = setOf("ul", "ol", "menu")

private val CELL_TAGS = setOf("td", "th")

/** The block elements without Markdown of their own. A list item, a row, or a cell outside its parent is one too. */
private val CONTAINER_TAGS = setOf(
  "div", "section", "article", "main", "header", "footer", "nav", "aside", "figure", "figcaption", "address", "center",
  "details", "summary", "dl", "dt", "dd", "form", "fieldset", "legend", "hgroup", "search", "dialog",
  "li", "tr", "td", "th", "thead", "tbody", "tfoot", "caption",
)

/** The elements whose content is no text of the copy. */
private val SKIPPED_TAGS = setOf(
  "head", "title", "meta", "link", "script", "style", "template", "noscript", "svg", "math", "button", "select", "option",
  "textarea", "iframe", "object", "embed", "canvas", "video", "audio", "colgroup", "col", "map", "area", "datalist",
)

private val STRONG_TAGS = setOf("b", "strong")

private val EMPHASIS_TAGS = setOf("i", "em")

private val STRIKETHROUGH_TAGS = setOf("s", "strike", "del")

private val CODE_TAGS = setOf("code", "kbd", "samp", "tt")
