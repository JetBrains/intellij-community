// Copyright 2000-2026 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.openapi.editor.impl.view;

import com.intellij.openapi.editor.CustomFoldRegion;
import com.intellij.openapi.editor.FoldRegion;
import com.intellij.openapi.editor.Inlay;
import com.intellij.openapi.editor.LogicalPosition;
import com.intellij.openapi.editor.SoftWrap;
import com.intellij.openapi.editor.VisualPosition;
import com.intellij.openapi.editor.ex.DocumentEx;
import com.intellij.openapi.editor.ex.DocumentText;
import com.intellij.openapi.editor.ex.DocumentTextUtil;
import com.intellij.openapi.editor.ex.EditorEx;
import com.intellij.openapi.editor.ex.InlayModelEx;
import com.intellij.openapi.editor.ex.util.EditorUtil;
import com.intellij.openapi.editor.impl.EditorStateSnapshot;
import com.intellij.openapi.editor.impl.FoldingKeys;
import com.intellij.openapi.editor.impl.FoldingModelInternal;
import com.intellij.openapi.editor.impl.SoftWrapModelImpl;
import com.intellij.openapi.editor.impl.softwrap.SoftWrapDrawingType;
import com.intellij.openapi.editor.impl.softwrap.SoftWrapEx;
import com.intellij.util.IntPair;
import com.intellij.util.ObjectUtils;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.VisibleForTesting;

import javax.swing.JScrollBar;
import java.awt.Insets;
import java.awt.geom.Point2D;
import java.util.List;

/**
 * Performs transformations between various location representations in editor
 * (offset, logical position, visual position, pixel coordinates).
 *
 * @see LogicalPosition
 * @see VisualPosition
 */
final class EditorCoordinateMapper {
  private final EditorView myView;
  private final DocumentEx myDocument;
  private final FoldingModelInternal myFoldingModel;
  private final InlayModelEx myInlayModel;
  private final SoftWrapModelImpl mySoftWrapModel;

  EditorCoordinateMapper(EditorView view) {
    myView = view;
    myDocument = myView.getDocument();
    myFoldingModel = myView.getFoldingModel();
    myInlayModel = myView.getInlayModel();
    mySoftWrapModel = myView.getSoftWrapModel();
  }

  int @NotNull [] visualLineToYRange(DocumentText document, int line) {
    return visualLineToYRange(document, getLineRooms(), line);
  }

  /**
   * Gives the top of the text row of {@code line}. Its line box starts higher by its headroom, see {@link #visualLineToYRange}.
   */
  int visualLineToY(DocumentText document, int line) {
    return visualLineToY(document, getLineRooms(), line);
  }

  private LineRooms getLineRooms() {
    return myView.getPublishedSnapshot().lineRooms();
  }

  private int @NotNull [] visualLineToYRange(DocumentText document, LineRooms rooms, int line) {
    int clampedLine = Math.max(line, 0);
    return visualLineToYRange(document, clampedLine, rooms.room(clampedLine));
  }

  private int visualLineToY(DocumentText document, LineRooms rooms, int line) {
    int clampedLine = Math.max(line, 0);
    LineRooms.VisualLineRoom room = rooms.room(clampedLine);
    return visualLineToYRange(document, clampedLine, room)[0] + room.getHeadroom();
  }

  private int @NotNull [] visualLineToYRange(DocumentText document, int line, LineRooms.VisualLineRoom room) {
    int offset = line >= getVisibleLineCount(document)
                 ? document.length() + 1
                 : visualLineToOffset(document, line);
    int lineHeight = getLineHeight();
    int idx = myFoldingModel.getLastCollapsedRegionBefore(offset);
    IntPair adjustment = myFoldingModel.getCustomRegionsYAdjustment(offset, idx);
    int startY = getInsets().top
                 + line * lineHeight
                 + adjustment.first
                 + myInlayModel.getHeightOfBlockElementsBeforeVisualLine(line, offset, idx)
                 + room.getBefore();
    int endY = startY + room.getHeadroom() + lineHeight + adjustment.second + room.getFootroom();
    return new int[] { startY, endY };
  }

  int yToVisualLine(int y) {
    int lineHeight = getLineHeight();
    if (y < lineHeight) {
      return 0;
    }
    int lineMin = 0;
    int yMin = 0;
    DocumentText document = myDocument.getDocumentText();
    LineRooms rooms = getLineRooms();
    int lineMax = getVisibleLineCount(document) - 1;
    int yMax = visualLineToY(document, rooms, lineMax + 1);
    if (y >= yMax) {
      return lineMax + 1 + (y - yMax) / lineHeight;
    }
    while (lineMin < lineMax) {
      int roomAboveMin = rooms.roomAbove(lineMin);
      int roomBetween = rooms.roomAbove(lineMax + 1) - roomAboveMin;
      if ((yMax - yMin) == (lineMax - lineMin + 1) * lineHeight + roomBetween) {
        return rooms.visualLineAt(lineMin * lineHeight + roomAboveMin + y - yMin, lineHeight);
      }
      int lineMid = (lineMin + lineMax) / 2;
      int[] yMidRange = visualLineToYRange(document, rooms, lineMid);
      if (y < yMidRange[0]) {
        int yMidMin = yMidRange[0] - getInlaysHeight(lineMid, true);
        if (y >= yMidMin) {
          return lineMid;
        }
        lineMax = lineMid - 1;
        yMax = yMidMin;
      } else {
        int yMidMax = yMidRange[1] + getInlaysHeight(lineMid, false);
        if (y < yMidMax) {
          return lineMid;
        }
        lineMin = lineMid + 1;
        yMin = yMidMax;
      }
    }
    return lineMin;
  }

  @NotNull VisualPosition logicalToVisualPosition(@NotNull DocumentText document, @NotNull LogicalPosition pos, boolean beforeSoftWrap) {
    int line = pos.line;
    int column = pos.column;
    int logicalLineCount = Math.max(1, document.lineCount());
    if (line >= logicalLineCount) {
      return new VisualPosition(
        line - logicalLineCount + getVisibleLineCount(document),
        column,
        pos.leansForward
      );
    }
    int offset = myView.logicalPositionToOffset(pos);
    int visualLine = offsetToVisualLine(document, offset, beforeSoftWrap);
    VisualColumnSearch search = new VisualColumnSearch(line, column, pos.leansForward, offset, visualLine);
    EditorViewSnapshot viewSnapshot = myView.getSnapshotForTextLayout();
    var fragments = VisualLineFragmentsIterator.create(
      myView,
      viewSnapshot,
      offset,
      beforeSoftWrap
    );
    for (var fragment : fragments) {
      VisualPosition position = search.accept(fragment);
      if (position != null) {
        return position;
      }
    }
    return search.afterLastFragment();
  }

  /**
   * Returns {@link #offsetToVisualPosition}{@code (document, offset, false, false)} with the x that
   * {@link #visualPositionToXY} gives for that position.
   */
  VisualPoint offsetToVisualPoint(DocumentText document, int offset) {
    VisualPoint point = offsetToVisualPointInOnePass(document, offset);
    if (point != null) {
      return point;
    }
    VisualPosition position = offsetToVisualPosition(document, offset, false, false);
    return new VisualPoint(position, (float)visualPositionToXY(document, position).getX());
  }

  /**
   * Returns the result of {@link #offsetToVisualPoint} from one walk over the fragments of the visual line. Returns
   * {@code null} when one walk does not decide the x, and for an offset inside a surrogate pair.
   */
  @VisibleForTesting
  @Nullable VisualPoint offsetToVisualPointInOnePass(DocumentText document, int offset) {
    if (offset < 0 || offset > document.length() || DocumentTextUtil.alignToCodePointBoundary(document, offset) != offset) {
      return null;
    }
    int line = document.lineNumber(offset);
    int column = myView.offsetToLogicalColumn(line, offset - document.lineStartOffset(line));
    int visualLine = offsetToVisualLine(document, offset, line, false);
    if (visualLine >= getVisibleLineCount(document)) {
      return null;
    }
    EditorStateSnapshot state = getStateSnapshot();
    int visualLineStartOffset = visualLineToOffset(document, visualLine);
    float startX = getStartX(visualLine, state);
    VisualColumnSearch search = new VisualColumnSearch(line, column, false, offset, visualLine);
    boolean firstFragment = true;
    int endColumn = 0; // the visual column after the fragments before
    EditorViewSnapshot viewSnapshot = myView.getSnapshotForTextLayout();
    var fragments = VisualLineFragmentsIterator.createAligned(
      myView,
      viewSnapshot,
      visualLineStartOffset,
      false,
      state
    );
    for (var fragment : fragments) {
      if (fragment.getStartVisualColumn() < endColumn) {
        return null;
      }
      VisualPosition position = search.accept(fragment);
      if (position != null) {
        return pointInFragment(position, fragment, firstFragment, startX);
      }
      firstFragment = false;
      endColumn = fragment.getEndVisualColumn();
    }
    VisualPosition position = search.afterLastFragment();
    if (position.column == 0) {
      return new VisualPoint(position, startX);
    }
    return null;
  }

  /**
   * Returns the point of {@code position}, which {@code fragment} decided. Returns {@code null} when the walk of
   * {@link #visualPositionToXY} does not end in {@code fragment}, or when its part after the line end adds to the x.
   */
  private static @Nullable VisualPoint pointInFragment(
    VisualPosition position,
    VisualLineFragment fragment,
    boolean firstFragment,
    float startX
  ) {
    if (fragment.getFoldRegion() instanceof CustomFoldRegion) {
      if (firstFragment) {
        return new VisualPoint(position, fragment.getStartX());
      }
      return null;
    }
    int column = position.column;
    int startColumn = fragment.getStartVisualColumn();
    if (column == startColumn && !position.leansRight) {
      if (firstFragment && column == 0) {
        return new VisualPoint(position, startX);
      }
      return null;
    }
    int endColumn = fragment.getEndVisualColumn();
    if (column >= startColumn && (column < endColumn || column == endColumn && !position.leansRight)) {
      return new VisualPoint(position, fragment.visualColumnToX(column));
    }
    return null;
  }

  @NotNull LogicalPosition visualToLogicalPosition(@NotNull DocumentText document, @NotNull VisualPosition pos) {
    int line = pos.line;
    int column = pos.column;
    int visualLineCount = getVisibleLineCount(document);
    if (line >= visualLineCount) {
      return new LogicalPosition(
        line - visualLineCount + document.lineCount(),
        column,
        pos.leansRight
      );
    }
    int offset = visualLineToOffset(document, line);
    int logicalLine = document.lineNumber(offset);
    int maxVisualColumn = 0;
    int maxLogicalColumn = 0;
    int maxOffset = offset;
    LogicalPosition delayedResult = null;
    boolean delayedInlay = false;
    EditorViewSnapshot viewSnapshot = myView.getSnapshotForTextLayout();
    var fragments = VisualLineFragmentsIterator.create(
      myView,
      viewSnapshot,
      offset,
      false
    );
    for (var fragment : fragments) {
      FoldRegion foldRegion = fragment.getFoldRegion();
      if (foldRegion instanceof CustomFoldRegion) {
        return new LogicalPosition(fragment.getStartLogicalLine(), fragment.getStartLogicalColumn());
      }
      int minColumn = fragment.getStartVisualColumn();
      int maxColumn = fragment.getEndVisualColumn();
      if (delayedResult != null) {
        LogicalPosition possibleResult = delayedInlay
                                         ? delayedResult.leanForward(fragment.getInlay() == null)
                                         : delayedResult;
        if (minColumn != maxColumn) {
          return possibleResult;
        }
        // Please see documentation of FoldingKeys.ADDITIONAL_CARET_POSITION_FOR_EMPTY_PLACEHOLDER
        if (column == minColumn && foldRegion != null && !foldRegion.isExpanded() && foldRegion.getPlaceholderText().isEmpty()) {
          if (foldRegion.getUserData(FoldingKeys.ADDITIONAL_CARET_POSITION_FOR_EMPTY_PLACEHOLDER) != null) {
            return possibleResult;
          }
        }
      }
      if (column < minColumn || column == minColumn && !pos.leansRight && minColumn != maxColumn) {
        return myView.offsetToLogicalPosition(offset);
      }
      if (column > minColumn && column < maxColumn ||
          column == minColumn ||
          column == maxColumn && !pos.leansRight) {
        // for visual positions between adjacent inlays, we return same result as for visual position before the first one
        delayedInlay = fragment.getInlay() != null;
        delayedResult = new LogicalPosition(
          column == maxColumn ? fragment.getEndLogicalLine() : fragment.getStartLogicalLine(),
          fragment.visualToLogicalColumn(column),
          foldRegion != null ? column < maxColumn : !delayedInlay && fragment.isRtl() ^ pos.leansRight
        );
        // delaying result to check whether there's an 'invisible' fold region going next
        if (column != maxColumn) {
          return delayedResult;
        }
      }
      maxLogicalColumn = logicalLine == fragment.getEndLogicalLine()
                         ? Math.max(maxLogicalColumn, fragment.getMaxLogicalColumn())
                         : fragment.getMaxLogicalColumn();
      maxVisualColumn = maxColumn;
      logicalLine = fragment.getEndLogicalLine();
      maxOffset = Math.max(maxOffset, fragment.getMaxOffset());
    }
    if (delayedResult != null && !delayedInlay) {
      return delayedResult;
    }
    if (mySoftWrapModel.getSoftWrap(maxOffset) == null) {
      boolean[] leansForward = new boolean[] { pos.leansRight };
      int resultColumn = maxLogicalColumn + visToLogWithInlays(logicalLine, column - maxVisualColumn, leansForward);
      if (resultColumn < 0) {
        resultColumn = Integer.MAX_VALUE; // guarding against overflow
      }
      return new LogicalPosition(logicalLine, resultColumn, leansForward[0]);
    } else {
      return myView.offsetToLogicalPosition(maxOffset).leanForward(true);
    }
  }

  @NotNull VisualPosition offsetToVisualPosition(@NotNull DocumentText document, int offset, boolean leanTowardsLargerOffsets, boolean beforeSoftWrap) {
    LogicalPosition pos = myView.offsetToLogicalPosition(offset).leanForward(leanTowardsLargerOffsets);
    return logicalToVisualPosition(document, pos, beforeSoftWrap);
  }

  int visualPositionToOffset(@NotNull DocumentText document, VisualPosition visualPosition) {
    LogicalPosition pos = visualToLogicalPosition(document, visualPosition);
    return myView.logicalPositionToOffset(pos);
  }

  int offsetToVisualLine(@NotNull DocumentText document, int offset, boolean beforeSoftWrap) {
    int textLength = document.length();
    if (offset < 0 || textLength == 0) {
      return 0;
    }
    offset = Math.min(offset, textLength);
    offset = DocumentTextUtil.alignToCodePointBoundary(document, offset);
    FoldRegion outermostCollapsed = myFoldingModel.getCollapsedRegionAtOffset(offset);
    if (outermostCollapsed != null && offset > outermostCollapsed.getStartOffset()) {
      assert outermostCollapsed.isValid();
      offset = outermostCollapsed.getStartOffset();
      beforeSoftWrap = false;
    }
    return visualLineOf(document.lineNumber(offset), offset, beforeSoftWrap);
  }

  /**
   * Gives the result of {@link #offsetToVisualLine(DocumentText, int, boolean)} for an offset on the logical line {@code logicalLine}.
   * The offset must be inside that line of {@code document}.
   */
  int offsetToVisualLine(DocumentText document, int offset, int logicalLine, boolean beforeSoftWrap) {
    offset = DocumentTextUtil.alignToCodePointBoundary(document, offset);
    FoldRegion outermostCollapsed = myFoldingModel.getCollapsedRegionAtOffset(offset);
    if (outermostCollapsed != null && offset > outermostCollapsed.getStartOffset()) {
      return offsetToVisualLine(document, offset, beforeSoftWrap);
    }
    return visualLineOf(logicalLine, offset, beforeSoftWrap);
  }

  /**
   * Gives the visual line of an offset on the logical line {@code logicalLine}.
   * The offset must be outside the collapsed fold regions, or at the start of one.
   */
  private int visualLineOf(int logicalLine, int offset, boolean beforeSoftWrap) {
    int wrapIndex = mySoftWrapModel.getSoftWrapIndex(offset);
    int softWrapsBeforeOrAtOffset = wrapIndex < 0
                                    ? (-wrapIndex - 1)
                                    : wrapIndex + (beforeSoftWrap ? 0 : 1);
    return logicalLine
           - myFoldingModel.getFoldedLinesCountBefore(offset)
           + softWrapsBeforeOrAtOffset;
  }

  int visualLineToOffset(@NotNull DocumentText document, int visualLine) {
    int start = 0;
    int end = document.length();
    if (visualLine <= 0) {
      return start;
    }
    if (visualLine >= getVisibleLineCount(document)) {
      return end;
    }
    if (mySoftWrapModel.getSoftWrapsIntroducedLinesNumber() == 0) {
      int line = myFoldingModel.getLogicalLineForVisualLineWithoutSoftWraps(visualLine);
      return document.lineStartOffset(line);
    }
    int offset = visualLineToOffsetBySoftWraps(document, visualLine);
    return offset >= 0 ? offset : visualLineToOffsetByOffsets(document, visualLine);
  }

  /**
   * Gives the start offset of the visual line {@code visualLine} from a search of the soft wraps.
   * It gives -1 when a collapsed fold region hides a soft wrap, or when the soft wraps do not agree with the document.
   */
  private int visualLineToOffsetBySoftWraps(@NotNull DocumentText document, int visualLine) {
    List<? extends SoftWrap> softWraps = mySoftWrapModel.getRegisteredSoftWraps();
    int low = 0;
    int high = softWraps.size() - 1;
    int wrapsUpToLine = 0;
    boolean wrapStartsLine = false;
    while (low <= high) {
      int mid = (low + high) >>> 1;
      int wrapLine = softWrapVisualLine(document, softWraps.get(mid).getStart(), mid);
      if (wrapLine < 0) {
        return -1;
      }
      if (wrapLine <= visualLine) {
        wrapsUpToLine = mid + 1;
        wrapStartsLine = wrapLine == visualLine;
        low = mid + 1;
      } else {
        high = mid - 1;
      }
    }
    if (wrapStartsLine) {
      return softWraps.get(wrapsUpToLine - 1).getStart();
    }
    int line = myFoldingModel.getLogicalLineForVisualLineWithoutSoftWraps(visualLine - wrapsUpToLine);
    return line < document.lineCount() ? document.lineStartOffset(line) : -1;
  }

  /**
   * Gives the visual line that the soft wrap with the index {@code wrapIndex} starts.
   * It gives -1 when a collapsed fold region hides the soft wrap.
   */
  private int softWrapVisualLine(@NotNull DocumentText document, int wrapStart, int wrapIndex) {
    FoldRegion outermostCollapsed = myFoldingModel.getCollapsedRegionAtOffset(wrapStart);
    if (outermostCollapsed != null && wrapStart > outermostCollapsed.getStartOffset()) {
      return -1;
    }
    return document.lineNumber(wrapStart) - myFoldingModel.getFoldedLinesCountBefore(wrapStart) + wrapIndex + 1;
  }

  /**
   * Gives the start offset of the visual line {@code visualLine} from a search of all offsets of the document.
   */
  private int visualLineToOffsetByOffsets(@NotNull DocumentText document, int visualLine) {
    int current = ObjectUtils.binarySearch(
      0,
      document.length(),
      mid -> Integer.compare(offsetToVisualLine(document, mid, false), visualLine)
    );
    if (current < 0) {
      current = -current - 1;
    }
    return visualLineStartOffset(document, current, true);
  }

  float getRightAlignmentLineStartX(int visualLine, @NotNull EditorStateSnapshot state) {
    checkRightAlignment(state);
    DocumentText document = myDocument.getDocumentText();
    int max = getRightAlignmentMarginX(state);
    float shift = visualLine == 0 ? getPrefixTextWidthInPixels() : 0;
    if (visualLine >= getVisibleLineCount(document)) {
      return max - shift;
    }
    VisualLinesIterator iterator = createVisualLinesIterator(document, visualLine);
    int lineWidth = getSizeManager().getVisualLineWidth(iterator, false);
    return Math.max(max - lineWidth, 0);
  }

  int getRightAlignmentMarginX(@NotNull EditorStateSnapshot state) {
    checkRightAlignment(state);
    EditorEx editor = myView.getEditor();
    JScrollBar vsb = editor.getScrollPane().getVerticalScrollBar();
    int vsbWidth = vsb != null && state.getVerticalScrollbarOrientation() == EditorEx.VERTICAL_SCROLLBAR_RIGHT
                   ? vsb.getWidth()
                   : 0;
    return editor.getContentComponent().getWidth()
           - getInsets().right
           - editor.getSettings().getLineCursorWidth()
           - vsbWidth;
  }

  /// @noinspection IntegerDivisionInFloatingPointContext
  @NotNull VisualPosition xyToVisualPosition(@NotNull DocumentText document, @NotNull Point2D p) {
    int visualLine = yToVisualLine((int) p.getY());
    int lastColumn = 0;
    EditorStateSnapshot state = getStateSnapshot();
    float x = getStartX(visualLine, state);
    float px = (float) p.getX();
    int logicalLine = -1;
    if (visualLine < getVisibleLineCount(document)) {
      int maxOffset = 0;
      int visualLineStartOffset = visualLineToOffset(document, visualLine);
      EditorViewSnapshot viewSnapshot = myView.getSnapshotForTextLayout();
      var fragments = VisualLineFragmentsIterator.createAligned(
        myView,
        viewSnapshot,
        visualLineStartOffset,
        false,
        state
      );
      for (var fragment : fragments) {
        if (fragment.getFoldRegion() instanceof CustomFoldRegion) {
          return new VisualPosition(visualLine, 0);
        }
        if (px <= fragment.getStartX()) {
          if (fragment.getStartVisualColumn() == 0) {
            return new VisualPosition(visualLine, 0);
          }
          SoftWrapEx lineStartSoftWrap = mySoftWrapModel.getSoftWrapEx(visualLineStartOffset);
          int markerWidth = lineStartSoftWrap != null && lineStartSoftWrap.isPaintable()
                            ? mySoftWrapModel.getMinDrawingWidthInPixels(SoftWrapDrawingType.AFTER_SOFT_WRAP)
                            : 0;
          float indent = fragment.getStartX() - markerWidth;
          if (px <= indent) {
            break;
          }
          boolean after = px >= indent + markerWidth / 2;
          return new VisualPosition(
            visualLine,
            fragment.getStartVisualColumn() - (after ? 0 : 1),
            !after
          );
        }
        float nextX = fragment.getEndX();
        if (px <= nextX) {
          VisualColumn column = fragment.xToVisualColumn(px);
          return new VisualPosition(visualLine, column.column, column.leansRight);
        }
        x = nextX;
        lastColumn = fragment.getEndVisualColumn();
        maxOffset = Math.max(maxOffset, fragment.getMaxOffset());
        logicalLine = fragment.getEndLogicalLine();
      }
      SoftWrapEx lineEndSoftWrap = mySoftWrapModel.getSoftWrapEx(maxOffset);
      if (lineEndSoftWrap != null) {
        if (lineEndSoftWrap.isPaintable()) {
          int markerWidth = mySoftWrapModel.getMinDrawingWidthInPixels(SoftWrapDrawingType.BEFORE_SOFT_WRAP_LINE_FEED);
          if (px <= x + markerWidth) {
            boolean after = px >= x + markerWidth / 2;
            return new VisualPosition(
              visualLine,
              lastColumn + (after ? 1 : 0),
              !after
            );
          }
          px -= markerWidth;
          lastColumn++;
        }
        logicalLine = -1;
      } else if (logicalLine == -1) {
        logicalLine = document.lineNumber(visualLineStartOffset);
      }
    }
    float plainSpaceWidth = getPlainSpaceWidth();
    float remainingShift = px - x;
    if (remainingShift > plainSpaceWidth && logicalLine >= 0) {
      int inlaysWidth = 0;
      int inlayCount = 0;
      for (Inlay<?> inlay : myInlayModel.getAfterLineEndElementsForLogicalLine(logicalLine)) {
        int width = inlay.getWidthInPixels();
        int newWidth = inlaysWidth + width;
        if (remainingShift <= plainSpaceWidth + newWidth) {
          boolean leftPart = remainingShift <= plainSpaceWidth + (inlaysWidth + newWidth) / 2;
          return new VisualPosition(
            visualLine,
            lastColumn + 1 + inlayCount + (leftPart ? 0 : 1),
            leftPart
          );
        }
        inlaysWidth = newWidth;
        inlayCount++;
      }
      remainingShift -= inlaysWidth;
      lastColumn += inlayCount;
    }
    int additionalColumns = remainingShift <= 0
                            ? 0
                            : Math.round(remainingShift / plainSpaceWidth);
    return new VisualPosition(
      visualLine,
      lastColumn + additionalColumns,
      remainingShift > additionalColumns * plainSpaceWidth
    );
  }

  @NotNull Point2D visualPositionToXY(@NotNull DocumentText document, @NotNull VisualPosition pos) {
    int visualLine = pos.line;
    int column = pos.column;
    int y = visualLineToY(document, visualLine);
    EditorStateSnapshot state = getStateSnapshot();
    float x = getStartX(visualLine, state);
    int lastColumn = 0;
    int logicalLine = -1;
    if (visualLine < getVisibleLineCount(document)) {
      int maxOffset = 0;
      int visualLineStartOffset = visualLineToOffset(document, visualLine);
      EditorViewSnapshot viewSnapshot = myView.getSnapshotForTextLayout();
      var fragments = VisualLineFragmentsIterator.createAligned(
        myView,
        viewSnapshot,
        visualLineStartOffset,
        false,
        state
      );
      for (var fragment : fragments) {
        if (fragment.getFoldRegion() instanceof CustomFoldRegion) {
          return new Point2D.Double(fragment.getStartX(), y);
        }
        int startVisualColumn = fragment.getStartVisualColumn();
        if (column < startVisualColumn || column == startVisualColumn && !pos.leansRight) {
          break;
        }
        int endColumn = fragment.getEndVisualColumn();
        if (column < endColumn || column == endColumn && !pos.leansRight) {
          return new Point2D.Double(fragment.visualColumnToX(column), y);
        }
        x = fragment.getEndX();
        lastColumn = endColumn;
        maxOffset = Math.max(maxOffset, fragment.getMaxOffset());
        logicalLine = fragment.getEndLogicalLine();
      }
      SoftWrapEx lineEndSoftWrap = mySoftWrapModel.getSoftWrapEx(maxOffset);
      if (column > lastColumn && lineEndSoftWrap != null && lineEndSoftWrap.isPaintable()) {
        column--;
        x += mySoftWrapModel.getMinDrawingWidthInPixels(SoftWrapDrawingType.BEFORE_SOFT_WRAP_LINE_FEED);
      } else if (logicalLine == -1) {
        logicalLine = document.lineNumber(visualLineStartOffset);
      }
    }
    if (column > lastColumn + 1 && logicalLine >= 0) {
      int inlaysWidth = 0;
      int inlayCount = 0;
      for (Inlay<?> inlay : myInlayModel.getAfterLineEndElementsForLogicalLine(logicalLine)) {
        inlayCount++;
        inlaysWidth += inlay.getWidthInPixels();
        if (column == lastColumn + 1 + inlayCount) {
          break;
        }
      }
      x += inlaysWidth;
      column -= inlayCount;
    }
    float additionalShift = column <= lastColumn
                            ? 0
                            : (column - lastColumn) * getPlainSpaceWidth();
    return new Point2D.Double(x + additionalShift, y);
  }

  @NotNull Point2D offsetToXY(@NotNull DocumentText document, int offset, boolean leanTowardsLargerOffsets, boolean beforeSoftWrap) {
    offset = Math.clamp(offset, 0, document.length());
    offset = DocumentTextUtil.alignToCodePointBoundary(document, offset);
    int visualLine = offsetToVisualLine(document, offset, beforeSoftWrap);
    int visualLineStartOffset = visualLineToOffset(document, visualLine);
    int y = visualLineToY(document, visualLine);
    EditorStateSnapshot state = getStateSnapshot();
    float x = getStartX(visualLine, state);
    boolean firstFragment = true;
    EditorViewSnapshot viewSnapshot = myView.getSnapshotForTextLayout();
    var fragments = VisualLineFragmentsIterator.createAligned(
      myView,
      viewSnapshot,
      offset,
      beforeSoftWrap,
      state
    );
    for (var fragment : fragments) {
      if (firstFragment && offset == visualLineStartOffset && !leanTowardsLargerOffsets ||
          fragment.getFoldRegion() instanceof CustomFoldRegion) {
        x = fragment.getStartX();
        break;
      }
      firstFragment = false;
      int minOffset = fragment.getMinOffset();
      int maxOffset = fragment.getMaxOffset();
      if (fragment.getInlay() == null &&
          (offset > minOffset && offset < maxOffset ||
          offset == minOffset && leanTowardsLargerOffsets ||
          offset == maxOffset && !leanTowardsLargerOffsets)) {
        x = fragment.offsetToX(offset);
        break;
      } else {
        x = fragment.getEndX();
      }
    }
    return new Point2D.Double(x, y);
  }

  int getVisibleLineCount(@NotNull DocumentText document) {
    return Math.max(1, getVisibleLogicalLinesCount(document) + mySoftWrapModel.getSoftWrapsIntroducedLinesNumber());
  }

  /**
   * @return the number of visible logical lines, which is the number of total logical lines minus the number of folded lines
   */
  private int getVisibleLogicalLinesCount(DocumentText document) {
    return document.lineCount() - myFoldingModel.getTotalNumberOfFoldedLines();
  }

  /// @noinspection SameParameterValue
  private int visualLineStartOffset(@NotNull DocumentText document, int offset, boolean leanForward) {
    offset = DocumentTextUtil.alignToCodePointBoundary(document, offset);
    int result = EditorUtil.getNotFoldedLineStartOffset(document, myFoldingModel, offset, false);
    var softWraps = mySoftWrapModel.getRegisteredSoftWraps();
    int currentOrPrevWrapIndex = mySoftWrapModel.getSoftWrapIndex(offset);
    SoftWrap currentOrPrevWrap;
    if (currentOrPrevWrapIndex < 0) {
      currentOrPrevWrapIndex = -currentOrPrevWrapIndex - 2;
      currentOrPrevWrap = currentOrPrevWrapIndex < 0 || currentOrPrevWrapIndex >= softWraps.size()
                          ? null
                          : softWraps.get(currentOrPrevWrapIndex);
    } else {
      currentOrPrevWrap = leanForward ? softWraps.get(currentOrPrevWrapIndex) : null;
    }
    if (currentOrPrevWrap != null && currentOrPrevWrap.getStart() > result) {
      result = currentOrPrevWrap.getStart();
    }
    return result;
  }

  private int logToVisWithInlays(int logLine, int remainingLogColumn, boolean leansForward) {
    if (remainingLogColumn <= 1 && (remainingLogColumn != 1 || !leansForward)) {
      return remainingLogColumn;
    }
    return remainingLogColumn + myInlayModel.getAfterLineEndElementsForLogicalLine(logLine).size();
  }

  private int visToLogWithInlays(int logLine, int remainingVisColumns, boolean[] leansForward) {
    if (remainingVisColumns == 0) {
      return 0;
    }
    int inlayCount = myInlayModel.getAfterLineEndElementsForLogicalLine(logLine).size();
    if (inlayCount == 0) {
      return remainingVisColumns;
    }
    if (remainingVisColumns < inlayCount + 1) {
      leansForward[0] = false;
      return 1;
    }
    if (remainingVisColumns == inlayCount + 1) {
      leansForward[0] = true;
    }
    return remainingVisColumns - inlayCount;
  }

  private float getStartX(int line, @NotNull EditorStateSnapshot state) {
    return state.isRightAligned()
           ? getRightAlignmentLineStartX(line, state)
           : getInsets().left + (line == 0 ? getPrefixTextWidthInPixels() : 0);
  }

  private @NotNull VisualLinesIterator createVisualLinesIterator(@NotNull DocumentText document, int visualLine) {
    return new VisualLinesIterator(document, myView, visualLine);
  }

  private float getPlainSpaceWidth() {
    return myView.getPlainSpaceWidth();
  }

  private float getPrefixTextWidthInPixels() {
    return myView.getPrefixTextWidthInPixels();
  }

  private Insets getInsets() {
    return myView.getInsets();
  }

  private int getLineHeight() {
    return myView.getLineHeight();
  }

  private @NotNull EditorStateSnapshot getStateSnapshot() {
    return myView.getEditor().getStateSnapshot();
  }

  private EditorSizeManager getSizeManager() {
    return myView.getSizeManager();
  }

  private static void checkRightAlignment(@NotNull EditorStateSnapshot state) {
    if (!state.isRightAligned()) {
      throw new IllegalStateException("Editor is not right-aligned");
    }
  }

  private int getInlaysHeight(int visualLine, boolean above) {
    return EditorUtil.getInlaysHeight(myInlayModel, visualLine, above);
  }

  /**
   * Finds the visual position of a logical position on its visual line. It reads the fragments of the line in their order.
   */
  private final class VisualColumnSearch {
    private final int line;
    private final int column;
    private final boolean leansForward;
    private final int offset;
    private final int visualLine;
    private int maxVisualColumn;
    private int maxLogicalColumn;
    private int endLogicalLine;

    /**
     * Makes a search for the logical position {@code line}, {@code column} and {@code leansForward}, which is at
     * {@code offset} on the visual line {@code visualLine}.
     */
    VisualColumnSearch(int line, int column, boolean leansForward, int offset, int visualLine) {
      this.line = line;
      this.column = column;
      this.leansForward = leansForward;
      this.offset = offset;
      this.visualLine = visualLine;
      this.endLogicalLine = line;
    }

    /**
     * Returns the visual position when {@code fragment} decides it. Returns {@code null} to read the next fragment.
     */
    @Nullable VisualPosition accept(VisualLineFragment fragment) {
      if (!leansForward && offset == fragment.getVisualLineStartOffset()) {
        return new VisualPosition(visualLine, fragment.getStartVisualColumn());
      }
      endLogicalLine = fragment.getEndLogicalLine();
      maxVisualColumn = fragment.getEndVisualColumn();
      FoldRegion foldRegion = fragment.getFoldRegion();
      if (foldRegion != null) {
        if (foldRegion instanceof CustomFoldRegion) {
          return new VisualPosition(visualLine, 0);
        }
        int startLogicalLine = fragment.getStartLogicalLine();
        int startLogicalColumn = fragment.getStartLogicalColumn();
        int endLogicalColumn = fragment.getEndLogicalColumn();
        if ((line > startLogicalLine ||
             line == startLogicalLine && (column > startLogicalColumn || column == startLogicalColumn && leansForward)) &&
            (line < endLogicalLine || line == endLogicalLine && column < endLogicalColumn)) {
          return new VisualPosition(visualLine, fragment.getStartVisualColumn(), true);
        }
        if (line == endLogicalLine && column == endLogicalColumn && !leansForward) {
          return new VisualPosition(visualLine, maxVisualColumn);
        }
        maxLogicalColumn = startLogicalLine == endLogicalLine
                           ? Math.max(maxLogicalColumn, endLogicalColumn)
                           : endLogicalColumn;
      } else if (fragment.getInlay() == null) {
        int minColumn = fragment.getMinLogicalColumn();
        int maxColumn = fragment.getMaxLogicalColumn();
        if (line == fragment.getStartLogicalLine() &&
            (column > minColumn && column < maxColumn ||
             column == minColumn && leansForward ||
             column == maxColumn && !leansForward)) {
          return new VisualPosition(
            visualLine,
            fragment.logicalToVisualColumn(column),
            fragment.isRtl() ^ leansForward
          );
        }
        maxLogicalColumn = Math.max(maxLogicalColumn, maxColumn);
      }
      return null;
    }

    /**
     * Returns the visual position when no fragment of the line decides it.
     */
    VisualPosition afterLastFragment() {
      int resultColumn = maxVisualColumn + logToVisWithInlays(endLogicalLine, column - maxLogicalColumn, leansForward);
      if (resultColumn < 0) {
        resultColumn = Integer.MAX_VALUE; // guarding against overflow
      }
      return new VisualPosition(visualLine, resultColumn, leansForward);
    }
  }
}
