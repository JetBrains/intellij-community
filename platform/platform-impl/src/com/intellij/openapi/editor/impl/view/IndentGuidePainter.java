// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl.view;

import com.intellij.formatting.visualLayer.VirtualFormattingInlaysInfo;
import com.intellij.openapi.editor.FoldRegion;
import com.intellij.openapi.editor.Inlay;
import com.intellij.openapi.editor.InlayModel;
import com.intellij.openapi.editor.VisualPosition;
import com.intellij.openapi.editor.colors.EditorColors;
import com.intellij.openapi.editor.colors.EditorColorsScheme;
import com.intellij.openapi.editor.ex.DocumentText;
import com.intellij.openapi.editor.ex.RangeHighlighterEx;
import com.intellij.openapi.editor.ex.util.EditorUtil;
import com.intellij.openapi.editor.impl.EditorImpl;
import com.intellij.openapi.editor.impl.FoldingModelInternal;
import com.intellij.openapi.editor.markup.DefaultLineMarkerRenderer;
import com.intellij.openapi.util.registry.Registry;
import com.intellij.ui.ExperimentalUI;
import com.intellij.ui.paint.LinePainter2D;
import com.intellij.ui.paint.PaintUtil;
import com.intellij.ui.scale.ScaleContext;
import com.intellij.util.Processor;
import com.intellij.util.text.CharArrayUtil;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntList;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.VisibleForTesting;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.Stroke;
import java.awt.geom.Rectangle2D;
import java.util.ArrayList;
import java.util.List;

/**
 * Paints the indent guides of one paint of an editor.
 * <p>
 * A guide shows the indent of a block. Its range starts on the opening line of the block or on a blank line below it.
 * The range ends at the start of the end line or at the document end. The guide covers the visual lines between the
 * opening line and the end line, in the column of the first character of the opening line.
 * <p>
 * A painter reads the values that all guides share when it is made. Make one painter for each paint, and do not keep it.
 */
@ApiStatus.Internal
public final class IndentGuidePainter {
  private static final Stroke ZOMBIE_STROKE = new BasicStroke(
    1f,
    BasicStroke.CAP_BUTT,
    BasicStroke.JOIN_BEVEL,
    0f,
    new float[]{10f, 10f},
    0f
  );

  private final EditorImpl editor;
  private final EditorView view;
  private final EditorViewSnapshot viewSnapshot;
  private final DocumentText document;
  private final CharSequence chars;
  private final FoldingModelInternal foldingModel;
  private final boolean joinedLines; // a collapsed fold region joins lines
  private final boolean collapsedFolds; // the editor has a collapsed fold region
  private final InlayModel inlayModel;
  private final VisualLineRows visualLineRows;
  private final Rectangle clip;
  private final CaretGuideRule caretGuideRule;
  private final int shift; // the x of a guide line from the x of its column
  private final @Nullable Color guideColor;
  private final @Nullable Color caretGuideColor;
  private final @Nullable Color matchedBracesColor;
  private final boolean lineMarkerColors; // a guide takes the color of a line marker on its opening line
  private final boolean stickyPainting;
  private final boolean zombieDebug;
  private final VirtualFormattingInlaysInfo virtualFormatting;
  private final boolean virtualFormattingEnabled;
  private final LineMarkerFinder lineMarkerFinder = new LineMarkerFinder();
  private final ClipLineMarkers clipLineMarkers = new ClipLineMarkers();
  private int guideCount; // the guides that this painter painted, the current one too
  private int documentEndVisualLine = -1; // read at the first guide that needs it
  private int clipFirstVisualLine; // -1 until the painter reads the clip lines
  private int clipLastVisualLine;
  private int clipEndOffset = -1; // the start of the visual line below the clip or Integer.MAX_VALUE, -1 until read
  private @Nullable ScaleContext scaleContext; // made at the first line

  /**
   * Makes a painter for one paint. {@code clipFirstVisualLine} and {@code clipLastVisualLine} are the first and the last
   * visual line of the clip, or -1 when the caller has not read them.
   */
  IndentGuidePainter(
    EditorView view,
    EditorViewSnapshot viewSnapshot,
    DocumentText document,
    EditorColorsScheme scheme,
    Rectangle clip,
    int clipFirstVisualLine,
    int clipLastVisualLine,
    CaretGuideRule caretGuideRule
  ) {
    this.editor = view.getEditor();
    this.view = view;
    this.viewSnapshot = viewSnapshot;
    this.document = document;
    this.chars = document.luckyChars();
    this.foldingModel = view.getFoldingModel();
    this.joinedLines = foldingModel.getTotalNumberOfFoldedLines() > 0;
    FoldRegion[] topLevelFolds = foldingModel.fetchTopLevel();
    this.collapsedFolds = topLevelFolds != null && topLevelFolds.length > 0;
    this.inlayModel = view.getInlayModel();
    this.visualLineRows = new VisualLineRows(document, view, view.getSoftWrapModel().getRegisteredSoftWraps());
    this.clip = clip;
    this.clipFirstVisualLine = clipFirstVisualLine;
    this.clipLastVisualLine = clipLastVisualLine;
    this.caretGuideRule = caretGuideRule;
    this.shift = EditorPainter.getIndentGuideShift(viewSnapshot.metrics().editorFontSize());
    this.guideColor = scheme.getColor(EditorColors.INDENT_GUIDE_COLOR);
    this.caretGuideColor = scheme.getColor(EditorColors.SELECTED_INDENT_GUIDE_COLOR);
    this.lineMarkerColors = ExperimentalUI.isNewUI();
    this.matchedBracesColor = lineMarkerColors ? scheme.getColor(EditorColors.MATCHED_BRACES_INDENT_GUIDE_COLOR) : null;
    this.stickyPainting = editor.isStickyLinePainting();
    this.zombieDebug = Registry.is("cache.markup.debug", false);
    this.virtualFormatting = VirtualFormattingInlaysInfo.getInstance();
    this.virtualFormattingEnabled = virtualFormatting.isVirtualFormattingEnabled(editor);
  }

  /**
   * Makes a painter for one call of a highlighter renderer. A paint of the editor makes its own painter.
   */
  public static IndentGuidePainter create(EditorImpl editor, Graphics2D g, CaretGuideRule caretGuideRule) {
    EditorView view = editor.getView();
    Rectangle clip = g.getClipBounds();
    if (clip == null) {
      clip = new Rectangle(0, 0, Integer.MAX_VALUE, Integer.MAX_VALUE);
    }
    DocumentText document = view.getDocument().getDocumentText();
    EditorColorsScheme scheme = editor.getColorsScheme();
    return new IndentGuidePainter(view, view.getSnapshot(), document, scheme, clip, -1, -1, caretGuideRule);
  }

  /**
   * Returns the caret guide rule of the platform. A guide is the caret guide when the caret is in its column and in its
   * range, and the indents model has a caret guide.
   */
  public static CaretGuideRule caretGuideRule(EditorImpl editor) {
    return new CaretGuide(editor);
  }

  /**
   * Paints the guide of the range from {@code startOffset} to {@code endOffset}. A zombie guide comes from the cache of the
   * editor. With the registry key {@code cache.markup.debug}, its line is dashed.
   */
  public void paint(Graphics2D g, int startOffset, int endOffset, boolean zombie) {
    if (startOffset >= document.length()) {
      return;
    }
    guideCount++;
    int openingLine = document.lineNumber(startOffset);
    int indentOffset = indentOffset(openingLine);
    while (openingLine > 0 && isBlank(indentOffset)) {
      openingLine--;
      indentOffset = indentOffset(openingLine);
    }
    int indentVisualLine = view.offsetToVisualLine(indentOffset, openingLine, false);
    int minY = lineBottomY(indentVisualLine);
    int clipBottom = clip.y + clip.height;
    if (minY >= clipBottom) {
      return;
    }
    int maxY = endOffset >= clipEndOffset() ? clipBottom : visibleEndY(view.offsetToVisualLine(endOffset, false));
    if (maxY <= minY) {
      return;
    }
    if (joinedLines && isHiddenByFold(openingLine, indentOffset, endOffset)) {
      return;
    }
    VisualPoint guideStart = guideStart(openingLine, indentOffset, indentVisualLine);
    paintLine(g, guideStart, indentOffset, indentVisualLine, endOffset, minY, maxY, zombie);
  }

  /**
   * Paints a part of a guide, from {@code guideStart} down to the visual line {@code endVisualLine}.
   * {@code indentOffset} is the first character of the opening line, and {@code endOffset} is the end of the guide range.
   * The caller gives the start, so it can paint a guide in parts that skip the text.
   */
  public void paintPart(Graphics2D g, VisualPosition guideStart, int endVisualLine, int indentOffset, int endOffset) {
    guideCount++;
    int minY = lineBottomY(guideStart.line);
    int maxY = visibleEndY(endVisualLine);
    if (maxY <= minY) {
      return;
    }
    int openingLine = document.lineNumber(indentOffset);
    if (joinedLines && isHiddenByFold(openingLine, indentOffset, endOffset)) {
      return;
    }
    int indentVisualLine = view.offsetToVisualLine(indentOffset, openingLine, false);
    VisualPoint guideStartPoint = new VisualPoint(guideStart, (float)view.visualPositionToXY(guideStart).getX());
    paintLine(g, guideStartPoint, indentOffset, indentVisualLine, endOffset, minY, maxY, false);
  }

  /**
   * Paints the pixels of {@link LinePainter2D#paint(Graphics2D, double, double, double, double)} for a vertical line from
   * {@code y1} to {@code y2}. The line stays within the stroke width and one more pixel on either side of {@code x}.
   */
  @VisibleForTesting
  static void drawLine(Graphics2D g, int x, int y1, int y2, ScaleContext scaleContext) {
    if (!(g.getStroke() instanceof BasicStroke stroke) ||
        stroke.getLineWidth() < 1 ||
        g.getRenderingHint(RenderingHints.KEY_ANTIALIASING) == RenderingHints.VALUE_ANTIALIAS_ON) {
      LinePainter2D.paint(g, x, y1, x, y2);
      return;
    }
    double strokeWidth = stroke.getLineWidth();
    double endY = y1 == y2 ? y2 + strokeWidth - 1 : y2;
    double alignedX = PaintUtil.alignToInt(x, scaleContext);
    double minY = PaintUtil.alignToInt(Math.min(y1, endY), scaleContext);
    double maxY = Math.max(y1, endY);
    double width = PaintUtil.alignToInt(strokeWidth, scaleContext);
    g.fill(new Rectangle2D.Double(alignedX, minY, width, maxY + 1 - minY));
  }

  /**
   * Paints the line of a guide from {@code minY} to {@code maxY}, both inside the clip.
   * A guide that is not the caret guide skips the rows of the soft wraps with an indent left of the guide column. So it does
   * not cross the wrapped text.
   */
  private void paintLine(
    Graphics2D g,
    VisualPoint guideStart,
    int indentOffset,
    int indentVisualLine,
    int endOffset,
    int minY,
    int maxY,
    boolean zombie
  ) {
    int guideColumn = guideStart.position().column;
    if (guideColumn < 0 || guideColumn == 0 && !virtualFormattingEnabled) {
      return;
    }
    int columnX = (int)guideStart.x() + virtualFormattingShift(indentOffset);
    int x = Math.max(0, columnX + shift);
    if (isLineOutsideClip(g, x)) {
      return;
    }
    boolean caretGuide = caretGuideRule.isCaretGuide(indentOffset, endOffset, guideColumn);
    Color color = guideColor(indentOffset, indentVisualLine, caretGuide);
    if (color == null) {
      return;
    }
    g.setColor(color);
    if (caretGuide || !visualLineRows.hasSoftWraps()) {
      drawLine(g, x, minY, maxY - 1, zombie);
    } else {
      drawLineAroundSoftWraps(g, x, guideColumn, guideStart.position().line, minY, maxY, zombie);
    }
  }

  private void drawLineAroundSoftWraps(
    Graphics2D g,
    int x,
    int guideColumn,
    int guideStartLine,
    int minY,
    int maxY,
    boolean zombie
  ) {
    int segmentY = minY;
    int visualLine = guideStartLine + 1;
    if (minY < clip.y) {
      segmentY = clip.y;
      readClipLines();
      visualLine = clipFirstVisualLine;
    }
    for (; ; visualLine++) {
      int rowY = visualLineRows.y(visualLine);
      if (rowY >= maxY) {
        break;
      }
      int rowBottomY = visualLineRows.bottomY(visualLine);
      if (rowBottomY > segmentY) {
        int softWrapIndent = visualLineRows.softWrapIndent(visualLine);
        if (softWrapIndent >= 0 && softWrapIndent < guideColumn) {
          if (segmentY < rowY) {
            drawLine(g, x, segmentY, rowY - 1, zombie);
          }
          segmentY = rowBottomY;
        }
      }
    }
    if (segmentY < maxY) {
      drawLine(g, x, segmentY, maxY - 1, zombie);
    }
  }

  private void drawLine(Graphics2D g, int x, int y1, int y2, boolean zombie) {
    if (zombie && zombieDebug) {
      Stroke stroke = g.getStroke();
      g.setStroke(ZOMBIE_STROKE);
      g.drawLine(x, y1, x, y2);
      g.setStroke(stroke);
      return;
    }
    if (scaleContext == null) {
      scaleContext = ScaleContext.create(g);
    }
    drawLine(g, x, y1, y2, scaleContext);
  }

  /**
   * Returns the top of the whole visual line, as {@link EditorView#visualLineToYRange} gives it.
   */
  private int lineTopY(int visualLine) {
    if (isRowLine(visualLine)) {
      return visualLineRows.y(visualLine);
    }
    return view.visualLineToYRange(visualLine)[0];
  }

  /**
   * Returns the bottom of the whole visual line, as {@link EditorView#visualLineToYRange} gives it.
   */
  private int lineBottomY(int visualLine) {
    if (isRowLine(visualLine)) {
      return visualLineRows.bottomY(visualLine);
    }
    return view.visualLineToYRange(visualLine)[1];
  }

  /**
   * Tells whether the y range of a visual line comes from the visual line rows. From the second guide on, the rows hold
   * the clip lines of an editor with soft wraps.
   */
  private boolean isRowLine(int visualLine) {
    return guideCount > 1 && visualLineRows.hasSoftWraps() && isClipLine(visualLine);
  }

  /**
   * Returns the offset of the first character of {@code line} that is not a space or a tab.
   */
  private int indentOffset(int line) {
    return CharArrayUtil.shiftForward(chars, document.lineStartOffset(line), document.lineEndOffset(line), " \t");
  }

  /**
   * Tells whether the indent offset of a line is at its line feed, so the line has no text.
   */
  private boolean isBlank(int indentOffset) {
    return indentOffset < chars.length() && chars.charAt(indentOffset) == '\n';
  }

  /**
   * Returns the bottom of a guide that ends on the visual line {@code endVisualLine}, cut at the bottom of the clip. A guide
   * to the document end also covers the last line. Returns {@link Integer#MIN_VALUE} when the guide ends above the clip.
   */
  private int visibleEndY(int endVisualLine) {
    int endY = endVisualLine == documentEndVisualLine()
               ? lineBottomY(endVisualLine)
               : lineTopY(endVisualLine);
    if (endY <= clip.y) {
      return Integer.MIN_VALUE;
    }
    return Math.min(endY, clip.y + clip.height);
  }

  private int documentEndVisualLine() {
    if (documentEndVisualLine < 0) {
      documentEndVisualLine = view.offsetToVisualLine(document.length(), false);
    }
    return documentEndVisualLine;
  }

  /**
   * Returns the start offset of the visual line below the clip, or {@link Integer#MAX_VALUE} when no visual line is there.
   * A guide that ends at or after this offset goes on below the clip.
   */
  private int clipEndOffset() {
    if (clipEndOffset < 0) {
      readClipLines();
      if (clipLastVisualLine + 1 < view.getVisibleLineCount()) {
        clipEndOffset = view.visualLineToOffset(clipLastVisualLine + 1);
      } else {
        clipEndOffset = Integer.MAX_VALUE;
      }
    }
    return clipEndOffset;
  }

  /**
   * Tells whether {@code visualLine} is a visual line of the clip.
   */
  private boolean isClipLine(int visualLine) {
    readClipLines();
    return visualLine >= clipFirstVisualLine && visualLine <= clipLastVisualLine;
  }

  private void readClipLines() {
    if (clipFirstVisualLine < 0) {
      clipFirstVisualLine = view.yToVisualLine(clip.y);
      clipLastVisualLine = view.yToVisualLine(clip.y + clip.height - 1);
    }
  }

  /**
   * Tells whether a collapsed fold region hides a guide. A fold hides it when it hides the indent of the opening line and
   * goes on to a later line. One fold that covers the end of the opening line and the start of the end line also hides it.
   */
  private boolean isHiddenByFold(int openingLine, int indentOffset, int endOffset) {
    FoldRegion indentFold = foldingModel.getCollapsedRegionAtOffset(indentOffset);
    if (indentFold != null && document.lineNumber(indentFold.getEndOffset()) > openingLine) {
      return true;
    }
    int endLineStart = document.lineStartOffset(document.lineNumber(endOffset));
    FoldRegion endLineFold = foldingModel.getCollapsedRegionAtOffset(endLineStart);
    return endLineFold != null && endLineFold == foldingModel.getCollapsedRegionAtOffset(document.lineEndOffset(openingLine));
  }

  /**
   * Returns the guide column on the opening line and its x. When a collapsed fold region covers a part of the opening line
   * before its first character, or joins the line to an earlier visual line, the column is the indent of the opening line.
   */
  private VisualPoint guideStart(int openingLine, int indentOffset, int indentVisualLine) {
    if (!collapsedFolds || !isIndentFolded(document.lineStartOffset(openingLine), indentOffset)) {
      return view.offsetToVisualPoint(indentOffset);
    }
    VisualPosition position = new VisualPosition(indentVisualLine, viewSnapshot.offsetToLogicalPosition(indentOffset).column);
    return new VisualPoint(position, (float)view.visualPositionToXY(position).getX());
  }

  /**
   * Tells whether a collapsed fold region covers an offset before {@code indentOffset} that is at or after
   * {@code lineStart}, or the line separator before {@code lineStart}.
   */
  private boolean isIndentFolded(int lineStart, int indentOffset) {
    if (indentOffset == 0) {
      return false;
    }
    if (foldingModel.getCollapsedRegionAtOffset(indentOffset - 1) != null) {
      return true;
    }
    int index = foldingModel.getLastCollapsedRegionBefore(indentOffset - 1);
    FoldRegion[] topLevelFolds = foldingModel.fetchTopLevel();
    return index >= 0 && topLevelFolds != null && topLevelFolds[index].getEndOffset() >= lineStart;
  }

  /**
   * Returns the width of the inline inlays of the virtual formatting at the indent offset. The visual position of the
   * offset is before them, and the guide goes after them.
   */
  private int virtualFormattingShift(int indentOffset) {
    if (virtualFormattingEnabled || !inlayModel.hasInlineElementsInRange(indentOffset, indentOffset)) {
      return 0;
    }
    int width = 0;
    for (Inlay<?> inlay : virtualFormatting.getVisualFormattingInlineInlays(editor, indentOffset, indentOffset)) {
      width += inlay.getRenderer().calcWidthInPixels(inlay);
    }
    return width;
  }

  /**
   * Tells whether the line of a guide at {@code x} paints no pixel of the clip. The line of {@link #drawLine} stays within
   * its stroke width and one more pixel on either side of {@code x}.
   */
  private boolean isLineOutsideClip(Graphics2D g, int x) {
    if (!(g.getStroke() instanceof BasicStroke stroke)) {
      return false;
    }
    int reach = (int)Math.ceil(stroke.getLineWidth()) + 1;
    return x + reach <= clip.x || x - reach >= clip.x + clip.width;
  }

  private @Nullable Color guideColor(int indentOffset, int indentVisualLine, boolean caretGuide) {
    if (lineMarkerColors) {
      Color markerColor = lineMarkerColor(indentOffset, indentVisualLine);
      if (markerColor != null) {
        return matchedBracesColor != null ? matchedBracesColor : markerColor;
      }
    }
    if (stickyPainting && !caretGuide) {
      return null;
    }
    return caretGuide ? caretGuideColor : guideColor;
  }

  /**
   * Returns the color of a {@link DefaultLineMarkerRenderer} of the editor markup that starts on the visual line of the
   * indent offset. Returns {@code null} when no such line marker has a color.
   */
  private @Nullable Color lineMarkerColor(int indentOffset, int indentVisualLine) {
    if (guideCount > 1 && isClipLine(indentVisualLine)) {
      return clipLineMarkers.colorAt(indentVisualLine);
    }
    int lineStart = EditorUtil.getNotFoldedLineStartOffset(document, foldingModel, indentOffset, false);
    int lineEnd = EditorUtil.getNotFoldedLineEndOffset(document, foldingModel, indentOffset, false);
    return lineMarkerFinder.find(lineStart, lineEnd, indentVisualLine);
  }

  /**
   * Tells whether {@code highlighter} comes before {@code other} in the snapshot storage of the markup. The order is by the
   * start of the affected area, then by the layer from the top, then by the id.
   */
  private static boolean comesBefore(RangeHighlighterEx highlighter, RangeHighlighterEx other) {
    if (highlighter.getAffectedAreaStartOffset() != other.getAffectedAreaStartOffset()) {
      return highlighter.getAffectedAreaStartOffset() < other.getAffectedAreaStartOffset();
    }
    if (highlighter.getLayer() != other.getLayer()) {
      return highlighter.getLayer() > other.getLayer();
    }
    return highlighter.getId() < other.getId();
  }

  /**
   * Decides whether a guide is the caret guide. {@code indentOffset} is the first character of the opening line.
   * {@code endOffset} is the end of the guide range, and {@code guideColumn} is the visual column of the guide.
   */
  @FunctionalInterface
  public interface CaretGuideRule {
    boolean isCaretGuide(int indentOffset, int endOffset, int guideColumn);
  }

  /**
   * The caret guide rule of the platform for one paint.
   */
  private static final class CaretGuide implements CaretGuideRule {
    private static final int UNKNOWN = 0;
    private static final int PRESENT = 1;
    private static final int ABSENT = 2;

    private final EditorImpl editor;
    private final int caretColumn;
    private int caretOffset = -1; // read at the first guide in the caret column
    private int modelGuide = UNKNOWN; // whether the indents model has a caret guide

    CaretGuide(EditorImpl editor) {
      this.editor = editor;
      this.caretColumn = editor.getCaretModel().getLogicalPosition().column;
    }

    @Override
    public boolean isCaretGuide(int indentOffset, int endOffset, int guideColumn) {
      if (guideColumn != caretColumn) {
        return false;
      }
      if (caretOffset < 0) {
        caretOffset = editor.getCaretModel().getOffset();
      }
      if (caretOffset < indentOffset || caretOffset >= endOffset) {
        return false;
      }
      if (modelGuide == UNKNOWN) {
        modelGuide = editor.getIndentsModel().getCaretIndentGuide() != null ? PRESENT : ABSENT;
      }
      return modelGuide == PRESENT;
    }
  }

  /**
   * The line markers with a color of the editor markup that start on the visual lines of the clip. One markup query reads
   * them at the first call.
   */
  private final class ClipLineMarkers implements Processor<RangeHighlighterEx> {
    private final List<RangeHighlighterEx> markers = new ArrayList<>();
    private final IntList markerVisualLines = new IntArrayList();
    private boolean read;
    private int startOffset; // the start of the first visual line of the clip

    /**
     * Returns the color of the first line marker that starts on {@code visualLine}, in the order of {@link #comesBefore}.
     * The visual line must be a visual line of the clip.
     */
    @Nullable Color colorAt(int visualLine) {
      if (!read) {
        read = true;
        startOffset = view.visualLineToOffset(clipFirstVisualLine);
        int endOffset = view.visualLineToOffset(clipLastVisualLine + 1);
        editor.getMarkupModel().processRangeHighlightersOverlappingWith(startOffset, endOffset, this);
      }
      RangeHighlighterEx first = null;
      for (int i = 0; i < markers.size(); i++) {
        RangeHighlighterEx marker = markers.get(i);
        if (markerVisualLines.getInt(i) == visualLine && (first == null || comesBefore(marker, first))) {
          first = marker;
        }
      }
      if (first == null) {
        return null;
      }
      return ((DefaultLineMarkerRenderer)first.getLineMarkerRenderer()).getColor();
    }

    @Override
    public boolean process(RangeHighlighterEx highlighter) {
      if (highlighter.getLineMarkerRenderer() instanceof DefaultLineMarkerRenderer renderer &&
          renderer.getColor() != null &&
          highlighter.getStartOffset() >= startOffset) {
        markers.add(highlighter);
        markerVisualLines.add(view.offsetToVisualLine(highlighter.getStartOffset(), false));
      }
      return true;
    }
  }

  /**
   * Finds the first line marker with a color that starts on one visual line, in the order of {@link #comesBefore}. One finder
   * serves all guides of a paint.
   */
  private final class LineMarkerFinder implements Processor<RangeHighlighterEx> {
    private int lineStart;
    private int visualLine;
    private @Nullable RangeHighlighterEx first;

    @Nullable Color find(int lineStart, int lineEnd, int visualLine) {
      this.lineStart = lineStart;
      this.visualLine = visualLine;
      first = null;
      editor.getMarkupModel().processRangeHighlightersOverlappingWith(lineStart, lineEnd, this);
      RangeHighlighterEx marker = first;
      first = null;
      if (marker == null) {
        return null;
      }
      return ((DefaultLineMarkerRenderer)marker.getLineMarkerRenderer()).getColor();
    }

    @Override
    public boolean process(RangeHighlighterEx highlighter) {
      if (highlighter.getLineMarkerRenderer() instanceof DefaultLineMarkerRenderer renderer &&
          renderer.getColor() != null &&
          highlighter.getStartOffset() >= lineStart &&
          view.offsetToVisualLine(highlighter.getStartOffset(), false) == visualLine &&
          (first == null || comesBefore(highlighter, first))) {
        first = highlighter;
      }
      return true;
    }
  }
}
