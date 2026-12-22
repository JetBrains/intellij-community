// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.markdown.frontend.editor.livepreview

import com.intellij.ide.ui.UISettings
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorCustomElementRenderer
import com.intellij.openapi.editor.Inlay
import com.intellij.openapi.editor.colors.CodeInsightColors
import com.intellij.openapi.editor.colors.EditorFontType
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.openapi.util.Key
import com.intellij.openapi.util.TextRange
import com.intellij.ui.scale.JBUIScale
import com.intellij.util.ui.JBUI
import org.intellij.plugins.markdown.editor.livepreview.MarkdownLivePreviewSpec
import org.intellij.plugins.markdown.editor.livepreview.MarkdownLivePreviewSpec.TableRowKind
import org.intellij.plugins.markdown.highlighting.MarkdownHighlighterColors
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.TestOnly
import java.awt.Color
import java.awt.Font
import java.awt.FontMetrics
import java.awt.Graphics2D
import java.awt.Point
import java.awt.font.FontRenderContext
import java.awt.font.TextAttribute
import java.awt.font.TextLayout
import java.awt.font.TextMeasurer
import java.awt.geom.Rectangle2D
import java.text.AttributedString
import java.text.BreakIterator
import kotlin.math.roundToInt

/**
 * One cell of a pictured table: its source text, and the offset of the text relative to the start of the table lines.
 * The [hidden] ranges of the text are the markers that live preview conceals.
 */
internal data class PictureCell(val text: String, val offset: Int, val hidden: List<IntRange> = emptyList())

internal data class PictureRow(val cells: List<PictureCell>, val header: Boolean)

/**
 * The rows of [table] without the separator row. The cell offsets are relative to [base].
 * As in GFM, the header gives the column count, and a row drops the cells after it.
 * The [conceals] are the sorted document ranges that live preview conceals in the table.
 */
internal fun pictureRows(text: CharSequence, table: MarkdownLivePreviewSpec.Table, base: Int, conceals: List<TextRange>): List<PictureRow> {
  val columnCount = table.rows.firstOrNull { it.kind == TableRowKind.HEADER }?.let { it.borders.size - 1 } ?: Int.MAX_VALUE
  return table.rows.filter { it.kind != TableRowKind.SEPARATOR }.map { row ->
    val cells = row.borders.zipWithNext { left, right ->
      var start = left + 1
      var end = right
      while (start < end && text[start].isWhitespace()) start++
      while (end > start && text[end - 1].isWhitespace()) end--
      val hidden = conceals.filter { it.startOffset >= start && it.endOffset <= end && !it.isEmpty }
        .map { it.startOffset - start until it.endOffset - start }
      PictureCell(text.subSequence(start, end).toString(), start - base, hidden)
    }
    PictureRow(cells.take(columnCount), row.kind == TableRowKind.HEADER)
  }
}

/**
 * The width that a pictured table can take: the visible width of the editor. Zero before the editor has a size.
 * The table renderer reconciles the pictures when this width changes.
 */
internal fun pictureAvailableWidth(editor: Editor): Int {
  val insets = editor.contentComponent.insets
  return (editor.scrollingModel.visibleArea.width - insets.left - insets.right - JBUI.scale(PICTURE_RIGHT_MARGIN)).coerceAtLeast(0)
}

private const val PICTURE_RIGHT_MARGIN = 16

/** Marks the fold that hides the source of a pictured table. */
internal val TABLE_PICTURE_FOLD: Key<Boolean> = Key.create("markdown.live.preview.table.picture.fold")

/**
 * Paints a table in a block inlay, as the HTML preview does. A table wider than the editor wraps the text of each cell in its column.
 * A fold hides the source of the table. The picture has no text, so the table shows its source when a caret comes into it.
 */
@ApiStatus.Internal
class MarkdownLivePreviewTablePicture internal constructor(private val editor: Editor, internal val rows: List<PictureRow>) : EditorCustomElementRenderer {
  /** The height of the table at the current width of the editor. */
  internal fun height(): Int = layout().tableHeight

  /**
   * Tells whether [inlay] has the size of the table at the current width and font of the editor.
   * A paint can lay out the table first, so the layout alone does not tell that the inlay is up to date.
   */
  internal fun fits(inlay: Inlay<*>): Boolean = inlay.widthInPixels == calcWidthInPixels(inlay) && inlay.heightInPixels == calcHeightInPixels(inlay)

  override fun calcWidthInPixels(inlay: Inlay<*>): Int = layout().tableWidth

  override fun calcHeightInPixels(inlay: Inlay<*>): Int = if (isHidden(inlay)) 0 else layout().tableHeight

  /**
   * The inlay shows even under its own fold, so it hides itself under another collapsed fold.
   * For example, a collapsed heading section hides the tables in it.
   */
  private fun isHidden(inlay: Inlay<*>): Boolean {
    val region = editor.foldingModel.getCollapsedRegionAtOffset(inlay.offset + 1) ?: return false
    return region.getUserData(TABLE_PICTURE_FOLD) != true
  }

  override fun paint(inlay: Inlay<*>, g: Graphics2D, targetRegion: Rectangle2D, textAttributes: TextAttributes) {
    if (isHidden(inlay)) return
    val measured = measure()
    val layout = measured.layoutAt(pictureAvailableWidth(editor))
    val graphics = g.create() as Graphics2D
    try {
      UISettings.setupAntialiasing(graphics)
      graphics.translate(targetRegion.x, targetRegion.y)
      val fonts = measured.fonts
      val scheme = editor.colorsScheme
      val codeBackground = scheme.getAttributes(MarkdownHighlighterColors.CODE_SPAN)?.backgroundColor
      val thickness = JBUI.scale(1)
      val textTop = (editor.lineHeight - fonts.plainMetrics.height) / 2 + fonts.plainMetrics.ascent
      // Only the rows in the clip are painted, so a long table costs as much as the part on the screen.
      val clip = graphics.clipBounds
      var y = 0
      for ((rowIndex, row) in rows.withIndex()) {
        val rowHeight = layout.rowHeights[rowIndex]
        if (clip != null && y > clip.maxY) break
        if (clip != null && y + rowHeight < clip.y) {
          y += rowHeight
          continue
        }
        var x = thickness
        for ((column, width) in layout.columnWidths.withIndex()) {
          val lines = layout.cells[rowIndex].getOrNull(column).orEmpty()
          val cell = measured.cells[rowIndex].getOrNull(column)
          val cellTop = y + layout.cellTop(rowIndex, lines.size, editor.lineHeight)
          val textX = x + layout.cellPadding
          for ((lineIndex, line) in lines.withIndex()) {
            val lineTop = cellTop + lineIndex * editor.lineHeight
            val text = line.text(cell!!.measurer)
            if (codeBackground != null) {
              graphics.color = codeBackground
              for (code in cell.code) {
                val start = maxOf(code.first, line.start)
                val end = minOf(code.last + 1, line.end)
                if (start >= end) continue
                val bounds = text.getLogicalHighlightShape(start - line.start, end - line.start).bounds
                graphics.fillRect(textX + bounds.x, lineTop, bounds.width, editor.lineHeight)
              }
            }
            graphics.color = scheme.defaultForeground
            text.draw(graphics, textX.toFloat(), (lineTop + textTop).toFloat())
          }
          x += width + thickness
        }
        y += rowHeight
      }
      graphics.color = scheme.getColor(CodeInsightColors.METHOD_SEPARATORS_COLOR) ?: scheme.defaultForeground
      var lineY = 0
      for (height in layout.rowHeights) {
        graphics.fillRect(0, lineY, layout.tableWidth, thickness)
        lineY += height
      }
      graphics.fillRect(0, lineY, layout.tableWidth, thickness)
      var lineX = 0
      graphics.fillRect(lineX, 0, thickness, layout.tableHeight)
      for (width in layout.columnWidths) {
        lineX += width + thickness
        graphics.fillRect(lineX, 0, thickness, layout.tableHeight)
      }
    }
    finally {
      graphics.dispose()
    }
  }

  /** The source offsets of the cell and the link, relative to the start of the table lines. */
  internal class Hit(val offset: Int, val linkOffset: Int? = null)

  internal fun hitAt(point: Point): Hit? {
    val measured = measure()
    val layout = measured.layoutAt(pictureAvailableWidth(editor))
    var y = 0
    val rowIndex = layout.rowHeights.indexOfFirst { y += it; point.y < y }.takeIf { it >= 0 } ?: return null
    var x = 0
    val column = layout.columnWidths.indexOfFirst { x += it + JBUI.scale(1); point.x < x }.takeIf { it >= 0 } ?: return null
    val cell = rows[rowIndex].cells.getOrNull(column) ?: return null
    val cellText = measured.cells[rowIndex][column]
    val plain = Hit(cell.offset)
    if (cellText.styled.links.isEmpty()) return plain
    val lines = layout.cells[rowIndex][column]
    val top = y - layout.rowHeights[rowIndex] + layout.cellTop(rowIndex, lines.size, editor.lineHeight)
    if (point.y < top) return plain
    val line = lines.getOrNull((point.y - top) / editor.lineHeight) ?: return plain
    val textX = x - layout.columnWidths[column] + layout.cellPadding
    val dx = (point.x - textX).toFloat()
    val text = line.text(cellText.measurer)
    if (dx < 0 || dx >= text.advance) return plain
    val index = line.start + text.hitTestChar(dx, 0f).charIndex
    if (cellText.styled.styles[index] and StyledText.LINK == 0) return plain
    val link = cellText.styled.links.lastOrNull { it.start <= index } ?: return plain
    return Hit(cell.offset, cell.offset + link.sourceOffset)
  }

  /** The texts of the lines of each cell at the current width, by rows and columns. */
  @TestOnly
  fun cellLines(): List<List<List<String>>> {
    val measured = measure()
    return measured.layoutAt(pictureAvailableWidth(editor)).cells.mapIndexed { row, cells ->
      cells.mapIndexed { column, lines -> lines.map { measured.cells[row][column].text.substring(it.start, it.end) } }
    }
  }

  /** The text layouts of the lines of each cell at the current width, by rows and columns. */
  @TestOnly
  fun cellLineLayouts(): List<List<List<TextLayout>>> {
    val measured = measure()
    return measured.layoutAt(pictureAvailableWidth(editor)).cells.mapIndexed { row, cells ->
      cells.mapIndexed { column, lines -> lines.map { it.text(measured.cells[row][column].measurer) } }
    }
  }

  /** The styled text of each cell, by rows and columns. */
  @TestOnly
  fun cellTexts(): List<List<StyledText>> = measure().cells.map { row -> row.map { it.styled } }

  private fun layout(): PictureLayout = measure().layoutAt(pictureAvailableWidth(editor))

  private var measured: Measured? = null

  /** Refreshes the cached text layouts when the editor appearance changes. */
  private fun measure(): Measured {
    val font = editor.colorsScheme.getFont(EditorFontType.PLAIN)
    val bold = editor.colorsScheme.getFont(EditorFontType.BOLD)
    val linkColor = editor.colorsScheme.getAttributes(MarkdownHighlighterColors.LINK_TEXT)?.foregroundColor ?: editor.colorsScheme.defaultForeground
    val scale = JBUIScale.scale(1f)
    measured?.takeIf {
      it.font == font && it.fonts.bold == bold && it.linkColor == linkColor && it.scale == scale && it.lineHeight == editor.lineHeight
    }?.let { return it }
    return Measured(fonts(), font, linkColor, scale, editor.lineHeight).also { measured = it }
  }

  private fun fonts(): PictureFonts {
    val scheme = editor.colorsScheme
    val plain = listOf(EditorFontType.PLAIN, EditorFontType.BOLD, EditorFontType.ITALIC, EditorFontType.BOLD_ITALIC).map(scheme::getFont)
    val code = Font(LIVE_PREVIEW_CODE_FONT_FAMILY, Font.PLAIN, 1).deriveFont(plain[Font.PLAIN].size2D)
    return PictureFonts(
      plain = plain,
      code = listOf(Font.PLAIN, Font.BOLD, Font.ITALIC, Font.BOLD or Font.ITALIC).map { code.deriveFont(it) },
      metricsOf = editor.contentComponent::getFontMetrics,
    )
  }

  /** The text of every cell, and the narrowest and the natural widths of each column. */
  private inner class Measured(val fonts: PictureFonts, val font: Font, val linkColor: Color, val scale: Float, val lineHeight: Int) {
    val cellPadding = JBUI.scale(8)
    private val lineBreaks = BreakIterator.getLineInstance()
    private val graphemes = BreakIterator.getCharacterInstance()
    val cells: List<List<CellText>> = rows.map { row -> row.cells.map { CellText(styledText(it.text, it.hidden), row.header) } }
    private val columnCount = rows.maxOf { it.cells.size }
    val minWidths = IntArray(columnCount)
    val maxWidths = IntArray(columnCount)

    init {
      for (row in cells) {
        for ((column, cell) in row.withIndex()) {
          minWidths[column] = maxOf(minWidths[column], cell.longestPiece + 2 * cellPadding)
          maxWidths[column] = maxOf(maxWidths[column], cell.naturalWidth + 2 * cellPadding)
        }
      }
    }

    private var layout: PictureLayout? = null

    fun layoutAt(width: Int): PictureLayout = layout?.takeIf { it.width == width } ?: layout(width).also { layout = it }

    /**
     * Gives each column its natural width when the table fits. Otherwise each column keeps its longest piece,
     * and the rest of the [width] goes to the columns in proportion to the text that they wrap.
     * When the longest pieces do not fit together, a column keeps at most an equal part of the [width], and its long pieces break.
     */
    private fun layout(width: Int): PictureLayout {
      val thickness = JBUI.scale(1)
      // An editor narrower than the borders gives the columns no width, and their pieces break between graphemes.
      val content = (width - (columnCount + 1) * thickness).coerceAtLeast(0)
      val equalPart = content / columnCount
      val minWidths = if (minWidths.sum() > content) IntArray(columnCount) { minOf(minWidths[it], equalPart) } else minWidths
      val minSum = minWidths.sum()
      val maxSum = maxWidths.sum()
      val columnWidths = when {
        maxSum <= content -> maxWidths.toList()
        minSum >= content || maxSum == minSum -> minWidths.toList()
        else -> {
          val ratio = (content - minSum).toDouble() / (maxSum - minSum)
          minWidths.indices.map { minWidths[it] + ((maxWidths[it] - minWidths[it]) * ratio).toInt() }
        }
      }
      val lines = cells.map { row ->
        row.mapIndexed { column, cell -> cell.lines(columnWidths[column] - 2 * cellPadding) }
      }
      val padding = (editor.lineHeight * PICTURE_ROW_PADDING_RATIO).roundToInt()
      val rowHeights = lines.map { row -> (row.maxOfOrNull { it.size } ?: 0).coerceAtLeast(1) * editor.lineHeight + 2 * padding + thickness }
      return PictureLayout(
        width = width,
        columnWidths = columnWidths,
        cells = lines,
        rowHeights = rowHeights,
        tableWidth = columnWidths.sum() + (columnCount + 1) * thickness,
        tableHeight = rowHeights.sum() + thickness,
        cellPadding = cellPadding,
      )
    }

    /**
     * The text of one cell. A line breaks where the Unicode line break rules allow it.
     * A piece between two such breaks breaks between graphemes only when it is wider than its column.
     * The font metrics measure the text, and the JDK text layout paints the lines in the visual order.
     */
    inner class CellText(val styled: StyledText, private val header: Boolean) {
      val text: String = styled.text
      private val chars = text.toCharArray()
      /** The ranges of the inline code, which paints on the code background. */
      val code: List<IntRange> = styled.runs(StyledText.CODE)
      /** Lays out the lines for the paint. Only a painted cell creates it. */
      val measurer: TextMeasurer by lazy(LazyThreadSafetyMode.NONE) {
        TextMeasurer(styled.attributed(fonts, header, linkColor).iterator, fonts.renderContext)
      }
      /** The offsets where a line can break, from 0 to the text length. */
      private val breaks: IntArray = if (text.isEmpty()) intArrayOf(0) else {
        lineBreaks.setText(text)
        generateSequence(lineBreaks.first()) { lineBreaks.next().takeIf { it != BreakIterator.DONE } }.toList().toIntArray()
      }
      /** The width of each piece with the spaces after it, and without them. */
      private val fullWidths = IntArray(breaks.size - 1) { advance(breaks[it], breaks[it + 1]) }
      private val pieceWidths = IntArray(breaks.size - 1) { advance(breaks[it], pieceEnd(it)) }
      val naturalWidth: Int = fullWidths.sum()
      val longestPiece: Int = pieceWidths.maxOrNull() ?: 0

      /** The lines of the cell in a column with [width] for the text. */
      fun lines(width: Int): List<CellLine> {
        if (text.isEmpty()) return emptyList()
        if (naturalWidth <= width) return listOf(CellLine(0, text.length))
        val lines = ArrayList<CellLine>()
        var piece = 0
        var start = 0
        while (piece < breaks.size - 1) {
          // A line can start inside the piece after a break between graphemes.
          val firstFull = if (start == breaks[piece]) fullWidths[piece] else advance(start, breaks[piece + 1])
          val firstWidth = if (start == breaks[piece]) pieceWidths[piece] else advance(start, pieceEnd(piece))
          if (firstWidth > width) {
            val end = graphemeEnd(start, pieceEnd(piece), width)
            lines += CellLine(start, end)
            start = end
            if (end == pieceEnd(piece)) start = breaks[++piece]
            continue
          }
          var last = piece
          var lineWidth = firstFull
          while (last + 1 < breaks.size - 1 && lineWidth + pieceWidths[last + 1] <= width) {
            last++
            lineWidth += fullWidths[last]
          }
          lines += CellLine(start, pieceEnd(last))
          piece = last + 1
          start = breaks[piece]
        }
        return lines
      }

      /** The end of the piece that starts at the break with [index], without the spaces after it. */
      private fun pieceEnd(index: Int): Int {
        var end = breaks[index + 1]
        while (end > breaks[index] && text[end - 1].isWhitespace()) end--
        return end
      }

      /** The end of the graphemes after [start] that fit into [width]. At least one grapheme goes into the line. */
      private fun graphemeEnd(start: Int, limit: Int, width: Int): Int {
        graphemes.setText(text)
        var end = graphemes.following(start)
        while (true) {
          val next = graphemes.following(end)
          if (next == BreakIterator.DONE || next > limit || advance(start, next) > width) break
          end = next
        }
        return minOf(end, limit)
      }

      /** The width of the text from [start] to [end], measured by the style runs. */
      private fun advance(start: Int, end: Int): Int {
        var width = 0
        var index = start
        while (index < end) {
          var runEnd = index + 1
          while (runEnd < end && styled.styles[runEnd] == styled.styles[index]) runEnd++
          width += fonts.metrics(styled.styles[index], header).charsWidth(chars, index, runEnd - index)
          index = runEnd
        }
        return width
      }
    }
  }
}

private const val PICTURE_ROW_PADDING_RATIO = 0.25

/** The fonts of the picture, by the [Font.getStyle] value, and their metrics. */
private class PictureFonts(private val plain: List<Font>, private val code: List<Font>, private val metricsOf: (Font) -> FontMetrics) {
  val bold: Font get() = plain[Font.BOLD]
  val plainMetrics: FontMetrics = metricsOf(plain[Font.PLAIN])
  val renderContext: FontRenderContext get() = plainMetrics.fontRenderContext
  private val metrics = HashMap<Font, FontMetrics>()

  /** The font of the text with [style]. A cell of the header row of the table is bold. */
  fun font(style: Int, header: Boolean): Font {
    val index = (if (header || style and StyledText.BOLD != 0) Font.BOLD else Font.PLAIN) or (if (style and StyledText.ITALIC != 0) Font.ITALIC else Font.PLAIN)
    return if (style and StyledText.CODE != 0) code[index] else plain[index]
  }

  fun metrics(style: Int, header: Boolean): FontMetrics = font(style, header).let { font -> metrics.getOrPut(font) { metricsOf(font) } }
}

private class PictureLayout(
  val width: Int,
  val columnWidths: List<Int>,
  val cells: List<List<List<CellLine>>>,
  val rowHeights: List<Int>,
  val tableWidth: Int,
  val tableHeight: Int,
  val cellPadding: Int,
) {
  fun cellTop(row: Int, lineCount: Int, lineHeight: Int): Int {
    val border = JBUI.scale(1)
    return border + (rowHeights[row] - border - lineCount * lineHeight) / 2
  }
}

/** One line of a cell: the range of the cell text. The paint lays out the text of the line on the first use. */
private class CellLine(val start: Int, val end: Int) {
  private var text: TextLayout? = null

  fun text(measurer: TextMeasurer): TextLayout = text ?: measurer.getLayout(start, end).also { text = it }
}

/** The start of a link in the visible text and in the cell source. */
internal class PictureLink(val start: Int, val sourceOffset: Int)

/** The text of a cell as the preview shows it. Each character has a set of [styles]. */
@ApiStatus.Internal
class StyledText internal constructor(val text: String, internal val styles: IntArray, internal val links: List<PictureLink>) {
  companion object {
    const val CODE: Int = 1
    const val BOLD: Int = 2
    const val ITALIC: Int = 4
    const val STRIKETHROUGH: Int = 8
    const val LINK: Int = 16
  }

  /** The ranges of the characters with [style]. */
  fun runs(style: Int): List<IntRange> {
    val runs = ArrayList<IntRange>()
    var start = -1
    for (index in 0..text.length) {
      val styled = index < text.length && styles[index] and style != 0
      if (styled && start < 0) start = index
      if (!styled && start >= 0) {
        runs += start until index
        start = -1
      }
    }
    return runs
  }
}

/** The styled text uses a left-to-right base direction, as in the preview. */
private fun StyledText.attributed(fonts: PictureFonts, header: Boolean, linkColor: Color): AttributedString {
  val result = AttributedString(text)
  result.addAttribute(TextAttribute.RUN_DIRECTION, TextAttribute.RUN_DIRECTION_LTR)
  var start = 0
  while (start < text.length) {
    var end = start + 1
    while (end < text.length && styles[end] == styles[start]) end++
    result.addAttribute(TextAttribute.FONT, fonts.font(styles[start], header), start, end)
    if (styles[start] and StyledText.LINK != 0) {
      result.addAttribute(TextAttribute.FOREGROUND, linkColor, start, end)
      result.addAttribute(TextAttribute.UNDERLINE, TextAttribute.UNDERLINE_ON, start, end)
    }
    if (styles[start] and StyledText.STRIKETHROUGH != 0) result.addAttribute(TextAttribute.STRIKETHROUGH, TextAttribute.STRIKETHROUGH_ON, start, end)
    start = end
  }
  return result
}

/**
 * The text of a cell without its [hidden] ranges, as live preview conceals them. A hidden marker run opens or closes a style.
 * Outside code spans the escapes go away, and an image shows only its text, as in the preview.
 * A run of spaces shows as one space, as in the preview.
 */
private fun styledText(text: String, hidden: List<IntRange>): StyledText {
  val result = StringBuilder()
  val styles = IntArray(text.length)
  var style = 0
  fun append(char: Char) {
    val shown = if (char == '\t') ' ' else char
    if (shown == ' ' && (result.isEmpty() || result.last() == ' ')) return
    styles[result.length] = style
    result.append(shown)
  }
  val hiddenByStart = hidden.associateBy { it.first }
  val links = ArrayList<PictureLink>()
  /** The ends of the `](url)` tails of the images, by their start. */
  val imageTails = HashMap<Int, Int>()
  var index = 0
  while (index < text.length) {
    val char = text[index]
    val range = hiddenByStart[index]
    val tail = imageTails[index]
    val code = style and StyledText.CODE != 0
    when {
      range != null -> {
        val marker = markerStyle(text, range)
        style = style xor marker
        if (marker == StyledText.LINK && style and StyledText.LINK != 0) links.add(PictureLink(result.length, index))
        index = range.last
      }
      tail != null && !code -> index = tail - 1
      char == '\\' && !code && index + 1 < text.length && text[index + 1] in ESCAPED -> append(text[++index])
      !code && char == '!' && text.getOrNull(index + 1) == '[' && linkTail(text, index + 1) != null -> {
        linkTail(text, index + 1)?.let { imageTails[it.first] = it.last + 1 }
        index++
      }
      else -> append(char)
    }
    index++
  }
  val length = if (result.endsWith(' ')) result.length - 1 else result.length
  return StyledText(result.substring(0, length), styles.copyOf(length), links)
}

/** The style that a hidden marker opens or closes. The closing bracket can include the link destination. */
private fun markerStyle(text: String, range: IntRange): Int {
  val marker = text[range.first]
  if (marker == '[' || marker == ']' || marker == '<' || marker == '>') return StyledText.LINK
  if (range.any { text[it] != marker }) return 0
  return when (marker) {
    '`' -> StyledText.CODE
    '*', '_' -> when (range.last - range.first) {
      0 -> StyledText.ITALIC
      1 -> StyledText.BOLD
      else -> StyledText.BOLD or StyledText.ITALIC
    }
    '~' -> StyledText.STRIKETHROUGH
    else -> 0
  }
}

private const val ESCAPED = "|`*_~[]\\"

/** The range of the `](url)` tail of the image text that opens with the `[` at [open], or null when the first `]` after it opens no `(url)`. */
private fun linkTail(text: String, open: Int): IntRange? {
  val close = text.indexOf(']', open + 1).takeIf { it > 0 && text.getOrNull(it + 1) == '(' } ?: return null
  val end = text.indexOf(')', close + 2).takeIf { it > 0 } ?: return null
  return close..end
}
