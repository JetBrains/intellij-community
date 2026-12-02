// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.documentation

import com.intellij.codeInsight.CodeInsightBundle
import com.intellij.codeInsight.hint.PopupLayoutConstraints
import com.intellij.icons.AllIcons
import com.intellij.lang.documentation.DocumentationMarkup.CLASS_BOTTOM
import com.intellij.lang.documentation.DocumentationMarkup.CLASS_CONTENT
import com.intellij.lang.documentation.DocumentationMarkup.CLASS_DEFINITION
import com.intellij.lang.documentation.DocumentationMarkup.CLASS_SECTION
import com.intellij.lang.documentation.DocumentationMarkup.CLASS_SECTIONS
import com.intellij.lang.documentation.DocumentationMarkup.CLASS_TOP
import com.intellij.lang.documentation.DocumentationMarkup.CONTENT_END
import com.intellij.lang.documentation.DocumentationMarkup.CONTENT_START
import com.intellij.lang.documentation.DocumentationMarkup.EXTERNAL_LINK_ICON
import com.intellij.openapi.actionSystem.DataKey
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.DefaultLanguageHighlighterColors
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.openapi.module.ModuleTypeManager
import com.intellij.openapi.module.UnknownModuleType
import com.intellij.openapi.util.NlsSafe
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.util.text.HtmlBuilder
import com.intellij.openapi.util.text.HtmlChunk
import com.intellij.openapi.util.text.StringUtil
import com.intellij.ui.ColorUtil
import com.intellij.ui.components.JBHtmlPane
import com.intellij.ui.components.JBHtmlPaneStyleConfiguration
import com.intellij.ui.paint.useCopy
import com.intellij.ui.scale.JBUIScale
import com.intellij.util.IconUtil
import com.intellij.util.SmartList
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.StyleSheetUtil
import org.intellij.lang.annotations.Language
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.Contract
import org.jetbrains.annotations.Nls
import org.jsoup.Jsoup
import org.jsoup.nodes.Comment
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import org.jsoup.parser.Parser
import org.jsoup.parser.TagSet
import org.jsoup.select.QueryParser
import java.awt.Color
import java.awt.Component
import java.awt.Graphics
import java.awt.RenderingHints
import java.awt.geom.RoundRectangle2D
import java.net.MalformedURLException
import java.net.URI
import java.net.URISyntaxException
import java.util.function.Function
import javax.swing.Icon
import javax.swing.text.html.HTML
import javax.swing.text.html.HTMLDocument
import javax.swing.text.html.StyleSheet

@ApiStatus.Internal
object DocumentationHtmlUtil {

  const val NEW_JAVADOC_LOCATION_AND_SIZE: String = "javadoc.popup.new"
  @JvmField
  val SELECTED_QUICK_DOC_TEXT: DataKey<String> = DataKey.create("QUICK_DOC.SELECTED_TEXT")

  const val EXPAND_DEFINITION_ICON: String = "documentation.expandDefinition"
  const val COLLAPSE_DEFINITION_ICON: String = "documentation.collapseDefinition"
  const val COLLAPSE_DEFINITION_FOLD_ICON: String = "documentation.collapseDefinitionFold"

  const val DEFINITION_FADE_CLASS: String = "definition-fade"
  @Suppress("CssInvalidHtmlTagReference")
  const val DEFINITION_TOGGLE_CLASS: String = "definition-toggle"
  @Suppress("CssInvalidHtmlTagReference")
  const val DEFINITION_FOLD_CLASS: String = "definition-fold"
  @Suppress("CssInvalidHtmlTagReference")
  const val DEFINITION_FOLD_GAP_CLASS: String = "definition-fold-gap"

  private const val DEFINITION_FOLD_VERTICAL_PADDING = 2

  // hand-picked padding for HTML layout
  @JvmStatic
  val contentOuterPadding: Int get() = 14

  // Should be minimum 2 to compensate mandatory table border width of 2
  @JvmStatic
  val contentInnerPadding: Int get() = 2

  @JvmStatic
  val spaceBeforeParagraph: Int get() = JBHtmlPaneStyleConfiguration.defaultSpaceBeforeParagraph

  @JvmStatic
  val spaceAfterParagraph: Int get() = JBHtmlPaneStyleConfiguration.defaultSpaceAfterParagraph

  @JvmStatic
  val docPopupPreferredMinWidth: Int get() = 300

  @JvmStatic
  val docPopupPreferredMaxWidth: Int get() = 500

  @JvmStatic
  val lookupDocPopupWidth: Int get() = 450

  @JvmStatic
  val lookupDocPopupMinHeight: Int get() = 300

  /**
   * Represents a key used internally to identify the configuration or behavior of the code preview for floating documentation popup.
   * It enables customization of this popup and some documentation panes
   */
  @JvmStatic
  @get:ApiStatus.Internal
  val codePreviewFloatingKey: String get() = "ideaFloatingCodePreview"

  @JvmStatic
  fun getModuleIconResolver(baseIconResolver: Function<in String?, out Icon?>): (String) -> Icon? = { key: String ->
    baseIconResolver.apply(key)
    ?: ModuleTypeManager.getInstance().findByID(key)
      .takeIf { it !is UnknownModuleType }
      ?.icon
  }

  @JvmStatic
  fun getDocumentationIconResolver(baseIconResolver: Function<in String, out Icon?>): (String) -> Icon? = { key ->
    when (key) {
      EXPAND_DEFINITION_ICON -> getDefinitionToggleIcon(expanded = false)
      COLLAPSE_DEFINITION_ICON -> getDefinitionToggleIcon(expanded = true)
      COLLAPSE_DEFINITION_FOLD_ICON -> DefinitionFoldIcon(colorize(AllIcons.General.ChevronUp, getDefinitionFoldForeground()))
      else -> baseIconResolver.apply(key)
    }
  }

  @JvmStatic
  fun getDefinitionToggleIcon(expanded: Boolean): Icon =
    colorize(if (expanded) AllIcons.General.ChevronUp else AllIcons.General.ChevronDown, JBUI.CurrentTheme.Link.Foreground.ENABLED)

  private fun colorize(icon: Icon, color: Color): Icon = IconUtil.colorize(icon, color, keepGray = false, keepBrightness = false)

  private val definitionFoldAttributes: TextAttributes?
    get() = EditorColorsManager.getInstance().globalScheme.getAttributes(DefaultLanguageHighlighterColors.INLAY_DEFAULT)

  @JvmStatic
  fun getDefinitionFoldForeground(): Color =
    definitionFoldAttributes?.foregroundColor ?: JBUI.CurrentTheme.Label.disabledForeground()

  private fun getDefinitionFoldBackground(): Color =
    definitionFoldAttributes?.backgroundColor ?: JBUI.CurrentTheme.ActionButton.hoverBackground()

  private class DefinitionFoldIcon(private val icon: Icon) : Icon {
    override fun getIconWidth(): Int = icon.iconWidth + 2 * JBUIScale.scale(2)

    override fun getIconHeight(): Int = icon.iconHeight

    override fun paintIcon(c: Component?, g: Graphics, x: Int, y: Int) {
      g.useCopy { g2 ->
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g2.color = getDefinitionFoldBackground()
        val inset = JBUIScale.scale(1).toFloat()
        val arc = JBUIScale.scale(10).toFloat()
        g2.fill(RoundRectangle2D.Float(x.toFloat(), y + inset, iconWidth.toFloat(), iconHeight - 2 * inset, arc, arc))
        icon.paintIcon(c, g2, x + JBUIScale.scale(2), y)
      }
    }
  }

  @JvmStatic
  fun findLink(document: javax.swing.text.Document, href: String): TextRange? {
    val links = (document as? HTMLDocument)?.getIterator(HTML.Tag.A) ?: return null
    while (links.isValid) {
      if (links.attributes.getAttribute(HTML.Attribute.HREF) == href) return TextRange(links.startOffset, links.endOffset)
      links.next()
    }
    return null
  }

  @JvmStatic
  fun parseHtml(@Nls html: String): Document =
    Jsoup.parse(html, Parser.htmlParser().tagSet(ApplicationManager.getApplication().service<JBHtmlPane.ImplService>().jsoupCustomTagSet as TagSet))

  @JvmStatic
  fun getDocumentationPaneAdditionalCssRules(): StyleSheet =
    getDocumentationPaneAdditionalCssRules { JBUIScale.scale(it) }

  @JvmStatic
  fun getDocumentationPaneAdditionalCssRules(scaleFunction: Function<Int, Int>): StyleSheet =
    getDocumentationPaneAdditionalCssRules(scaleFunction, false)

  @JvmStatic
  @Suppress("CssInvalidPropertyValue")
  fun getDocumentationPaneAdditionalCssRules(scaleFunction: Function<Int, Int>, inPopup: Boolean): StyleSheet {
    val linkColor = ColorUtil.toHtmlColor(JBUI.CurrentTheme.Link.Foreground.ENABLED)
    val sectionColor = ColorUtil.toHtmlColor(JBUI.CurrentTheme.Tooltip.grayedForeground())
    val foldBackground = ColorUtil.toHtmlColor(getDefinitionFoldBackground())

    // When updating styles here, consider updating styles in DocRenderer#getStyleSheet
    val contentOuterPadding = scaleFunction.apply(if (inPopup) PopupLayoutConstraints.DOCUMENTATION_PADDING else contentOuterPadding)
    val beforeSpacing = scaleFunction.apply(spaceBeforeParagraph)
    val afterSpacing = scaleFunction.apply(spaceAfterParagraph)
    val contentInnerPadding = scaleFunction.apply(contentInnerPadding)

    @Suppress("CssUnusedSymbol")
    @Language("CSS")
    val result = """
        html { padding: 0 ${contentOuterPadding}px 0 ${contentOuterPadding}px; margin: 0 }
        body { padding: 0; margin: 0; overflow-wrap: anywhere;}
        pre  { white-space: pre-wrap; }
        a { color: $linkColor; text-decoration: none;}
        .$CLASS_DEFINITION {    
          padding: ${beforeSpacing}px ${contentInnerPadding}px ${afterSpacing}px ${contentInnerPadding}px;
        }
        .$CLASS_DEFINITION pre { 
          margin: 0; padding: 0;
        }
        .$DEFINITION_TOGGLE_CLASS {
          padding: ${scaleFunction.apply(PopupLayoutConstraints.DEFINITION_TOGGLE_PADDING)}px 0;
          line-height: ${scaleFunction.apply(PopupLayoutConstraints.LINE_HEIGHT)}px;
        }
        .$DEFINITION_FOLD_CLASS {
          background-color: $foldBackground;
          border-radius: ${scaleFunction.apply(10)}px;
          padding: ${scaleFunction.apply(DEFINITION_FOLD_VERTICAL_PADDING)}px ${scaleFunction.apply(3)}px;
        }
        .$DEFINITION_FOLD_GAP_CLASS {
          padding: ${scaleFunction.apply(DEFINITION_FOLD_VERTICAL_PADDING)}px 0;
        }
        .$CLASS_CONTENT {
          padding: 0 ${contentInnerPadding}px 0px ${contentInnerPadding}px;
          max-width: 100%;
        }
        .$CLASS_BOTTOM, .$CLASS_TOP { 
          padding: ${beforeSpacing}px ${contentInnerPadding}px ${afterSpacing}px ${contentInnerPadding}px;
        }
        .$CLASS_SECTIONS { padding: 0 ${contentInnerPadding - 2}px 0 ${contentInnerPadding - 2}px 0; border-spacing: 0; }
        .$CLASS_SECTION { color: $sectionColor; padding-right: 4px; white-space: nowrap; }
      """.trimIndent() + DocumentationCssProvider.EP_NAME.extensionList.joinToString(separator = "\n", prefix = "\n") {
      it.generateCss(scaleFunction, false)
    }
    val popupRules = if (inPopup) "p, li p, li p-implied { line-height: ${scaleFunction.apply(PopupLayoutConstraints.DOCUMENTATION_LINE_HEIGHT)}px; }" else ""
    return StyleSheetUtil.loadStyleSheet(result + popupRules)
  }

  @JvmStatic
  internal fun removeEmptySections(document: Document) {
    document.select(sectionsClassQuery).forEach { sections ->
      if (sections.childNodes().all { node -> node is Comment || node is TextNode && node.isBlank }) {
        sections.remove()
      }
    }
  }

  @JvmStatic
  internal fun addExternalLinkIcons(document: Document) {
    document.select(aElementQuery).forEach { a ->
      if (a.attribute("href")?.value?.startsWith("http") == true && a.select(externalLinkIconQuery).isEmpty()) {
        Element("icon").attr("src", "AllIcons.Ide.External_link_arrow")
          .appendTo(a)
      }
    }
  }

  @JvmStatic
  internal fun addParagraphsIfNeeded(document: Document, selector: String) {
    document.select(selector).forEach { element ->
      var child = element.firstChild()
      val toWrap = SmartList<Node>()
      while (child != null && !isOrHoldsBlockElement(child)) {
        if (child !is Comment) {
          toWrap.add(child)
        }
        child = child.nextSibling()
      }
      if (!toWrap.isEmpty() && !toWrap.all { n -> n is TextNode && n.isBlank }) {
        val para = Element("p")
        para.insertChildren(0, toWrap)
        element.insertChildren(0, para)
      }
    }
  }

  /**
   * Wraps each run of inline content into a `<p>` when its parent also holds a `<p>`, e.g., the first paragraph of a Javadoc.
   * Swing puts such content into an implied paragraph, which does not get the styles of `<p>`, like the line height.
   * The parent can be an inline element, e.g., a `<span>` that holds a `<p>`.
   * An element that is or holds a block element ends a run. An element without a `<p>` child, e.g., plain text, stays unchanged.
   */
  @JvmStatic
  internal fun wrapInlineContentNextToParagraphs(document: Document) {
    document.select(pElementQuery)
      .mapNotNullTo(LinkedHashSet()) { it.parent() }
      .forEach { parent ->
        if (!parent.nameIs("pre")) {
          wrapInlineRuns(parent)
        }
      }
  }

  private fun wrapInlineRuns(parent: Element) {
    val run = mutableListOf<Node>()
    for (child in parent.childNodes().toList()) {
      if (isOrHoldsBlockElement(child)) {
        wrapInParagraph(run)
        run.clear()
      }
      else {
        run.add(child)
      }
    }
    wrapInParagraph(run)
  }

  /**
   * Wraps [run] into a `<p>` without its leading and trailing white space.
   * A run of only `<br>`, comments and white space stays unwrapped, because an empty paragraph adds space.
   */
  private fun wrapInParagraph(run: List<Node>) {
    val first = run.indexOfFirst { !it.isBlankText() }
    if (first < 0) return
    val content = run.subList(first, run.indexOfLast { !it.isBlankText() } + 1)
    if (content.none { it is TextNode || it is Element && !it.nameIs("br") }) return
    val paragraph = Element("p")
    content.first().before(paragraph)
    paragraph.appendChildren(content.toList())
  }

  private fun Node.isBlankText(): Boolean =
    this is TextNode && isBlank

  private val sectionsClassQuery = QueryParser.parse(".$CLASS_SECTIONS")
  private val aElementQuery = QueryParser.parse("a")
  private val pElementQuery = QueryParser.parse("p")
  private val externalLinkIconQuery = QueryParser.parse("icon[src=AllIcons.Ide.External_link_arrow]")

  @JvmStatic
  @Contract(pure = true)
  @Suppress("HardCodedStringLiteral")
  fun decorate(@Nls text: String, location: HtmlChunk?, links: HtmlChunk?): @Nls String {
    var html = StringUtil.replaceIgnoreCase(text, "</html>", "")
    html = StringUtil.replaceIgnoreCase(html, "</body>", "")

    var document = parseHtml(html)
    if (document.select(".$CLASS_DEFINITION, .$CLASS_CONTENT, .$CLASS_SECTIONS").isEmpty()) {
      val bodyStart = findContentStart(html)
      html = if (bodyStart > 0) {
        html.substring(0, bodyStart) + CONTENT_START + html.substring(bodyStart) + CONTENT_END
      }
      else {
        CONTENT_START + html + CONTENT_END
      }
      document = parseHtml(html)
    }

    removeEmptySections(document)
    if (location != null) {
      document.body().append(HtmlChunk.div().setClass(CLASS_BOTTOM).child(location).toString())
    }
    if (links != null) {
      document.body().append(HtmlChunk.div().setClass(CLASS_BOTTOM).child(links).toString())
    }

    document.select(".$CLASS_DEFINITION, .$CLASS_CONTENT, .$CLASS_SECTIONS").forEach { div ->
      val nextSibling = div.nextElementSibling() ?: return@forEach
      if (nextSibling.hasClass(CLASS_DEFINITION) ||
          (nextSibling.hasClass(CLASS_CONTENT) && !div.hasClass(CLASS_SECTIONS)) ||
          (div.hasClass(CLASS_DEFINITION) && (nextSibling.hasClass(CLASS_SECTIONS) || nextSibling.hasClass(CLASS_BOTTOM)))) {
        div.after(Element("hr"))
      }
    }
    addParagraphsIfNeeded(document, ".$CLASS_CONTENT, table.$CLASS_SECTIONS td[valign=top]")
    wrapInlineContentNextToParagraphs(document)
    addExternalLinkIcons(document)
    document.outputSettings().prettyPrint(false)
    return document.html()
  }

  @JvmStatic
  fun getExternalLinks(@Nls title: String?, urls: List<String>): HtmlChunk? {
    val result = SmartList<HtmlChunk>()
    for (url in urls) {
      val link = getLink(title, url) ?: return null
      result.add(link)
    }
    val builder = HtmlBuilder()
    builder.appendWithSeparators(HtmlChunk.p(), result)
    return builder.toFragment()
  }

  @JvmStatic
  fun getGenericExternalDocumentationLink(title: String?): HtmlChunk {
    val linkText = CodeInsightBundle.message("html.external.documentation.component.header", title, if (title == null) 0 else 1)
    return HtmlChunk.link("external_doc", linkText).child(EXTERNAL_LINK_ICON)
  }

  @JvmStatic
  fun getLink(@Nls title: String?, @NlsSafe url: String): HtmlChunk? {
    val hostname = getHostname(url) ?: return null
    val linkText = if (title == null) {
      CodeInsightBundle.message("link.text.documentation.on", hostname)
    }
    else {
      CodeInsightBundle.message("link.text.element.documentation.on.url", title, hostname)
    }
    return HtmlChunk.link(url, linkText)
  }

  private fun getHostname(url: String): String? {
    try {
      return URI(url).toURL().toURI().host
    }
    catch (_: URISyntaxException) {
    }
    catch (_: MalformedURLException) {
    }
    catch (_: IllegalArgumentException) {
    }
    return null
  }

  private fun findContentStart(text: String): Int {
    var index = StringUtil.indexOfIgnoreCase(text, "<body>", 0)
    if (index >= 0) return index + 6
    index = StringUtil.indexOfIgnoreCase(text, "</head>", 0)
    if (index >= 0) return index + 7
    index = StringUtil.indexOfIgnoreCase(text, "</style>", 0)
    if (index >= 0) return index + 8
    index = StringUtil.indexOfIgnoreCase(text, "<html>", 0)
    if (index >= 0) return index + 6
    return -1
  }

  private val blockElementNames = setOf("p", "div", "pre", "table", "blockquote", "ol", "ul", "li", "dl", "dt", "dd", "hr",
                                        "details", "summary", "h1", "h2", "h3", "h4", "h5", "h6")

  /**
   * Returns `true` when [node] is a block element or holds one, e.g., a `<span>` with a `<ul>`.
   */
  private fun isOrHoldsBlockElement(node: Node): Boolean =
    node is Element && node.allElements.any { isBlockElement(it) }

  private fun isBlockElement(element: Element): Boolean =
    element.normalName() in blockElementNames
}
