// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.lang.documentation

import com.intellij.openapi.util.NlsSafe
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.Nls

@ApiStatus.Internal
object DefinitionLines {
  const val MAX_LINES: Int = 5

  const val VISIBLE_LINES: Int = MAX_LINES - 1

  private val TOKEN = Regex("<[^>]*>?|\n|[^<\n]+")

  private val VOID_ELEMENTS = setOf("area", "base", "br", "col", "embed", "hr", "img", "input", "link", "meta", "param", "source", "track", "wbr")

  private val DEFINITION_CLASS = Regex("""class=['"]${DocumentationMarkup.CLASS_DEFINITION}['"]""")

  @JvmStatic
  fun joinDefinition(
    @Nls baselineHtml: String,
    annotations: List<@Nls String>,
    @NlsSafe annotationSeparator: String,
    @Nls details: String?
  ): @Nls String {
    if (annotations.isEmpty() && details == null) return baselineHtml
    val definition = DEFINITION_CLASS.find(baselineHtml) ?: return baselineHtml

    val preStart = baselineHtml.indexOf("<pre>", definition.range.last)
    if (preStart < 0) return baselineHtml

    val start = preStart + "<pre>".length
    val end = baselineHtml.indexOf("</pre>", start)
    if (end < 0) return baselineHtml

    // The result joins only the @Nls arguments, but the inspection cannot follow them through buildString.
    @Suppress("HardCodedStringLiteral")
    val html = buildString {
      append(baselineHtml, 0, start)
      annotations.forEach { append(it).append(annotationSeparator) }
      append(baselineHtml, start, end)
      if (details != null) append(details)
      append(baselineHtml, end, baselineHtml.length)
    }
    return html
  }

  @JvmStatic
  @JvmOverloads
  fun splitDetails(html: String, annotationCount: Int = 0): Pair<String, String?> {
    val lines = splitLines(html)
    val shownLines = if (annotationCount > 0) VISIBLE_LINES - 1 else VISIBLE_LINES
    if (annotationCount + lines.size <= MAX_LINES || lines.size <= shownLines) return html to null

    val details = lines.drop(shownLines)
    return lines.take(shownLines).joinToString("") to details.joinToString("").removeSuffix(details.last().lineBreak)
  }

  private fun splitLines(html: String): List<Line> {
    val lines = mutableListOf<Line>()
    val line = StringBuilder()
    val openElements = mutableListOf<String>()
    for (token in TOKEN.findAll(html).map { it.value }) {
      if (openElements.isEmpty() && isLineBreak(token)) {
        lines.add(Line(line.toString(), token))
        line.clear()
      }
      else {
        trackOpenElements(token, openElements)
        line.append(token)
      }
    }
    lines.add(Line(line.toString(), ""))
    return lines.dropLastWhile { it.content.isBlank() }
  }

  private class Line(val content: String, val lineBreak: String) {
    override fun toString(): String = content + lineBreak
  }

  private fun isLineBreak(token: String): Boolean =
    token == "\n" || isTag(token) && !isClosingTag(token) && tagName(token) == "br"

  private fun trackOpenElements(token: String, openElements: MutableList<String>) {
    if (!isTag(token)) return
    val name = tagName(token)
    when {
      isClosingTag(token) -> closeElement(name, openElements)
      opensElement(token, name) -> openElements.add(name)
    }
  }

  private fun closeElement(name: String, openElements: MutableList<String>) {
    val index = openElements.lastIndexOf(name)
    if (index >= 0) openElements.subList(index, openElements.size).clear()
  }

  private fun opensElement(tag: String, name: String): Boolean =
    !tag.startsWith("<!") && !tag.endsWith("/>") && name !in VOID_ELEMENTS

  private fun isTag(token: String): Boolean = token.startsWith('<') && token.endsWith('>')

  private fun isClosingTag(tag: String): Boolean = tag.startsWith("</")

  private fun tagName(tag: String): String = tag.removePrefix("<").removePrefix("/").takeWhile { it.isLetterOrDigit() }.lowercase()
}
