// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.ide.documentation.ui

import com.intellij.codeInsight.CodeInsightBundle
import com.intellij.codeInsight.documentation.DocumentationContentLayout
import com.intellij.codeInsight.documentation.DocumentationHtmlUtil.DEFINITION_TOGGLE_CLASS
import com.intellij.lang.documentation.DocumentationMarkup.CLASS_BOTTOM
import com.intellij.lang.documentation.DocumentationMarkup.CLASS_DEFINITION
import com.intellij.lang.documentation.DocumentationMarkup.CLASS_TOP
import com.intellij.openapi.util.text.HtmlChunk
import org.jetbrains.annotations.Nls
import org.jsoup.nodes.Document

internal const val BACK_LINK: String = "documentation:back"

internal fun contentLayout(document: Document, codeOnlyAllowed: Boolean): DocumentationContentLayout {
  val blocks = document.body().children()
  val lastBlock = blocks.lastOrNull()
  return DocumentationContentLayout(
    codeOnly = codeOnlyAllowed && blocks.isNotEmpty() && blocks.all {
      it.hasClass(CLASS_DEFINITION) || it.hasClass(CLASS_BOTTOM) || it.hasClass(CLASS_TOP)
    },
    endsWithDefinitionToggle = lastBlock != null &&
                               lastBlock.hasClass(CLASS_DEFINITION) &&
                               lastBlock.children().lastOrNull()?.hasClass(DEFINITION_TOGGLE_CLASS) == true,
  )
}

internal fun htmlWithBackLink(document: Document): @Nls String {
  document.outputSettings().prettyPrint(false)
  addBackLink(document)
  @Suppress("HardCodedStringLiteral")
  return document.outerHtml()
}

private fun addBackLink(document: Document) {
  val firstBlock = document.body().children().firstOrNull() ?: return
  val header = firstBlock.selectFirst("pre") ?: firstBlock
  val label = CodeInsightBundle.message("documentation.go.back")
  val link = HtmlChunk.link(BACK_LINK, HtmlChunk.tag("icon").attr("src", "AllIcons.Actions.Back").attr("alt", label))
    .attr("title", label)
  header.prepend("$link&nbsp;")
}
