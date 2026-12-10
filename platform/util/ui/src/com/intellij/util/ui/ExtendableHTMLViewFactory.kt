// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("ReplaceGetOrSet")

package com.intellij.util.ui

import com.intellij.openapi.diagnostic.thisLogger
import com.intellij.openapi.util.ScalableIcon
import com.intellij.openapi.util.UtilThreadingAssertions
import com.intellij.openapi.util.findIconUsingNewImplementation
import com.intellij.openapi.util.text.HtmlChunk
import com.intellij.ui.IconManager
import com.intellij.ui.icons.getClassNameByIconPath
import com.intellij.ui.icons.isReflectivePath
import com.intellij.ui.scale.JBUIScale
import com.intellij.ui.svg.AdaptiveImageView
import com.intellij.ui.svg.FitToWidthAdaptiveImageView
import com.intellij.util.asSafely
import com.intellij.util.text.nullize
import com.intellij.util.ui.ExtendableHTMLViewFactory.Extension
import com.intellij.util.ui.accessibility.ScreenReader
import com.intellij.util.ui.html.BlockViewEx
import com.intellij.util.ui.html.CssAttributesEx.BORDER_RADIUS
import com.intellij.util.ui.html.DetailsView
import com.intellij.util.ui.html.FitToWidthImageView
import com.intellij.util.ui.html.FormViewEx
import com.intellij.util.ui.html.GlyphViewFix
import com.intellij.util.ui.html.HRViewEx
import com.intellij.util.ui.html.HTML_Tag_DETAILS
import com.intellij.util.ui.html.HTML_Tag_SUMMARY
import com.intellij.util.ui.html.HiDpiScalingImageView
import com.intellij.util.ui.html.InlineViewEx
import com.intellij.util.ui.html.LineViewEx
import com.intellij.util.ui.html.ParagraphViewEx
import com.intellij.util.ui.html.SummaryView
import com.intellij.util.ui.html.WbrView
import com.intellij.util.ui.html.WordWrapParagraphView
import com.intellij.util.ui.html.getIntAttr
import com.jetbrains.JBR
import org.jetbrains.annotations.ApiStatus
import java.awt.AlphaComposite
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.Rectangle
import java.awt.Shape
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.IOException
import java.util.Base64
import java.util.BitSet
import javax.imageio.ImageIO
import javax.swing.Icon
import javax.swing.text.AbstractDocument
import javax.swing.text.BadLocationException
import javax.swing.text.Element
import javax.swing.text.Position.Bias
import javax.swing.text.SimpleAttributeSet
import javax.swing.text.StyleConstants
import javax.swing.text.View
import javax.swing.text.ViewFactory
import javax.swing.text.html.BlockView
import javax.swing.text.html.CSS
import javax.swing.text.html.FormView
import javax.swing.text.html.HTML
import javax.swing.text.html.HTMLEditorKit
import javax.swing.text.html.HTMLEditorKit.HTMLFactory
import javax.swing.text.html.ImageView
import javax.swing.text.html.InlineView
import javax.swing.text.html.ParagraphView
import javax.swing.text.html.parser.ContentModel
import javax.swing.text.html.parser.DTD
import javax.swing.text.html.parser.ParserDelegator

/**
 * Pluggable [HTMLFactory] which allows overriding and adding functionality to [HTMLFactory] without using inheritance
 */
class ExtendableHTMLViewFactory internal constructor(
  private val extensions: List<(Element, View) -> View?>,
  private val base: ViewFactory = HTMLEditorKit().viewFactory,
) : HTMLFactory() {
  internal constructor(vararg extensions: (Element, View) -> View?) : this(extensions.asList())

  override fun create(element: Element): View {
    UtilThreadingAssertions.softAssertAwtOperationsThread()

    val defaultView = base.create(element)
    for (extension in extensions) {
      val view = extension(element, defaultView)
      if (view != null && view !== defaultView) {
        return view
      }
    }
    return defaultView
  }

  companion object {
    @JvmField
    internal val DEFAULT_EXTENSIONS: List<Extension> = listOf(
      Extensions.ICONS, Extensions.HIDPI_IMAGES,
      Extensions.INLINE_VIEW_EX, Extensions.WBR_SUPPORT, Extensions.PARAGRAPH_VIEW_EX,
      Extensions.LINE_VIEW_EX, Extensions.BLOCK_VIEW_EX, Extensions.FORM_VIEW_EX,
    )

    @JvmField
    internal val DEFAULT: ExtendableHTMLViewFactory = ExtendableHTMLViewFactory(DEFAULT_EXTENSIONS)

    private val DEFAULT_EXTENSIONS_WORD_WRAP = DEFAULT_EXTENSIONS + Extensions.WORD_WRAP

    @JvmField
    internal val DEFAULT_WORD_WRAP: ExtendableHTMLViewFactory = ExtendableHTMLViewFactory(DEFAULT_EXTENSIONS_WORD_WRAP)

    init {
      try {
        GlyphViewFix.init()
      } catch (_: NoClassDefFoundError) {
        if (JBR.isAvailable()) {
          thisLogger().error("GlyphViewFix is no longer compatible with JBR")
        }
        //else ignore - GlyphViewFix is not available in non-JBR environment
      }
    }

  }

  @FunctionalInterface
  interface Extension : (Element, View) -> View?

  /**
   * Collection of most popular features
   */
  object Extensions {
    /**
     * Render icons from the provided map
     *
     * Syntax is `<icon src='MAP_KEY'>`
     */
    @JvmStatic
    fun icons(preLoaded: Map<String, Icon> = emptyMap()): Extension = if (preLoaded.isEmpty()) ICONS else IconExtension(preLoaded)

    /**
     * Render icons provided by [existingIconsProvider]
     *
     * Syntax is `<icon src='KEY'>`
     */
    @JvmStatic
    fun icons(existingIconsProvider: (key: String) -> Icon?): Extension = IconExtension(existingIconsProvider)

    /**
     * Render icons provided by [htmlChunk]
     *
     * Syntax is `<icon src='KEY'>`
     */
    @JvmStatic
    fun icons(htmlChunk: HtmlChunk): Extension = IconExtension { htmlChunk.findIcon(it) }

    /**
     * Render icons from IJ icon classes
     *
     * Syntax is `<icon src='FQN_FOR_ICON'>`
     */
    @JvmField
    val ICONS: Extension = IconExtension(emptyMap())

    /**
     * Wrap words that are too long, for example, A_TEST_TABLE_SINGLE_ROW_UPDATE_AUTOCOMMIT_A_FIK
     *
     * A paragraph in a table cell keeps its widest word whole, up to a width of 16 em. A word of a cell ends at a
     * white space, a no-break space, a zero width space, a `<wbr>`, and a forced break.
     *
     * A paragraph supports the CSS `line-height` and the `title` tooltip, as with [PARAGRAPH_VIEW_EX]. A paragraph
     * with a CSS `width` or `height` keeps that size. A narrower pane makes the paragraph narrower.
     */
    @JvmField
    val WORD_WRAP: Extension = WordWrapExtension()

    /**
     * Supports rendering of inline elements, like <span>, with paddings, margins
     * and rounded corners (through `border-radius` CSS property).
     */
    @JvmField
    val INLINE_VIEW_EX: Extension = InlineViewExExtension()

    /**
     * Supports rendering of block elements, like <div>,
     * with rounded corners (through `border-radius` CSS property).
     */
    @JvmField
    val BLOCK_VIEW_EX: Extension = BlockViewExExtension()

    /**
     * Supports improved handling of form controls, like <input> or <form>.
     */
    @JvmField
    val FORM_VIEW_EX: Extension = FormViewExExtension()

    /**
     * Supports line-height property (%, px and no-unit) in paragraphs.
     */
    @JvmField
    val PARAGRAPH_VIEW_EX: Extension = ParagraphViewExExtension()

    /**
     * Supports line-height property (%, px and no-unit) in paragraphs.
     */
    @JvmField
    val LINE_VIEW_EX: Extension = LineViewExExtension()

    /**
     * Renders images with proper scaling according to sysScale
     */
    @JvmField
    val HIDPI_IMAGES: Extension = HiDpiImagesExtension()

    /**
     * Renders images in a fit-to-width manner.
     *
     * Too large image will not cause HTML editor pane to resize,
     * but will be scaled down to fit the editor's width.
     */
    @JvmField
    val FIT_TO_WIDTH_IMAGES: Extension = FitToWidthImageViewExtension()

    @JvmField
    val ADAPTIVE_IMAGE_EXTENSION: Extension = AdaptiveImageViewExtension()

    @JvmField
    val FIT_TO_WIDTH_ADAPTIVE_IMAGE_EXTENSION: Extension = FitToWidthAdaptiveImageViewExtension()

    /**
     * Adds support for `<wbr>` tags
     */
    @JvmField
    val WBR_SUPPORT: Extension = WbrSupportExtension()

    /**
     * Adds support for `<hr>` rendering as block view
     */
    @JvmField
    val BLOCK_HR_SUPPORT: Extension = BlockHrSupportExtension()

    /**
     * Adds support for `<details>`/`<summary>` tags
     */
    @JvmField
    val DETAILS_SUMMARY_SUPPORT: Extension = DetailsSummarySupportExtension()
  }

  @ApiStatus.Internal
  interface ScaledHtmlJEditorPane {
    val contentsScaleFactor: Float
  }
}

private class IconExtension(private val existingIconProvider: (key: String) -> Icon?) : Extension {
  constructor(preloadedIcons: Map<String, Icon>) : this(preloadedIcons::get)

  override fun invoke(element: Element, defaultView: View): View? {
    if (StyleConstants.IconElementName != element.name) {
      return null
    }

    val src = element.attributes.getAttribute(HTML.Attribute.SRC) as? String ?: return null
    val icon = getIcon(src) ?: return null
    return JBIconView(element, icon)
  }

  private fun getIcon(src: String): Icon? {
    val existingIcon = existingIconProvider(src)
    if (existingIcon != null) {
      return existingIcon
    }

    val classLoader = if (isReflectivePath(src)) {
      val className = getClassNameByIconPath(src)
      IconManager.getInstance().getClassLoaderByClassName(className)
    }
    else null

    return findIconUsingNewImplementation(
      path = src,
      classLoader = classLoader ?: ExtendableHTMLViewFactory::class.java.classLoader,
    )
  }
}

/**
 * @see [javax.swing.text.IconView]
 */
private class JBIconView(elem: Element, private val icon: Icon) : View(elem) {
  override fun getPreferredSpan(axis: Int): Float {
    val scaleFactor = container.asSafely<ExtendableHTMLViewFactory.ScaledHtmlJEditorPane>()?.contentsScaleFactor ?: 1f
    return when (axis) {
      X_AXIS -> icon.iconWidth.toFloat() * scaleFactor
      Y_AXIS -> icon.iconHeight.toFloat() * scaleFactor
      else -> throw IllegalArgumentException("Invalid axis: $axis")
    }
  }

  override fun getAlignment(axis: Int): Float {
    // 12 is a "standard" font height that has a user scale of 1
    val scaleFactor = container.asSafely<ExtendableHTMLViewFactory.ScaledHtmlJEditorPane>()?.contentsScaleFactor ?: 1f
    val fontSize = container?.font?.size
    return if (axis == Y_AXIS && fontSize != null) JBUIScale.scale(fontSize) / (icon.iconHeight.toFloat() * scaleFactor)
    else super.getAlignment(axis)
  }

  override fun getToolTipText(x: Float, y: Float, allocation: Shape): String? {
    return (element.attributes.getAttribute(HTML.Attribute.ALT) as? String)?.nullize(true)
  }

  override fun paint(g: Graphics, allocation: Shape) {
    val g2d = g as Graphics2D
    val savedComposite = g2d.composite
    g2d.composite = AlphaComposite.SrcOver // support transparency

    val scaleFactor = container.asSafely<ExtendableHTMLViewFactory.ScaledHtmlJEditorPane>()?.contentsScaleFactor ?: 1f
    val scaledIcon = if (icon is ScalableIcon && scaleFactor != 1f)
      icon.scale(scaleFactor)
    else
      icon
    scaledIcon.paintIcon(null, g, allocation.bounds.x, allocation.bounds.y)
    g2d.composite = savedComposite
  }

  @Suppress("DuplicatedCode")
  @Throws(BadLocationException::class)
  override fun modelToView(pos: Int, a: Shape, b: Bias): Shape {
    val p0 = startOffset
    val p1 = endOffset
    if (pos in p0..p1) {
      val r = a.bounds
      if (pos == p1) {
        r.x += r.width
      }
      r.width = 0
      if (ScreenReader.isActive() && container != null) {
        // Align with text for proper line bounds calculation for screen readers.
        val fm = container.getFontMetrics(container.font)
        r.y += r.height - fm.descent + 1
      }
      return r
    }
    throw BadLocationException("$pos not in range $p0,$p1", pos)
  }

  override fun viewToModel(x: Float, y: Float, a: Shape, bias: Array<Bias>): Int {
    val alloc = a as Rectangle
    if (x < alloc.x + alloc.width / 2f) {
      bias[0] = Bias.Forward
      return startOffset
    }
    bias[0] = Bias.Backward
    return endOffset
  }
}

private class Base64ImagesExtension : Extension {
  override fun invoke(elem: Element, defaultView: View): View? {
    if ("img" != elem.name) return null

    val src = (elem.attributes.getAttribute(HTML.Attribute.SRC) as? String)?.takeIf {
      // example: "data:image/png;base64,ENCODED_IMAGE_HERE"
      it.startsWith("data:image") && it.contains("base64")
    } ?: return null

    val encodedImage = src.split(',').takeIf { it.size == 2 }?.get(1) ?: return null

    try {
      val image = ByteArrayInputStream(Base64.getDecoder().decode(encodedImage)).use(ImageIO::read) ?: return null
      return BufferedImageView(elem, image)
    }
    catch (e: java.lang.IllegalArgumentException) {
      thisLogger().debug(e)
    }
    catch (e: IOException) {
      thisLogger().debug(e)
    }
    return null
  }

  private class BufferedImageView(elem: Element, private val bufferedImage: BufferedImage) : View(elem) {
    private val width: Int
    private val height: Int
    private val border: Int
    private val vAlign: Float

    init {
      val width = getIntAttr(HTML.Attribute.WIDTH, -1)
      val height = getIntAttr(HTML.Attribute.HEIGHT, -1)
      val aspectRatio: Int = bufferedImage.width / bufferedImage.height

      if (width < 0 && height < 0) {
        this.width = bufferedImage.width
        this.height = bufferedImage.height
      }
      else if (width < 0) {
        this.width = height * aspectRatio
        this.height = height
      }
      else if (height < 0) {
        this.width = width
        this.height = width / aspectRatio
      }
      else {
        this.width = width
        this.height = height
      }
      border = getIntAttr(HTML.Attribute.BORDER, DEFAULT_BORDER)
      var alignment = elem.attributes.getAttribute(HTML.Attribute.ALIGN)
      var vAlign = 1.0f
      if (alignment != null) {
        alignment = alignment.toString()
        if ("top" == alignment) {
          vAlign = 0f
        }
        else if ("middle" == alignment) {
          vAlign = .5f
        }
      }
      this.vAlign = vAlign
    }

    private fun getIntAttr(name: HTML.Attribute, defaultValue: Int): Int {
      return element.getIntAttr(name, defaultValue)
    }

    override fun getPreferredSpan(axis: Int): Float {
      return when (axis) {
        X_AXIS -> (width + 2 * border).toFloat()
        Y_AXIS -> (height + 2 * border).toFloat()
        else -> throw IllegalArgumentException("Invalid axis: $axis")
      }
    }

    override fun getToolTipText(x: Float, y: Float, allocation: Shape): String? =
      super.getElement().attributes.getAttribute(HTML.Attribute.ALT) as? String

    override fun paint(g: Graphics, a: Shape) {
      val bounds = a.bounds
      g.drawImage(bufferedImage, bounds.x + border, bounds.y + border, width, height, null)
    }

    @Suppress("DuplicatedCode")
    override fun modelToView(pos: Int, a: Shape, b: Bias): Shape? {
      val p0 = startOffset
      val p1 = endOffset
      if (pos in p0..p1) {
        val r = a.bounds
        if (pos == p1) {
          r.x += r.width
        }
        r.width = 0
        return r
      }
      return null
    }

    override fun viewToModel(x: Float, y: Float, a: Shape, bias: Array<Bias>): Int {
      val alloc = a as Rectangle
      if (x < alloc.x + alloc.width) {
        bias[0] = Bias.Forward
        return startOffset
      }
      bias[0] = Bias.Backward
      return endOffset
    }

    override fun getAlignment(axis: Int): Float = if (axis == Y_AXIS) vAlign else super.getAlignment(axis)

    companion object {
      private const val DEFAULT_BORDER = 0
    }
  }
}

private class WordWrapExtension : Extension {
  override fun invoke(elem: Element, defaultView: View): View? {
    if (defaultView !is ParagraphView) return null

    return WordWrapParagraphView(elem)
  }
}

private class InlineViewExExtension : Extension {
  override fun invoke(element: Element, view: View): View? {
    if (view.javaClass != InlineView::class.java) return null
    val attrs = view.attributes
    if (attrs.getAttribute(CSS.Attribute.PADDING) != null
        || attrs.getAttribute(CSS.Attribute.PADDING_BOTTOM) != null
        || attrs.getAttribute(CSS.Attribute.PADDING_LEFT) != null
        || attrs.getAttribute(CSS.Attribute.PADDING_TOP) != null
        || attrs.getAttribute(CSS.Attribute.PADDING_RIGHT) != null
        || attrs.getAttribute(CSS.Attribute.MARGIN) != null
        || attrs.getAttribute(CSS.Attribute.MARGIN_BOTTOM) != null
        || attrs.getAttribute(CSS.Attribute.MARGIN_LEFT) != null
        || attrs.getAttribute(CSS.Attribute.MARGIN_TOP) != null
        || attrs.getAttribute(CSS.Attribute.MARGIN_RIGHT) != null
        || element.attributes.getAttribute(HTML.Attribute.TITLE) != null
        || attrs.getAttribute(BORDER_RADIUS)?.asSafely<String>() != null
    ) {
      return InlineViewEx(element)
    }
    return null
  }
}

private class BlockViewExExtension : Extension {
  override fun invoke(element: Element, view: View): View? {
    if (view.javaClass != BlockView::class.java) return null
    val attrs = view.attributes
    if (attrs.getAttribute(BORDER_RADIUS)?.asSafely<String>() != null
        || element.attributes.getAttribute(HTML.Attribute.TITLE) != null
    ) {
      return BlockViewEx(element, (view as BlockView).axis)
    }
    return null
  }
}

private class FormViewExExtension : Extension {
  override fun invoke(element: Element, view: View): View? {
    if (view.javaClass != FormView::class.java) return null
    return FormViewEx(element)
  }
}

private class ParagraphViewExExtension : Extension {
  override fun invoke(element: Element, view: View): View? {
    if (view.javaClass != ParagraphView::class.java) return null
    val attrs = view.attributes
    if (
      (attrs.getAttribute(CSS.Attribute.LINE_HEIGHT) != null
       || element.attributes.getAttribute(HTML.Attribute.TITLE) != null)
    ) {
      return ParagraphViewEx(element)
    }
    return null
  }
}

private class LineViewExExtension : Extension {
  override fun invoke(element: Element, view: View): View? {
    if (view !is ParagraphView || view.javaClass.simpleName != "LineView") return null
    return LineViewEx(element)
  }
}

private class FitToWidthImageViewExtension : Extension {
  override fun invoke(element: Element, view: View): View? = if (view is ImageView) FitToWidthImageView(element) else null
}

private class AdaptiveImageViewExtension : Extension {
  override fun invoke(element: Element, view: View): View? = when (view) {
    is ImageView -> AdaptiveImageView(element)
    else -> null
  }
}

private class FitToWidthAdaptiveImageViewExtension : Extension {
  override fun invoke(element: Element, view: View): View? = if (view is ImageView) FitToWidthAdaptiveImageView(element) else null
}

private class WbrSupportExtension : Extension {
  override fun invoke(elem: Element, defaultView: View): View? = if (elem.name.equals("wbr", true)) WbrView(elem) else null
}

private class BlockHrSupportExtension : Extension {
  override fun invoke(element: Element, defaultView: View): View? {
    val attrs = element.attributes
    if (attrs.getAttribute(AbstractDocument.ElementNameAttribute) == null &&
        attrs.getAttribute(StyleConstants.NameAttribute) === HTML.Tag.HR) {
      if (element.attributes.getAttribute(HTML.Tag.HR) == null) {
        (element.document as JBHtmlEditorKit.JBHtmlDocument).tryRunUnderWriteLock {
          (element as AbstractDocument.AbstractElement).addAttribute(HTML.Tag.HR, SimpleAttributeSet())
        }
      }
      return HRViewEx(element, View.Y_AXIS)
    }
    else {
      return null
    }
  }
}

private class DetailsSummarySupportExtension : Extension {

  companion object {
    init {
      (ParserDelegator::class.java.getDeclaredMethod("getDefaultDTD")
        .also { it.isAccessible = true }
        .invoke(null) as DTD).let { dtd ->

        // register new tags and make details available under div tag

        val div = dtd.getElement("div")
        val divContentModelExpr = (div.content.content as ContentModel)
        val origDivElements = divContentModelExpr.content as ContentModel

        val summary = dtd.defineElement(
          "summary", DTD.MODEL, false, false, div.content,
          BitSet(), BitSet(), div.attributes)

        val details = dtd.defineElement(
          "details", DTD.MODEL, false, false,
          ContentModel(42, ContentModel(124, ContentModel(0, summary, origDivElements))),
          BitSet(), BitSet(), div.attributes)

        divContentModelExpr.content = ContentModel(0, details, origDivElements)
      }

    }
  }

  override fun invoke(element: Element, defaultView: View): View? =
    if (element.name.equals("details", true)) {
      if (element.attributes.getAttribute(HTML_Tag_DETAILS) == null) {
        (element.document as JBHtmlEditorKit.JBHtmlDocument).tryRunUnderWriteLock {
          (element as AbstractDocument.AbstractElement).addAttribute(HTML_Tag_DETAILS, SimpleAttributeSet())
        }
      }
      DetailsView(element, View.Y_AXIS)
    }
    else if (element.name.equals("summary", true)) {
      if (element.attributes.getAttribute(HTML_Tag_SUMMARY) == null) {
        (element.document as JBHtmlEditorKit.JBHtmlDocument).tryRunUnderWriteLock {
          (element as AbstractDocument.AbstractElement).addAttribute(HTML_Tag_SUMMARY, SimpleAttributeSet())
        }
      }
      SummaryView(element, View.Y_AXIS)
    }
    else
      null
}

private class HiDpiImagesExtension : Extension {
  override fun invoke(elem: Element, defaultView: View): View? {
    if (defaultView !is ImageView) return null
    return HiDpiScalingImageView(elem)
  }
}