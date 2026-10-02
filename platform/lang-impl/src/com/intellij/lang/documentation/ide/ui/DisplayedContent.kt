// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.lang.documentation.ide.ui

import com.intellij.codeInsight.CodeInsightBundle
import com.intellij.codeInsight.documentation.DocumentationHtmlUtil
import com.intellij.openapi.util.text.HtmlChunk
import org.jetbrains.annotations.Nls
import org.jsoup.nodes.Document
import org.jsoup.select.Elements

internal data class DisplayedContent(
  private val text: @Nls String,
  private val showsBackLink: Boolean,
  private val replacesDefinitionToggle: Boolean = false,
) {
  private val document: Document by lazy(LazyThreadSafetyMode.NONE) { DocumentationHtmlUtil.parseHtml(text) }

  val blocks: Elements get() = document.body().children()

  val definitionDetailsExpanded: Boolean? by lazy(LazyThreadSafetyMode.NONE) { definitionDetailsExpanded(document) }

  fun html(): @Nls String {
    if (!showsBackLink && !replacesDefinitionToggle) return text

    val document = document.clone()
    document.outputSettings().prettyPrint(false)
    if (showsBackLink) addBackLink(document)
    if (replacesDefinitionToggle) replaceDefinitionToggleWithPlaceholder(document)
    return document.outerHtml()
  }

  companion object {
    const val BACK_LINK: String = "documentation:back"
  }
}

private fun addBackLink(document: Document) {
  val firstBlock = document.body().children().firstOrNull() ?: return
  val header = firstBlock.selectFirst("pre") ?: firstBlock
  val label = CodeInsightBundle.message("documentation.go.back")
  val link = HtmlChunk.link(DisplayedContent.BACK_LINK, HtmlChunk.tag("icon").attr("src", "AllIcons.Actions.Back").attr("alt", label))
    .attr("title", label)
  header.prepend("$link&nbsp;")
}
