// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.application.productMigration

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.openapi.diagnostic.logger
import com.intellij.icons.AllIcons
import com.intellij.openapi.util.NlsSafe
import com.intellij.ui.components.ActionLink
import com.intellij.ui.scale.JBUIScale
import com.intellij.ui.scale.ScaleContext
import com.intellij.ui.scale.ScaleType
import com.intellij.ui.svg.getSvgDocumentSize
import com.intellij.ui.svg.renderSvgWithSize
import com.intellij.util.concurrency.AppExecutorUtil
import com.intellij.util.concurrency.annotations.RequiresEdt
import com.intellij.util.ui.ImageUtil
import com.intellij.util.ui.JBFont
import com.intellij.util.ui.JBImageIcon
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import org.jetbrains.annotations.ApiStatus
import java.awt.Dimension
import java.awt.EventQueue
import java.awt.Font
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JPanel
import java.io.ByteArrayInputStream
import javax.imageio.ImageIO
import javax.accessibility.AccessibleContext
import javax.accessibility.AccessibleRole
import javax.swing.Icon
import javax.swing.JButton
import javax.swing.JTextPane
import javax.swing.text.JTextComponent
import javax.swing.text.SimpleAttributeSet
import javax.swing.text.StyleConstants
import kotlin.math.min

/** Swing shows the text of a label or a button as plain text when this client property is true. */
internal const val HTML_DISABLE_PROPERTY = "html.disable"

/** The SVG data of the light and the dark variant of one image. */
@ApiStatus.Internal
class MigrationImageData(val light: ByteArray, val dark: ByteArray)

/** Renders the [isDark] variant of [image] so that it fits into [maxWidth] and [maxHeight]. */
private fun migrationSvgIcon(image: MigrationImageData, maxWidth: Int, maxHeight: Int, isDark: Boolean): Icon {
  val data = if (isDark) image.dark else image.light
  return migrationSvgIcon(data, getSvgDocumentSize(data), maxWidth, maxHeight)
}

/** The same, for a document whose [size] is already known: the SVG is not parsed once more to find it. */
private fun migrationSvgIcon(data: ByteArray, size: java.awt.geom.Rectangle2D.Float, maxWidth: Int, maxHeight: Int): Icon {
  val ratio = min(maxWidth / size.width.coerceAtLeast(1f), maxHeight / size.height.coerceAtLeast(1f))
  val width = size.width.coerceAtLeast(1f) * ratio
  val height = size.height.coerceAtLeast(1f) * ratio
  val context = ScaleContext.create()
  val rendered = renderSvgWithSize(ByteArrayInputStream(data), width, height, context.getScale(ScaleType.SYS_SCALE).toFloat())
  return JBImageIcon(ImageUtil.ensureHiDPI(rendered, context, width.toDouble(), height.toDouble()))
}

/**
 * The [isDark] variant of [image], fitted into [maxWidth] and [maxHeight] and centered there. The icon always has this size.
 * The picture renders outside the EDT, so the first paint of a theme draws nothing.
 * A picture that cannot be drawn leaves the icon empty, and the log gets the reason.
 */
@ApiStatus.Internal
fun migrationLogoIcon(image: MigrationImageData, maxWidth: Int, maxHeight: Int, isDark: () -> Boolean): Icon {
  val pictures = ThemedRenderCache { dark -> migrationSvgIcon(image, maxWidth, maxHeight, dark) }
  return object : Icon {
    override fun getIconWidth(): Int = maxWidth
    override fun getIconHeight(): Int = maxHeight
    override fun paintIcon(c: java.awt.Component?, g: java.awt.Graphics, x: Int, y: Int) {
      val picture = pictures.get(isDark(), c) ?: return
      picture.paintIcon(c, g, x + (maxWidth - picture.iconWidth) / 2, y + (maxHeight - picture.iconHeight) / 2)
    }
  }
}

/**
 * Renders a picture once for each theme, on a pooled thread. [render] gets `true` for the dark theme.
 * The first [get] of a theme starts the render and returns `null`.
 * When the picture is ready, the component of that call is painted again, and [get] returns the picture.
 */
private class ThemedRenderCache(private val render: (dark: Boolean) -> Icon) {
  /** Only the EDT uses it. A theme maps to `null` while its picture is rendered, or when the picture cannot be drawn. */
  private val pictures = HashMap<Boolean, Icon?>()

  @RequiresEdt
  fun get(dark: Boolean, component: java.awt.Component?): Icon? {
    if (dark !in pictures) {
      pictures[dark] = null
      AppExecutorUtil.getAppExecutorService().execute {
        val picture = try {
          render(dark)
        }
        catch (e: Exception) {
          rethrowControlFlowException(e)
          logger<ThemedRenderCache>().warn("a picture of the migration window cannot be drawn", e)
          null
        }
        if (picture != null) {
          EventQueue.invokeLater {
            pictures[dark] = picture
            component?.repaint()
          }
        }
      }
    }
    return pictures[dark]
  }
}

/**
 * A wrapped text that Swing never renders as HTML. The migration dialog shows server texts with it.
 * [lineHeight] is the line height in points of the Paragraph text style (13 pt text on 18 pt lines); `null` keeps the height of the font.
 */
@ApiStatus.Internal
fun plainTextArea(text: @NlsSafe String, font: Font, width: Int, lineHeight: Int? = null): JTextComponent {
  return PlainTextPane().apply {
    isEditable = false
    isFocusable = false
    isOpaque = false
    border = JBUI.Borders.empty()
    this.font = font
    foreground = UIUtil.getLabelForeground()
    // a blank line between paragraphs is not an empty line of text: the gap is a fixed space above the next paragraph
    this.text = if (lineHeight != null) withoutBlankLines(text) else text
    if (lineHeight != null) {
      val fontHeight = getFontMetrics(font).height
      val spacing = (JBUI.scale(lineHeight) - fontHeight).coerceAtLeast(0) / fontHeight.toFloat()
      val attributes = SimpleAttributeSet()
      StyleConstants.setLineSpacing(attributes, spacing)
      styledDocument.setParagraphAttributes(0, styledDocument.length, attributes, false)
      val root = styledDocument.defaultRootElement
      for (index in 1 until root.elementCount) {
        val paragraph = root.getElement(index)
        val spaced = SimpleAttributeSet(attributes)
        StyleConstants.setSpaceAbove(spaced, JBUI.scale(MIGRATION_PARAGRAPH_GAP).toFloat())
        styledDocument.setParagraphAttributes(paragraph.startOffset, paragraph.endOffset - paragraph.startOffset, spaced, false)
      }
    }
    // a wrapped text computes its height from its current width
    setSize(width, Short.MAX_VALUE.toInt())
    preferredSize = Dimension(width, preferredSize.height)
  }
}

/** The lines of [text] that are not blank, so that one line break separates two paragraphs. */
private fun withoutBlankLines(text: @NlsSafe String): @NlsSafe String = buildString {
  for (line in text.trim().lines()) {
    if (line.isBlank()) continue
    if (isNotEmpty()) append('\n')
    append(line)
  }
}

/** A read-only text. A screen reader announces it as a label, not as a text field. */
private class PlainTextPane : JTextPane() {
  override fun getAccessibleContext(): AccessibleContext {
    if (accessibleContext == null) {
      accessibleContext = object : AccessibleJTextComponent() {
        override fun getAccessibleRole(): AccessibleRole = AccessibleRole.LABEL
      }
    }
    return accessibleContext
  }
}

/** The space in points between two paragraphs of one text. A blank line in the text becomes this gap, not an empty line. */
private const val MIGRATION_PARAGRAPH_GAP = 8

/** The line height of the Paragraph text style in points: 13 pt text on 18 pt lines. */
@ApiStatus.Internal
const val MIGRATION_PARAGRAPH_LINE_HEIGHT: Int = 18

/**
 * A button whose text Swing never renders as HTML.
 */
@ApiStatus.Internal
fun plainTextButton(text: @NlsSafe String, action: () -> Unit): JButton {
  return JButton().apply {
    putClientProperty(HTML_DISABLE_PROPERTY, true)
    this.text = text
    addActionListener { action() }
  }
}

/**
 * A link whose text Swing never renders as HTML.
 */
@ApiStatus.Internal
fun plainTextLink(text: @NlsSafe String, action: () -> Unit): ActionLink {
  return ActionLink().apply {
    putClientProperty(HTML_DISABLE_PROPERTY, true)
    this.text = text
    setExternalLinkIcon()
    addActionListener { action() }
  }
}

// The sizes of the migration windows follow the Figma mockup "Dialog - GoLand moves to Unified IDE".
/** The size of a logo of a product, in points. */
@ApiStatus.Internal
const val MIGRATION_LOGO_SIZE: Int = 48

/** The inset at the left and the right edge of a migration window, in points. */
@ApiStatus.Internal
const val MIGRATION_SIDE_INSET: Int = 32

/** The inset at the top edge of a migration window, in points. */
@ApiStatus.Internal
const val MIGRATION_TOP_INSET: Int = 24

private const val ARROW_GAP = 12
private const val TITLE_TOP_GAP = 16
private const val BODY_TOP_GAP = 24

/**
 * The head of a migration window: the logos with an arrow between them, the title, and the text under it.
 * The offer window and the redirect window show the same head, so the sizes are defined here once.
 * [contentWidth] is the width of the texts in pixels. The panel has no border: the window sets the insets.
 */
@ApiStatus.Internal
fun migrationHeaderPanel(
  sourceLogo: Icon,
  targetLogo: Icon,
  title: @NlsSafe String,
  body: @NlsSafe String,
  contentWidth: Int,
): JComponent {
  val logos = JPanel().apply {
    layout = BoxLayout(this, BoxLayout.X_AXIS)
    isOpaque = false
    alignmentX = 0f
    add(JLabel(sourceLogo))
    add(Box.createHorizontalStrut(JBUI.scale(ARROW_GAP)))
    add(JLabel(AllIcons.Actions.Forward))
    add(Box.createHorizontalStrut(JBUI.scale(ARROW_GAP)))
    add(JLabel(targetLogo))
  }
  return JPanel().apply {
    layout = BoxLayout(this, BoxLayout.Y_AXIS)
    isOpaque = false
    add(logos)
    add(Box.createVerticalStrut(JBUI.scale(TITLE_TOP_GAP)))
    add(plainTextArea(title, JBFont.h1().asBold(), contentWidth).apply { alignmentX = 0f })
    add(Box.createVerticalStrut(JBUI.scale(BODY_TOP_GAP)))
    add(plainTextArea(body, JBFont.label(), contentWidth, MIGRATION_PARAGRAPH_LINE_HEIGHT).apply { alignmentX = 0f })
  }
}

/** `true` when [data] starts with the PNG signature. */
@ApiStatus.Internal
fun isMigrationPng(data: ByteArray): Boolean =
  data.size > 8 && data[0] == 0x89.toByte() && data[1] == 'P'.code.toByte() && data[2] == 'N'.code.toByte() && data[3] == 'G'.code.toByte()

/**
 * Throws when [data] is neither a PNG nor an SVG that can be drawn. A background picture may be either.
 * A PNG is checked by its header only: [MigrationBackground] decodes the pixels once for each theme.
 */
@ApiStatus.Internal
fun checkMigrationBackground(data: ByteArray) {
  if (isMigrationPng(data)) {
    val size = readMigrationPngSize(data)
    require(size.width in 1..MAX_BACKGROUND_PNG_WIDTH && size.height in 1..MAX_BACKGROUND_PNG_HEIGHT) {
      "the PNG is ${size.width}x${size.height} pixels, the limit is ${MAX_BACKGROUND_PNG_WIDTH}x${MAX_BACKGROUND_PNG_HEIGHT}"
    }
  }
  else {
    getSvgDocumentSize(data)
  }
}

/**
 * Returns [image] when both of its variants pass [checkMigrationBackground], else `null`.
 * A window without a background still works, so a bad background gives a warning with [source] and the reason.
 */
@ApiStatus.Internal
fun checkedMigrationBackground(image: MigrationImageData, source: String): MigrationImageData? {
  for ((variant, data) in listOf("light" to image.light, "dark" to image.dark)) {
    try {
      checkMigrationBackground(data)
    }
    catch (e: Exception) {
      rethrowControlFlowException(e)
      logger<MigrationBackground>().warn("the migration background ${source} is dropped: the ${variant} variant is not valid: ${e.message}")
      return null
    }
  }
  return image
}

/** Reads the size of a PNG from its header, without decoding the pixels: a small file may unpack to a very big image. */
@ApiStatus.Internal
fun readMigrationPngSize(data: ByteArray): Dimension {
  val stream = ImageIO.createImageInputStream(ByteArrayInputStream(data)) ?: throw IllegalArgumentException("the PNG cannot be read")
  stream.use {
    val readers = ImageIO.getImageReaders(stream)
    if (!readers.hasNext()) throw IllegalArgumentException("the PNG cannot be read")
    val reader = readers.next()
    try {
      reader.input = stream
      return Dimension(reader.getWidth(0), reader.getHeight(0))
    }
    finally {
      reader.dispose()
    }
  }
}

/**
 * The background picture of a migration window, an SVG or a PNG. It is drawn 1:1 at the top right corner, under the text.
 * Nothing is resized. What does not fit is cut off by the window.
 *
 * A PNG must be exported at 2x: [PNG_DENSITY] pixels are one point of the window, so a 1000x878 file takes 500x439 points.
 * A PNG at 1x looks blurry on a HiDPI screen. One unit of an SVG is one point.
 *
 * The picture of each theme is rendered once, on a pooled thread. The first paint of a theme starts it and draws nothing.
 * When the picture is ready, the component of that paint is painted again.
 */
@ApiStatus.Internal
class MigrationBackground(private val image: MigrationImageData, private val isDark: () -> Boolean) {
  private val pictures = ThemedRenderCache { dark -> createIcon(if (dark) image.dark else image.light) }

  @RequiresEdt
  fun paint(c: java.awt.Component, g: java.awt.Graphics, windowWidth: Int, @Suppress("UNUSED_PARAMETER") windowHeight: Int) {
    pictures.get(isDark(), c)?.let { it.paintIcon(c, g, windowWidth - it.iconWidth, 0) }
  }

  private fun createIcon(data: ByteArray): Icon {
    val scale = JBUIScale.scale(1f)
    if (!isMigrationPng(data)) {
      val size = getSvgDocumentSize(data)
      return migrationSvgIcon(data, size, kotlin.math.ceil(size.width * scale).toInt().coerceAtLeast(1),
                              kotlin.math.ceil(size.height * scale).toInt().coerceAtLeast(1))
    }
    val picture = ImageIO.read(ByteArrayInputStream(data))
    val width = kotlin.math.ceil(picture.width * scale / PNG_DENSITY).toInt()
    val height = kotlin.math.ceil(picture.height * scale / PNG_DENSITY).toInt()
    return object : Icon {
      override fun getIconWidth(): Int = width
      override fun getIconHeight(): Int = height
      override fun paintIcon(c: java.awt.Component?, g: java.awt.Graphics, x: Int, y: Int) {
        // a picture drawn bigger than its pixels (a HiDPI screen) is smoothed, not blown up into squares
        val g2 = g.create() as java.awt.Graphics2D
        try {
          g2.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION, java.awt.RenderingHints.VALUE_INTERPOLATION_BICUBIC)
          g2.setRenderingHint(java.awt.RenderingHints.KEY_RENDERING, java.awt.RenderingHints.VALUE_RENDER_QUALITY)
          g2.drawImage(picture, x, y, width, height, null)
        }
        finally {
          g2.dispose()
        }
      }
    }
  }
}

/** A PNG background is exported at 2x: this many of its pixels make one point of the window. */
private const val PNG_DENSITY = 2f

// A PNG wider than the widest window (in pixels) is never fully visible, so the width limit is that window at the PNG density.
// The height gets the same limit. Decoding 1200x1200 takes about 14 ms and 5 MB, 4000x4000 about 81 ms and 61 MB.
private const val MAX_BACKGROUND_PNG_WIDTH = (MAX_REDIRECT_WIDTH * PNG_DENSITY).toInt()
private const val MAX_BACKGROUND_PNG_HEIGHT = MAX_BACKGROUND_PNG_WIDTH
