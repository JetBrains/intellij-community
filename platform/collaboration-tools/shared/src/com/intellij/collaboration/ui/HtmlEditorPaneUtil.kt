// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.collaboration.ui

import com.intellij.collaboration.ui.html.AsyncHtmlImageLoader
import com.intellij.collaboration.ui.html.ResizingHtmlImageView
import com.intellij.ide.ui.AntialiasingType
import com.intellij.openapi.util.IconLoader
import com.intellij.ui.BrowserHyperlinkListener
import com.intellij.ui.ColorUtil
import com.intellij.ui.HyperlinkAdapter
import com.intellij.ui.components.JBHtmlPane
import com.intellij.ui.components.JBHtmlPaneConfiguration
import com.intellij.ui.components.JBHtmlPaneStyleConfiguration
import com.intellij.ui.components.ScrollableTablesExtension
import com.intellij.ui.scale.JBUIScale
import com.intellij.util.ui.ExtendableHTMLViewFactory
import com.intellij.util.ui.GraphicsUtil
import com.intellij.util.ui.JBInsets
import com.intellij.util.ui.StyleSheetUtil
import com.intellij.util.ui.UIUtil
import icons.DvcsImplIcons
import org.intellij.lang.annotations.Language
import org.jetbrains.annotations.ApiStatus
import java.awt.Graphics
import java.awt.Shape
import java.net.URL
import javax.swing.JEditorPane
import javax.swing.event.HyperlinkEvent
import javax.swing.text.DefaultCaret
import javax.swing.text.Element
import javax.swing.text.View
import javax.swing.text.html.HTML
import javax.swing.text.html.HTMLDocument
import javax.swing.text.html.ImageView
import javax.swing.text.html.InlineView
import javax.swing.text.html.StyleSheet

/**
 * Read-only editor pane intended to display simple HTML snippet
 */
@Suppress("FunctionName")
fun SimpleHtmlPane(
  additionalStyleSheet: StyleSheet? = null,
  additionalStyleSheetProvider: ((JBHtmlPane) -> StyleSheet)? = null,
  addBrowserListener: Boolean = true,
  customImageLoader: AsyncHtmlImageLoader? = null,
  baseUrl: URL? = null,
  aClass: Class<*> = HtmlEditorPaneUtil::class.java,
): JEditorPane =
  createHtmlPane(additionalStyleSheet, additionalStyleSheetProvider, addBrowserListener, customImageLoader, baseUrl, aClass,
                 keepParagraphPadding = false)

/**
 * Read-only editor pane intended to display rich text, such as a review comment, a review description or a commit description.
 * Unlike [SimpleHtmlPane], the pane keeps the paragraph padding, so two adjacent paragraphs have a space between them.
 */
@Suppress("FunctionName")
fun RichTextHtmlPane(
  addBrowserListener: Boolean = true,
  customImageLoader: AsyncHtmlImageLoader? = null,
  baseUrl: URL? = null,
): JEditorPane =
  createHtmlPane(null, null, addBrowserListener, customImageLoader, baseUrl, HtmlEditorPaneUtil::class.java,
                 keepParagraphPadding = true)

private const val NO_PARAGRAPH_PADDING_STYLE = "p { padding: 0 0 0 0; }\n"
private const val CUSTOM_IMAGE_STYLE = "p.custom_image { padding: 4px 0 4px 0; }"

/**
 * A line in the bounds color above each row of `td` cells. The header row of a Markdown table has `th` cells, so it
 * gets no line. The table has no spacing between its cells, so the line goes across the full row.
 *
 * The text of each cell starts at the top of its row. The rule is on the row, so the `valign` of a cell still wins.
 */
private fun tableRowRuleStyleSheet(): StyleSheet = StyleSheetUtil.loadStyleSheet(
  "table { border-spacing: 0; }\n" +
  "tr { vertical-align: top; }\n" +
  "td { border-top: ${JBUIScale.scale(1)}px solid ${ColorUtil.toHtmlColor(UIUtil.getBoundsColor())}; }"
)

/**
 * @param keepParagraphPadding keeps the default paragraph padding of [JBHtmlPane].
 * The padding of two adjacent paragraphs makes the space between them.
 */
private fun createHtmlPane(
  additionalStyleSheet: StyleSheet?,
  additionalStyleSheetProvider: ((JBHtmlPane) -> StyleSheet)?,
  addBrowserListener: Boolean,
  customImageLoader: AsyncHtmlImageLoader?,
  baseUrl: URL?,
  aClass: Class<*>,
  keepParagraphPadding: Boolean,
): JEditorPane =
  JBHtmlPane(
    JBHtmlPaneStyleConfiguration.builder().build(),
    JBHtmlPaneConfiguration.builder()
      .customStyleSheet(if (keepParagraphPadding) CUSTOM_IMAGE_STYLE else NO_PARAGRAPH_PADDING_STYLE + CUSTOM_IMAGE_STYLE)
      .customStyleSheetProvider { tableRowRuleStyleSheet() }
      .customStyleSheetProvider { additionalStyleSheet ?: StyleSheet() }
      .customStyleSheetProvider { pane -> additionalStyleSheetProvider?.invoke(pane) ?: StyleSheet() }
      .extensions(ExtendableHTMLViewFactory.Extensions.WORD_WRAP,
                  HtmlEditorPaneUtil.CONTENT_TOOLTIP,
                  HtmlEditorPaneUtil.inlineIconExtension(aClass),
                  HtmlEditorPaneUtil.IMAGES_EXTENSION,
                  ScrollableTablesExtension())
      .build()
  ).apply {
    isEditable = false
    isOpaque = false
    if (addBrowserListener) {
      addHyperlinkListener(BrowserHyperlinkListener.INSTANCE)
    }
    margin = JBInsets.emptyInsets()
    GraphicsUtil.setAntialiasingType(this, AntialiasingType.getAATextInfoForSwingComponent())

    (caret as DefaultCaret).updatePolicy = DefaultCaret.NEVER_UPDATE

    if (customImageLoader != null) {
      document.putProperty(AsyncHtmlImageLoader.KEY, customImageLoader)
    }
    if (baseUrl != null) {
      (document as HTMLDocument).base = baseUrl
    }

    name = "Simple HTML Pane"
  }

@Suppress("FunctionName")
fun SimpleHtmlPane(
  additionalStyleSheet: StyleSheet? = null,
  addBrowserListener: Boolean = true,
  customImageLoader: AsyncHtmlImageLoader? = null,
  baseUrl: URL? = null,
  aClass: Class<*> = HtmlEditorPaneUtil::class.java,
): JEditorPane = SimpleHtmlPane(additionalStyleSheet, null, addBrowserListener, customImageLoader, baseUrl, aClass)

/**
 * Read-only editor pane intended to display simple HTML snippet
 */
@Suppress("FunctionName")
fun SimpleHtmlPane(@Language("HTML") body: String): JEditorPane = SimpleHtmlPane().apply {
  setHtmlBody(body)
}

fun JEditorPane.setHtmlBody(@Language("HTML") body: String) {
  if (body.isEmpty()) {
    text = ""
  }
  else {
    @Suppress("HardCodedStringLiteral")
    text = "<html><body>$body</body></html>"
  }
  // JDK bug JBR-2256 - need to force height recalculation
  if (height == 0) {
    setSize(Int.MAX_VALUE / 2, Int.MAX_VALUE / 2)
  }
}

fun JEditorPane.onHyperlinkActivated(listener: (HyperlinkEvent) -> Unit) {
  addHyperlinkListener(object : HyperlinkAdapter() {
    override fun hyperlinkActivated(e: HyperlinkEvent) {
      listener(e)
    }
  })
}

object HtmlEditorPaneUtil {
  /**
   * Show tooltip from HTML title attribute
   *
   * Syntax is `<{CONTENT_TAG} title="{text}">`
   */
  val CONTENT_TOOLTIP: ExtendableHTMLViewFactory.Extension = ContentTooltipExtension

  /**
   * Show an icon inlined with the text
   *
   * Syntax is `<icon-inline src="..."/>`
   */
  @ApiStatus.ScheduledForRemoval
  @Deprecated("Use inlineIconExtension(Class<*> aClass)")
  val INLINE_ICON_EXTENSION: ExtendableHTMLViewFactory.Extension = inlineIconExtension()

  /**
   * Handles image loading and scaling
   */
  val IMAGES_EXTENSION: ExtendableHTMLViewFactory.Extension = ScalingImageExtension

  /**
   * Show an icon inlined with the text
   *
   * Syntax is `<icon-inline src="..."/>`
   *
   * To use icons from an icon collection class, enter the fully qualified name of the icon field
   * within the 'src' attribute.
   * This will only find icon classes that are on the classpath of the given class.
   *
   * @param aClass Class used for its classloader to find reflexive icons on the classpath.
   */
  fun inlineIconExtension(aClass: Class<*> = InlineIconExtension::class.java): ExtendableHTMLViewFactory.Extension =
    InlineIconExtension(aClass)
}

private object ContentTooltipExtension : ExtendableHTMLViewFactory.Extension {
  override fun invoke(elem: Element, defaultView: View): View? {
    if (defaultView.javaClass != InlineView::class.java) return null

    return object : InlineView(elem) {
      override fun getToolTipText(x: Float, y: Float, allocation: Shape?): String? {
        val title = element.attributes.getAttribute(HTML.Attribute.TITLE) as? String
        if (!title.isNullOrEmpty()) {
          return title
        }

        return super.getToolTipText(x, y, allocation)
      }
    }
  }
}

/**
 * @param aClass Class used for its classloader to find reflexive icons on the classpath.
 */
private class InlineIconExtension(private val aClass: Class<*>) : ExtendableHTMLViewFactory.Extension {
  companion object {
    const val ICON_INLINE_ELEMENT_NAME = "icon-inline" // NON-NLS
  }

  override fun invoke(elem: Element, view: View): View {
    if (ICON_INLINE_ELEMENT_NAME == elem.name) {
      val icon = elem.attributes.getAttribute(HTML.Attribute.SRC)?.let {
        val path = it as String

        IconLoader.findIcon(path, aClass, true, false)
      }

      if (icon != null) {
        return object : InlineView(elem) {

          override fun getPreferredSpan(axis: Int): Float {
            return when (axis) {
              X_AXIS -> icon.iconWidth.toFloat() + super.getPreferredSpan(axis)
              else -> super.getPreferredSpan(axis)
            }
          }

          override fun paint(g: Graphics, allocation: Shape) {
            super.paint(g, allocation)
            icon.paintIcon(null, g, allocation.bounds.x, allocation.bounds.y)
          }
        }
      }
    }
    return view
  }
}

// TODO - merge with FitToWidthImageViewExtension, Base64ImagesExtension and HiDpiImagesExtension,
//        deprecate HtmlEditorPaneUtil
private object ScalingImageExtension : ExtendableHTMLViewFactory.Extension {
  override fun invoke(elem: Element, view: View): View {
    if (view is ImageView) {
      return ResizingHtmlImageView(elem)
    }
    return view
  }
}

// this is a trip-wire to ensure these icons are available to the clients of the panel
// TODO: a better way to ensure icons are accessible (platform extension mb?)
@Suppress("unused")
private val IMPORT_STUB = DvcsImplIcons.BranchLabel
