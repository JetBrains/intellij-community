// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl;

import com.intellij.openapi.editor.CustomWrap;
import com.intellij.openapi.editor.LanguageLineWrapPositionStrategy;
import com.intellij.openapi.editor.LineWrapPositionStrategy;
import com.intellij.openapi.editor.SoftWrap;
import com.intellij.openapi.editor.ex.DocumentText;
import com.intellij.openapi.editor.ex.DocumentTextUtil;
import com.intellij.openapi.editor.impl.softwrap.CustomWrapToSoftWrapAdapter;
import com.intellij.openapi.editor.impl.softwrap.SoftWrapHelper;
import com.intellij.openapi.editor.impl.softwrap.SoftWrapImpl;
import com.intellij.openapi.editor.impl.softwrap.SoftWrapPainter;
import com.intellij.openapi.editor.impl.softwrap.SoftWrapsStorage;
import com.intellij.openapi.editor.impl.softwrap.mapping.CachingSoftWrapDataMapper;
import com.intellij.openapi.editor.impl.softwrap.mapping.IncrementalCacheUpdateEvent;
import com.intellij.openapi.editor.impl.view.CharacterGrid;
import com.intellij.openapi.editor.impl.view.EditorView;
import com.intellij.openapi.editor.impl.view.EditorViewSnapshot;
import com.intellij.openapi.editor.impl.view.WrapElementMeasuringIterator;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.util.containers.ContainerUtil;
import it.unimi.dsi.fastutil.floats.FloatArrayList;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntList;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * Class that calculates soft wrap positions for a given text fragment and available visible width.
 */
@ApiStatus.Internal
public final class SoftWrapEngine {
  private static final int BASIC_LOOK_BACK_LENGTH = 10;

  /**
   * Finds the most appropriate position for wrapping text within the specified range.
   * This method iterates backward from the maximum offset to the minimum offset
   * while checking each character's suitability for line wrapping based on the provided strategy.
   *
   * @return the offset at which the wrap can occur, or {@code -1} if no suitable wrap position is found
   */
  public static int findWrapPosition(CharSequence text, int maxOffset, int minOffset, LineWrapPositionStrategy strategy) {
    if (strategy.canWrapLineAtOffset(text, maxOffset)) {
      return maxOffset;
    }
    for (int i = 0, offset = maxOffset; i < BASIC_LOOK_BACK_LENGTH && offset >= minOffset; i++) {
      int prevOffset = Character.offsetByCodePoints(text, offset, -1);
      if (strategy.canWrapLineAtOffset(text, prevOffset)) return offset;
      //noinspection AssignmentToForLoopParameter
      offset = prevOffset;
    }
    return -1;
  }

  private final EditorImpl myEditor;
  private final EditorView myView;
  private final EditorViewSnapshot myViewSnapshot;
  private final DocumentText myDocument;
  private final CharSequence myText;
  private final SoftWrapsStorage myStorage;
  private final CachingSoftWrapDataMapper myDataMapper;
  private final SoftWrapPainter myPainter;
  private final int myVisibleWidth;
  private final int myMaxWidthAtWrap;
  private final int mySoftWrapWidth;
  private final IncrementalCacheUpdateEvent myEvent;
  private final int myRelativeIndent;

  private LineWrapPositionStrategy myLineWrapPositionStrategy;

  public SoftWrapEngine(
    @NotNull EditorImpl editor,
    @NotNull DocumentText document,
    @NotNull SoftWrapPainter painter,
    @NotNull SoftWrapsStorage storage,
    @NotNull CachingSoftWrapDataMapper dataMapper,
    @NotNull IncrementalCacheUpdateEvent event,
    @Nullable LineWrapPositionStrategy lineWrapStrategy,
    int visibleWidth,
    int signWidthBeforeLineFeed, // the space for the sign at the end of a soft-wrapped visual line
    int signWidthAfterSoftWrap, // the space for the sign at the start of the next visual line
    int relativeIndent
  ) {
    myEditor = editor;
    myView = editor.getView();
    myViewSnapshot = editor.getView().getSnapshot();
    myDocument = document;
    myText = document.luckyChars();
    myStorage = storage;
    myDataMapper = dataMapper;
    myPainter = painter;
    myVisibleWidth = visibleWidth;
    myMaxWidthAtWrap = visibleWidth - signWidthBeforeLineFeed;
    mySoftWrapWidth = signWidthAfterSoftWrap;
    myEvent = event;
    myRelativeIndent = relativeIndent;
    myLineWrapPositionStrategy = lineWrapStrategy;
  }

  public void generate() {
    int startOffset = myEvent.getStartOffset();
    int minEndOffset = myEvent.getMandatoryEndOffset();
    int maxEndOffset = SoftWrapHelper.getEndOffsetUpperEstimate(myEditor, myDocument, myEvent);
    var inlineInlays = myEditor.getInlayModel().getInlineElementsInRange(startOffset, maxEndOffset);
    int firstLineStartOffset = DocumentTextUtil.getLineStartOffsetAt(myDocument, startOffset);
    var inlays = myEditor.getInlayModel().getAfterLineEndElementsInRange(firstLineStartOffset, maxEndOffset);
    var afterLineEndInlays = ContainerUtil.filter(inlays, inlay -> !inlay.getProperties().isSoftWrappingDisabled());
    var customWraps = myEditor.getCustomWrapModel().getWrapsInRange(startOffset, maxEndOffset);
    var grid = myEditor.getCharacterGrid();
    boolean plainText = inlineInlays.isEmpty() &&
                        afterLineEndInlays.isEmpty() &&
                        customWraps.isEmpty() &&
                        !SoftWrapHelper.hasCollapsedOffsetsIn(myEditor.getFoldingModel(), startOffset, maxEndOffset);
    if (grid != null && plainText) {
      generateGridSoftWraps(grid, startOffset, minEndOffset, maxEndOffset);
      return;
    }
    // A line that surely fits gets no soft wrap. The engine skips such lines and measures only the other lines.
    boolean skipFittingLines = grid == null && plainText;
    SoftWrap lastSoftWrap = null;
    boolean minWrapOffsetAtFolding = false;
    int minWrapOffset = -1;
    int maxWrapOffset = -1;
    float nonWhitespaceStartX = 0;
    int nonWhitespaceStartOffset = -1;
    IntList lineOffsets = new IntArrayList();
    FloatArrayList lineXs = new FloatArrayList();
    Boolean softWrappingAllowed = null;
    float x;
    if (startOffset == 0) {
      x = myView.getPrefixTextWidthInPixels();
    }
    else {
      lastSoftWrap = myStorage.getSoftWrap(startOffset);
      x = lastSoftWrap == null ? 0 : lastSoftWrap.getIndentInPixels();
    }
    int measuringStartOffset = startOffset;
    if (skipFittingLines && lastSoftWrap == null && DocumentTextUtil.isAtLineStart(myDocument, startOffset)) {
      measuringStartOffset = skipFittingLines(startOffset, x, minEndOffset, maxEndOffset);
      if (measuringStartOffset < 0) {
        return;
      }
      if (measuringStartOffset != startOffset) {
        x = 0;
      }
    }
    float visualLineStartX = x;
    WrapElementMeasuringIterator it = new WrapElementMeasuringIterator(
      myView,
      myViewSnapshot,
      myDocument,
      measuringStartOffset,
      maxEndOffset,
      inlineInlays,
      afterLineEndInlays,
      customWraps
    );
    while (!it.atEnd()) {
      if (it.isAtCustomWrap()) {
        minWrapOffset = -1;
        maxWrapOffset = -1;
        CustomWrap customWrap = it.getCurrentCustomWrap();
        var customWrapAdapter = new CustomWrapToSoftWrapAdapter(customWrap, myEditor);
        x = customWrapAdapter.getIndentInPixels();
        visualLineStartX = x;
        myStorage.storeOrReplace(customWrapAdapter);
      }
      if (it.isLineBreak()) {
        minWrapOffset = -1;
        maxWrapOffset = -1;
        x = 0;
        visualLineStartX = 0;
        lastSoftWrap = null;
        nonWhitespaceStartOffset = -1;
        lineOffsets.clear();
        lineXs.clear();
        softWrappingAllowed = null;
        if (it.getElementEndOffset() > minEndOffset) {
          myEvent.setActualEndOffset(it.getElementEndOffset());
          return;
        }
        if (skipFittingLines) {
          int lineStartOffset = it.getElementEndOffset();
          int nextOffset = skipFittingLines(lineStartOffset, 0, minEndOffset, maxEndOffset);
          if (nextOffset < 0) {
            return;
          }
          if (nextOffset != lineStartOffset) {
            it.advanceTo(nextOffset);
            continue;
          }
        }
      }
      else {
        if (myRelativeIndent >= 0 && nonWhitespaceStartOffset == -1 && !it.isWhitespace()) {
          nonWhitespaceStartX = x;
          nonWhitespaceStartOffset = it.getElementStartOffset();
        }
        if (myRelativeIndent >= 0 && lastSoftWrap == null) {
          lineOffsets.add(it.getElementStartOffset());
          lineXs.add(x);
        }
        float elementStartX = x;
        x = it.getElementEndX(x);
        // A visual line ends only after its first element with a width.
        if (minWrapOffset < 0 || elementStartX <= visualLineStartX || x <= myMaxWidthAtWrap && it.isFoldRegion()) {
          minWrapOffset = it.getElementEndOffset();
          minWrapOffsetAtFolding = it.isFoldRegion();
        }
        else {
          if (x > myMaxWidthAtWrap && maxWrapOffset < 0) {
            maxWrapOffset = it.getElementStartOffset();
            if (maxWrapOffset > minWrapOffset && it.isFoldRegion()) minWrapOffset = maxWrapOffset;
          }
          if (x > myVisibleWidth) {
            if (softWrappingAllowed == null) {
              softWrappingAllowed = getLineWrapPositionStrategy().isSoftWrappingAllowed(myEditor, it.getElementStartOffset());
            }
            if (softWrappingAllowed) {
              if (lastSoftWrap == null && !lineXs.isEmpty()) {
                float indentX = getPainterIndentX(lineOffsets, lineXs, x);
                if (indentX >= 0) {
                  int i = 0;
                  while (i < lineXs.size() && lineXs.getFloat(i) < indentX) {
                    i++;
                  }
                  nonWhitespaceStartOffset = i < lineOffsets.size() ? lineOffsets.getInt(i) : -1;
                  nonWhitespaceStartX = indentX;
                }
              }
              lastSoftWrap = createSoftWrap(
                lastSoftWrap,
                minWrapOffset,
                maxWrapOffset,
                minWrapOffsetAtFolding,
                nonWhitespaceStartOffset,
                nonWhitespaceStartX
              );
              int wrapOffset = lastSoftWrap.getStart();
              if (wrapOffset > minEndOffset && myDataMapper.matchesOldSoftWrap(lastSoftWrap, myEvent.getLengthDiff())) {
                myEvent.setActualEndOffset(wrapOffset);
                return;
              }
              minWrapOffset = -1;
              maxWrapOffset = -1;
              x = lastSoftWrap.getIndentInPixels();
              visualLineStartX = x;
              if (wrapOffset <= it.getElementStartOffset()) {
                it.retreat(wrapOffset);
                continue;
              }
            }
          }
        }
      }
      it.advance();
    }
    myEvent.setActualEndOffset(maxEndOffset);
  }

  /**
   * Skips the lines that start at the offset and surely fit into the visible width.
   * A skipped line gets no soft wrap, the same as with the measuring.
   *
   * @param offset the start offset of a line
   * @param startX the x coordinate at the start of the line
   * @return the start offset of the first line to measure, or -1 if the generation is complete
   */
  private int skipFittingLines(int offset, float startX, int minEndOffset, int maxEndOffset) {
    int line = myDocument.lineNumber(offset);
    float x = startX;
    while (offset < maxEndOffset) {
      int lineEndOffset = myDocument.lineEndOffset(line);
      if (!WrapElementMeasuringIterator.surelyFits(myViewSnapshot, myText, offset, lineEndOffset, x, myVisibleWidth)) {
        return offset;
      }
      int nextOffset = line + 1 < myDocument.lineCount() ? myDocument.lineStartOffset(line + 1) : lineEndOffset;
      if (nextOffset > minEndOffset || nextOffset >= maxEndOffset) {
        myEvent.setActualEndOffset(nextOffset > minEndOffset ? nextOffset : maxEndOffset);
        return -1;
      }
      offset = nextOffset;
      line++;
      x = 0;
    }
    return offset;
  }

  private float getPainterIndentX(IntList lineOffsets, FloatArrayList lineXs, float lineEndX) {
    float lineStartX = lineXs.getFloat(0);
    int indentOffset = myPainter.getIndentOffset(
      myDocument.lineStartOffset(myDocument.lineNumber(lineOffsets.getInt(0))),
      offset -> {
        int i = firstIndexAtOrAfter(lineOffsets, offset);
        return (int)((i < lineXs.size() ? lineXs.getFloat(i) : lineEndX) - lineStartX);
      }
    );
    return indentOffset < 0 ? -1 : lineStartX + indentOffset;
  }

  private static int firstIndexAtOrAfter(IntList sortedOffsets, int offset) {
    int low = 0;
    int high = sortedOffsets.size();
    while (low < high) {
      int mid = (low + high) >>> 1;
      if (sortedOffsets.getInt(mid) < offset) {
        low = mid + 1;
      }
      else {
        high = mid;
      }
    }
    return low;
  }

  private SoftWrap createSoftWrap(SoftWrap lastSoftWrap,
                                  int minWrapOffset,
                                  int maxWrapOffset,
                                  boolean preferMinOffset,
                                  int nonWhitespaceStartOffset,
                                  float nonWhitespaceStartX) {
    int wrapOffset = minWrapOffset >= maxWrapOffset ? minWrapOffset : calcSoftWrapOffset(minWrapOffset, maxWrapOffset, preferMinOffset);
    int indentInColumns = 1;
    int indentInPixels = mySoftWrapWidth;
    if (myRelativeIndent >= 0) {
      if (lastSoftWrap == null) {
        if (nonWhitespaceStartOffset >= 0 && nonWhitespaceStartOffset < wrapOffset) {
          indentInColumns += myEditor.offsetToLogicalPosition(nonWhitespaceStartOffset).column;
          indentInPixels += (int)nonWhitespaceStartX;
        }
        indentInColumns += myRelativeIndent;
        indentInPixels += (int)(myRelativeIndent * myViewSnapshot.plainSpaceWidth());
      }
      else {
        indentInColumns = lastSoftWrap.getIndentInColumns();
        indentInPixels = lastSoftWrap.getIndentInPixels();
      }
    }
    SoftWrapImpl result = new SoftWrapImpl(
      new TextChangeImpl("\n" + StringUtil.repeatSymbol(' ', indentInColumns - 1), wrapOffset),
      indentInColumns,
      indentInPixels
    );
    myStorage.storeOrReplace(result);
    return result;
  }

  // the returned offset is in [minOffset; maxOffset], possibly in [minOffset-1; maxOffset] due to a surrogate pair
  private int calcSoftWrapOffset(int minOffset, int maxOffset, boolean preferMinOffset) {
    LineWrapPositionStrategy strategy = getLineWrapPositionStrategy();
    if (!myEditor.getStateSnapshot().isDefaultSoftWrapsCalculationDisabled()) {
      int position = findWrapPosition(myText, maxOffset, minOffset, strategy);
      if (position != -1) {
        return position;
      }
    }
    int wrapOffset = strategy.calculateWrapPosition(myEditor, minOffset - 1, maxOffset + 1, maxOffset + 1, false, true);
    if (wrapOffset < 0) return preferMinOffset ? minOffset : maxOffset;
    if (wrapOffset < minOffset) return minOffset;
    if (wrapOffset > maxOffset) return maxOffset;
    if (DocumentTextUtil.isInsideSurrogatePair(myDocument, wrapOffset)) {
      return wrapOffset - 1;
    }
    return wrapOffset;
  }

  private @NotNull LineWrapPositionStrategy getLineWrapPositionStrategy() {
    if (myLineWrapPositionStrategy == null) {
      myLineWrapPositionStrategy = LanguageLineWrapPositionStrategy.INSTANCE.forEditor(myEditor);
    }
    return myLineWrapPositionStrategy;
  }

  private void generateGridSoftWraps(CharacterGrid grid, int startOffset, int minEndOffset, int maxEndOffset) {
    int widthInColumns = grid.getColumns();
    int endOffset = maxEndOffset;
    var wrappedSoFar = 0;
    Boolean softWrappingAllowed = null;
    for (var it = grid.iterator(startOffset, maxEndOffset); !it.isAtEnd(); it.advance()) {
      var cellStartOffset = it.getCellStartOffset();
      var cellEndOffset = it.getCellEndOffset();
      var cellStartColumn = it.getCellStartColumn() - wrappedSoFar;
      var cellEndColumn = it.getCellEndColumn() - wrappedSoFar;
      if (it.isLineBreak()) {
        wrappedSoFar = 0;
        softWrappingAllowed = null;
        if (cellEndOffset > minEndOffset) {
          endOffset = cellEndOffset;
          break;
        }
      }
      else if (cellEndColumn > widthInColumns) {
        if (softWrappingAllowed == null) {
          softWrappingAllowed = getLineWrapPositionStrategy().isSoftWrappingAllowed(myEditor, cellStartOffset);
        }
        if (softWrappingAllowed) {
          wrappedSoFar += cellStartColumn;
          var softWrap = createGridSoftWrap(cellStartOffset);
          if (cellStartOffset > minEndOffset && myDataMapper.matchesOldSoftWrap(softWrap, myEvent.getLengthDiff())) {
            endOffset = cellStartOffset;
            break;
          }
        }
      }
    }
    myEvent.setActualEndOffset(endOffset);
  }

  private @NotNull SoftWrapImpl createGridSoftWrap(int offset) {
    var result = new SoftWrapImpl(new TextChangeImpl("\n", offset), 1, mySoftWrapWidth);
    myStorage.storeOrReplace(result);
    return result;
  }
}
