// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.lang.documentation.ide.ui

import com.intellij.codeInsight.documentation.DocumentationHtmlUtil.COLLAPSE_DEFINITION_FOLD_ICON
import com.intellij.codeInsight.documentation.DocumentationHtmlUtil.COLLAPSE_DEFINITION_ICON
import com.intellij.codeInsight.documentation.DocumentationHtmlUtil.DEFINITION_FADE_CLASS
import com.intellij.codeInsight.documentation.DocumentationHtmlUtil.DEFINITION_FOLD_CLASS
import com.intellij.codeInsight.documentation.DocumentationHtmlUtil.DEFINITION_FOLD_GAP_CLASS
import com.intellij.codeInsight.documentation.DocumentationHtmlUtil.DEFINITION_TOGGLE_CLASS
import com.intellij.codeInsight.documentation.DocumentationHtmlUtil.EXPAND_DEFINITION_ICON
import com.intellij.codeInsight.documentation.DocumentationHtmlUtil.getDefinitionFoldForeground
import com.intellij.codeInsight.documentation.DocumentationHtmlUtil.parseHtml
import com.intellij.ide.IdeBundle
import com.intellij.lang.LangBundle
import com.intellij.lang.documentation.DocumentationMarkup.CLASS_DEFINITION
import com.intellij.openapi.util.text.HtmlChunk
import com.intellij.platform.backend.documentation.ContentUpdater
import com.intellij.platform.backend.documentation.DocumentationContentData
import com.intellij.ui.ColorUtil
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import org.jetbrains.annotations.Nls
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import java.util.concurrent.ConcurrentHashMap

internal fun createExpandableDefinition(
  contentData: DocumentationContentData,
  expansion: DefinitionExpansion = DefinitionExpansion(),
): ExpandableDefinition? {
  val annotations = contentData.definitionAnnotations
  val details = contentData.definitionDetails
  if (annotations.isEmpty() && details == null) return null
  val baselineHtml = contentData.baselineHtml ?: contentData.html
  if (parseHtml(baselineHtml).selectFirst(".$CLASS_DEFINITION pre") == null) return null
  return ExpandableDefinition(DefinitionParts(baselineHtml, annotations, details), expansion)
}

internal class DefinitionParts(
  private val html: @Nls String,
  private val annotations: List<@Nls String>,
  private val details: String?,
) {
  fun isCollapsible(): Boolean = annotations.size > 1 || details != null

  @Suppress("HardCodedStringLiteral")
  fun render(expansion: DefinitionExpansion): @Nls String {
    val document = parseHtml(html)
    document.outputSettings().prettyPrint(false)
    val definition = document.selectFirst(".$CLASS_DEFINITION pre")!!
    if (annotations.isNotEmpty()) {
      definition.prepend(annotationRows(expansion).joinToString("\n", postfix = "\n"))
    }
    if (details != null) {
      if (expansion.showsDetails()) {
        definition.append(details)
        definition.after(definitionToggle(LangBundle.message("show.less"), COLLAPSE_DEFINITION_ICON))
      }
      else {
        removeTrailingLineBreaks(definition)
        definition.addClass(DEFINITION_FADE_CLASS)
        definition.after(definitionToggle(LangBundle.message("show.more"), EXPAND_DEFINITION_ICON).attr("style", "padding-top: 0;"))
      }
    }
    return document.outerHtml()
  }

  private fun annotationRows(expansion: DefinitionExpansion): List<String> = when {
    annotations.size == 1 -> annotations
    expansion.showsAllAnnotations() -> listOf("${annotations.first()}${foldGap()}${collapseChevron()}") + annotations.drop(1)
    else -> listOf("${annotations.first()}${foldGap()}${expandPill()}")
  }
}

private fun removeTrailingLineBreaks(definition: Element) {
  while (isLineBreak(definition.childNodes().lastOrNull())) {
    definition.childNodes().last().remove()
  }
  (definition.childNodes().lastOrNull() as? TextNode)?.let { it.text(it.wholeText.trimEnd()) }
}

private fun isLineBreak(node: Node?): Boolean =
  node is TextNode && node.isBlank || node is Element && node.normalName() == "br"

private fun foldGap(): String = HtmlChunk.span().setClass(DEFINITION_FOLD_GAP_CLASS).addText(" ").toString()

private fun expandPill(): String =
  HtmlChunk.link(TOGGLE_DEFINITION_ANNOTATIONS, "...")
    .setClass(DEFINITION_FOLD_CLASS)
    .attr("style", "color: ${ColorUtil.toHtmlColor(getDefinitionFoldForeground())};")
    .toString()

private fun collapseChevron(): String {
  val label = IdeBundle.message("action.collapse")
  return HtmlChunk.link(TOGGLE_DEFINITION_ANNOTATIONS, HtmlChunk.tag("icon").attr("src", COLLAPSE_DEFINITION_FOLD_ICON).attr("alt", label))
    .attr("title", label)
    .toString()
}

private fun definitionToggle(label: @Nls String, icon: String): Element =
  Element("div").addClass(DEFINITION_TOGGLE_CLASS).append(
    HtmlChunk.link(TOGGLE_EXPANDABLE_DEFINITION, HtmlChunk.fragment(
      HtmlChunk.text(label), HtmlChunk.tag("icon").attr("src", icon)
    )).toString()
  )

internal fun definitionDetailsExpanded(document: Document): Boolean? {
  val link = document.selectFirst(".$DEFINITION_TOGGLE_CLASS a[href=$TOGGLE_EXPANDABLE_DEFINITION]") ?: return null
  return link.selectFirst("icon[src=$COLLAPSE_DEFINITION_ICON]") != null
}

internal fun replaceDefinitionToggleWithPlaceholder(document: Document) {
  document.selectFirst(".$DEFINITION_TOGGLE_CLASS a[href=$TOGGLE_EXPANDABLE_DEFINITION]")?.html("&nbsp;")
  document.selectFirst("pre.$DEFINITION_FADE_CLASS")?.removeClass(DEFINITION_FADE_CLASS)
}

const val TOGGLE_EXPANDABLE_DEFINITION: String = "toggle.expandable.definition"

const val TOGGLE_DEFINITION_ANNOTATIONS: String = "toggle.definition.annotations"

class ExpandableDefinition internal constructor(
  private val parts: DefinitionParts,
  expansion: DefinitionExpansion,
) : ContentUpdater {
  private val contents = ConcurrentHashMap<DefinitionExpansion, @Nls String>()

  internal var expansion: DefinitionExpansion = expansion
    private set

  val isCollapsible: Boolean get() = parts.isCollapsible()

  fun getDecorated(): @Nls String = contents.getOrPut(expansion) { parts.render(expansion) }

  fun toggleExpanded() {
    expansion = expansion.withDetailsToggled()
    expansion.logDetailsExpanded()
  }

  fun toggleAnnotations() {
    expansion = expansion.withAnnotationsToggled()
  }

  override fun prepareContentUpdates(currentContent: String): Flow<String> = flowOf(getDecorated())
}
