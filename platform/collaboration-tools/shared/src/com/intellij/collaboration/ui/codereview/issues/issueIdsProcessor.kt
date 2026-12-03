// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.collaboration.ui.codereview.issues

import com.intellij.openapi.project.Project
import com.intellij.openapi.util.NlsSafe
import com.intellij.openapi.util.text.HtmlChunk.link
import com.intellij.openapi.vcs.IssueNavigationConfiguration
import com.intellij.util.io.URLUtil
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import org.jsoup.select.NodeFilter

fun markdownLink(text: String, target: String): @NlsSafe String = "[$text]($target)"

fun processIssueIdsMarkdown(project: Project, markdown: @NlsSafe String): @NlsSafe String {
  return processIssueIds(project, markdown) { text, target ->
    markdownLink(text, target)
  }
}

fun processIssueIdsHtml(project: Project, htmlText: @NlsSafe String): @NlsSafe String {
  return processIssueIds(project, htmlText) { text, target ->
    link(target, text).toString()
  }
}

private val ISSUE_LINK_FREE_ELEMENTS = setOf("a", "code", "pre")

/**
 * Links the issue IDs in the text of the [html].
 * The function skips the text in the `a`, `code` and `pre` elements.
 * Thus, it does not put a link into the text of a link or into code.
 *
 * Use it for the HTML that a converter makes from Markdown, instead of [processIssueIdsMarkdown] on the Markdown source.
 */
fun processIssueIdsInHtmlText(project: Project, html: @NlsSafe String): @NlsSafe String {
  if (html.isBlank()) return html

  val document = Jsoup.parse(html)
  val body = document.body()
  val textNodes = mutableListOf<TextNode>()
  body.filter { node, _ ->
    when {
      node is Element && node.normalName() in ISSUE_LINK_FREE_ELEMENTS -> NodeFilter.FilterResult.SKIP_ENTIRELY
      node is TextNode -> {
        textNodes.add(node)
        NodeFilter.FilterResult.CONTINUE
      }
      else -> NodeFilter.FilterResult.CONTINUE
    }
  }

  var changed = false
  val navigationConfiguration = IssueNavigationConfiguration.getInstance(project)
  for (textNode in textNodes) {
    val text = textNode.wholeText
    val matches = navigationConfiguration.findIssueLinks(text).filter { !it.isPossiblyLink(text) }
    if (matches.isEmpty()) continue

    val replacement = mutableListOf<Node>()
    IssueNavigationConfiguration.processTextWithLinks(
      text,
      matches,
      { replacement.add(TextNode(it)) },
      { linkText, target -> replacement.add(Element("a").attr("href", target).text(linkText)) }
    )
    replacement.forEach { textNode.before(it) }
    textNode.remove()
    changed = true
  }
  if (!changed) return html

  document.outputSettings().prettyPrint(false)
  return if (html.trimStart().startsWith("<body", ignoreCase = true)) body.outerHtml() else body.html()
}

private fun processIssueIds(
  project: Project,
  textToProcess: @NlsSafe String,
  linkConverter: (text: @NlsSafe String, target: @NlsSafe String) -> String
): @NlsSafe String {
  val markdownWithIssueLinksBuilder = StringBuilder()
  IssueNavigationConfiguration.processTextWithLinks(
    textToProcess,
    textToProcess.parseIssuesAndLinks(project).filter { !it.isPossiblyLink(textToProcess) },
    { text ->
      markdownWithIssueLinksBuilder.append(text)
    },
    { text, target ->
      markdownWithIssueLinksBuilder.append(linkConverter(text, target))
    }
  )
  return markdownWithIssueLinksBuilder.toString()
}

// We need to parse issues AND links since issue id can be located inside link and we shouldn't change the link
private fun String.parseIssuesAndLinks(project: Project) = IssueNavigationConfiguration.getInstance(project).findIssueLinks(this)

private fun IssueNavigationConfiguration.LinkMatch.isPossiblyLink(textToProcess: String): Boolean {
  return URLUtil.canContainUrl(this.range.subSequence(textToProcess).toString())
}