// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl.view;

import com.intellij.diagnostic.Dumpable;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.diagnostic.Attachment;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.editor.Caret;
import com.intellij.openapi.editor.CaretModel;
import com.intellij.openapi.editor.CustomFoldRegion;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.EditorSettings;
import com.intellij.openapi.editor.FoldRegion;
import com.intellij.openapi.editor.Inlay;
import com.intellij.openapi.editor.InlayModel;
import com.intellij.openapi.editor.ScrollingModel;
import com.intellij.openapi.editor.event.DocumentEvent;
import com.intellij.openapi.editor.ex.DocumentEx;
import com.intellij.openapi.editor.ex.DocumentText;
import com.intellij.openapi.editor.ex.DocumentTextUtil;
import com.intellij.openapi.editor.ex.FoldingListener;
import com.intellij.openapi.editor.ex.InlayModelEx;
import com.intellij.openapi.editor.ex.PrioritizedDocumentListener;
import com.intellij.openapi.editor.ex.util.EditorUtil;
import com.intellij.openapi.editor.impl.CaretImpl;
import com.intellij.openapi.editor.impl.CaretModelImpl;
import com.intellij.openapi.editor.impl.EditorDocumentPriorities;
import com.intellij.openapi.editor.impl.EditorImpl;
import com.intellij.openapi.editor.impl.FoldingModelInternal;
import com.intellij.openapi.editor.impl.SoftWrapModelImpl;
import com.intellij.openapi.editor.impl.softwrap.SoftWrapDrawingType;
import com.intellij.openapi.editor.impl.softwrap.SoftWrapEx;
import com.intellij.openapi.editor.impl.softwrap.mapping.IncrementalCacheUpdateEvent;
import com.intellij.openapi.editor.impl.softwrap.mapping.SoftWrapParsingListener;
import com.intellij.openapi.util.Ref;
import com.intellij.util.DocumentEventUtil;
import com.intellij.util.IntPair;
import com.intellij.util.ui.JBUI;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntList;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.TestOnly;
import org.jetbrains.annotations.VisibleForTesting;

import java.awt.Dimension;
import java.awt.Insets;
import java.util.ArrayList;
import java.util.List;
import java.util.ListIterator;
import java.util.stream.Stream;

/**
 * Calculates width (in pixels) of editor contents.
 */
final class EditorSizeManager implements PrioritizedDocumentListener, Disposable, FoldingListener, InlayModel.Listener, Dumpable {
  private static final Logger LOG = Logger.getInstance(EditorSizeManager.class);

  private static final int UNKNOWN_WIDTH = Integer.MAX_VALUE;

  /**
   * The number of pending text layouts at which the manager drops all estimated widths instead, see {@link #textLayoutPerformed}.
   */
  @VisibleForTesting
  static final int MAX_PENDING_LAYOUTS = 1000;

  /**
   * The maximum number of measurement passes in one size query, see {@link #getTextPreferredWidth()}.
   * The last pass marks the width as valid also after a change of the lines. So each size query ends with a valid width.
   * A line that changes during the last pass can then keep an unknown width.
   */
  private static final int MAX_WIDTH_PASSES = 3;

  private final EditorView myView;
  private final EditorImpl myEditor;
  private final DocumentEx myDocument;
  private final InlayModelEx myInlayModel;
  private final FoldingModelInternal myFoldingModel;
  private final CaretModel myCaretModel;
  private final SoftWrapModelImpl mySoftWrapModel;
  private final ScrollingModel myScrollingModel;

  private final IntList myLineWidths = new IntArrayList(); // cached widths of visual lines (in pixels)
                                                                  // negative value means an estimated (not precise) width
                                                                  // UNKNOWN_WIDTH(Integer.MAX_VALUE) means no value
  /**
   * The number of estimated widths in {@link #myLineWidths}. When it is 0, a text layout changes no cached width.
   * {@link #setLineWidth} and {@link #removeLineWidths} keep the number. A new line gets the width 0, which is not an estimated width.
   */
  private int myEstimatedWidthCount;
  private boolean myWidthIsValid = true;
  /**
   * The number of calls of {@link #invalidateWidth}. A measurement pass compares the number before and after the measurement.
   * A difference shows that some lines changed during the measurement.
   */
  private int myWidthInvalidationCount;
  private int myWidthInPixels;
  private @Nullable Dimension myCachedSizeForInlayBatch;
  private int myWidthDefiningLineNumber;
  private int myStartInvalidLine = Integer.MAX_VALUE;
  private int myEndInvalidLine;

  private int myMaxLineWithExtensionWidth;
  private int myWidestLineWithExtension;

  private int myDocumentChangeStartOffset;
  private int myDocumentChangeEndOffset;
  private int myFoldingChangeStartOffset = Integer.MAX_VALUE;
  private int myFoldingChangeEndOffset = Integer.MIN_VALUE;

  private int myVirtualPageHeight;

  private boolean myDuringDocumentUpdate;
  private boolean myDirty; // true if we cannot calculate preferred size now because soft wrap model was invalidated after editor
                           // became hidden. myLineWidths contents is irrelevant in such a state. Previously calculated preferred size
                           // is kept until soft wraps will be recalculated and size calculations will become possible
  private boolean myAfterLineEndInlayUpdated;

  /**
   * The new text layouts that the manager has not applied yet, see {@link #textLayoutPerformed}.
   */
  private final List<PendingLayout> myPendingLayouts = new ArrayList<>();
  private @Nullable DocumentText myDocumentTextBeforeChange; // the document text of the view snapshot during a document change, or null

  private boolean myWidestBlockInlayValid;
  private Inlay<?> myWidestBlockInlay;

  private final SoftWrapParsingListener mySoftWrapParsingListener = new SoftWrapParsingListener() {
    @Override
    public void onRegionReparseEnd(@NotNull IncrementalCacheUpdateEvent event) {
      onSoftWrapRecalculationEnd(event);
    }
  };

  EditorSizeManager(EditorView view) {
    myView = view;
    myEditor = view.getEditor();
    myDocument = view.getDocument();
    myInlayModel = view.getInlayModel();
    myFoldingModel = view.getFoldingModel();
    myCaretModel = view.getCaretModel();
    mySoftWrapModel = view.getSoftWrapModel();
    myScrollingModel = view.getScrollingModel();
    myDocument.addDocumentListener(this, this);
    myFoldingModel.addListener(this, this);
    mySoftWrapModel.addSoftWrapParsingListener(mySoftWrapParsingListener);
    myInlayModel.addListener(this, this);
  }

  @Override
  public void dispose() {
    mySoftWrapModel.removeSoftWrapParsingListener(mySoftWrapParsingListener);
    invalidateCachedBlockInlayWidth();
  }

  @Override
  public int getPriority() {
    return EditorDocumentPriorities.EDITOR_TEXT_WIDTH_CACHE;
  }

  @Override
  public void beforeDocumentChange(@NotNull DocumentEvent event) {
    assertValidState(); // should be called at the start, as it can initiate soft wrap calculations
    myAfterLineEndInlayUpdated = false;
    myDuringDocumentUpdate = true;
    myDocumentTextBeforeChange = myView.getPublishedSnapshot().document();
    if (myDocument.isInBulkUpdate()) {
      return;
    }
    final int offset = event.getOffset();
    // Although the result of getMoveOffset() can point to invalid offset when used from within beforeDocumentChange(),
    // the actual value is not used until doInvalidateRange() called from documentChanged().
    final int moveOffset = DocumentEventUtil.isMoveInsertion(event) ? event.getMoveOffset() : offset;
    final int length = event.getNewLength();
    myDocumentChangeStartOffset = Math.min(offset, moveOffset);
    myDocumentChangeEndOffset = Math.max(offset, moveOffset) + length;
  }

  @Override
  public void documentChanged(@NotNull DocumentEvent event) {
    myDuringDocumentUpdate = false;
    DocumentText documentTextBeforeChange = myDocumentTextBeforeChange;
    myDocumentTextBeforeChange = null;
    if (myDocument.isInBulkUpdate()) {
      return;
    }
    doInvalidateRange(myDocumentChangeStartOffset, myDocumentChangeEndOffset);
    movePendingLayouts(event, documentTextBeforeChange);
    if (myAfterLineEndInlayUpdated) {
      DocumentText document = myDocument.getDocumentText();
      int lineEndOffset = DocumentTextUtil.getLineEndOffsetAt(document, myDocumentChangeEndOffset);
      doInvalidateRange(lineEndOffset, lineEndOffset);
    }
    assertValidState();
  }

  @Override
  public void onFoldRegionStateChange(@NotNull FoldRegion region) {
    if (myDocument.isInBulkUpdate()) {
      return;
    }
    if (region.isValid()) {
      myFoldingChangeStartOffset = Math.min(myFoldingChangeStartOffset, region.getStartOffset());
      myFoldingChangeEndOffset = Math.max(myFoldingChangeEndOffset, region.getEndOffset());
    }
  }

  @Override
  public void beforeFoldRegionDisposed(@NotNull FoldRegion region) {
    if (!myDuringDocumentUpdate ||
        myDocument.isInBulkUpdate() ||
        !(region instanceof CustomFoldRegion)) {
      return;
    }
    myDocumentChangeStartOffset = Math.min(myDocumentChangeStartOffset, region.getStartOffset());
    myDocumentChangeEndOffset = Math.max(myDocumentChangeEndOffset, region.getEndOffset());
  }

  @Override
  public void onCustomFoldRegionPropertiesChange(@NotNull CustomFoldRegion region, int flags) {
    if ((flags & InlayModel.ChangeFlags.WIDTH_CHANGED) == 0 ||
        myDocument.isInBulkUpdate() ||
        checkDirty()) {
      return;
    }
    int startOffset = region.getStartOffset();
    if (myFoldingModel.getCollapsedRegionAtOffset(startOffset) != region) return;
    int visualLine = myView.offsetToVisualLine(startOffset, false);
    setLineWidth(visualLine, region.getWidthInPixels());
    invalidateWidth(visualLine, visualLine);
  }

  @Override
  public void onFoldProcessingEnd() {
    if (myDocument.isInBulkUpdate()) {
      return;
    }
    if (myFoldingChangeStartOffset <= myFoldingChangeEndOffset) {
      doInvalidateRange(myFoldingChangeStartOffset, myFoldingChangeEndOffset);
    }
    myFoldingChangeStartOffset = Integer.MAX_VALUE;
    myFoldingChangeEndOffset = Integer.MIN_VALUE;
    invalidateCachedBlockInlayWidth();
    assertValidState();
  }

  @Override
  public void onAdded(@NotNull Inlay<?> inlay) {
    if (myDocument.isInBulkUpdate() || myInlayModel.isInBatchMode()) {
      return;
    }
    if (inlay.getPlacement() == Inlay.Placement.INLINE ||
        inlay.getPlacement() == Inlay.Placement.AFTER_LINE_END) {
      onLineInlayUpdate(inlay);
    }
    else if (myWidestBlockInlayValid &&
             inlay.getWidthInPixels() > getCachedWidestBlockInlayWidth() &&
             !EditorUtil.isInlayFolded(inlay)) {
      myWidestBlockInlay = inlay;
    }
  }

  @Override
  public void onRemoved(@NotNull Inlay<?> inlay) {
    if (myDocument.isInBulkUpdate() || myInlayModel.isInBatchMode()) {
      return;
    }
    if (inlay.getPlacement() == Inlay.Placement.INLINE || inlay.getPlacement() == Inlay.Placement.AFTER_LINE_END) {
      onLineInlayUpdate(inlay);
    }
    else if (inlay == myWidestBlockInlay) {
      invalidateCachedBlockInlayWidth();
    }
  }

  @Override
  public void onUpdated(@NotNull Inlay<?> inlay, int changeFlags) {
    if (myDocument.isInBulkUpdate() ||
        myInlayModel.isInBatchMode() ||
        (changeFlags & InlayModel.ChangeFlags.WIDTH_CHANGED) == 0) {
      return;
    }
    if (inlay.getPlacement() == Inlay.Placement.INLINE || inlay.getPlacement() == Inlay.Placement.AFTER_LINE_END) {
      onLineInlayUpdate(inlay);
    }
    else if (myWidestBlockInlayValid &&
             (inlay == myWidestBlockInlay ||
              inlay.getWidthInPixels() > getCachedWidestBlockInlayWidth() && !EditorUtil.isInlayFolded(inlay))) {
      if (inlay == myWidestBlockInlay) {
        invalidateCachedBlockInlayWidth();
      }
      else {
        myWidestBlockInlay = inlay;
      }
    }
  }

  @Override
  public void onBatchModeStart(@NotNull Editor editor) {
    if (myDocument.isInBulkUpdate() || myCachedSizeForInlayBatch != null) {
      return;
    }
    getPreferredSize(); // make sure size is calculated (in case it will be required while batch mode is active)
  }

  @Override
  public void onBatchModeFinish(@NotNull Editor editor) {
    if (myDocument.isInBulkUpdate()) {
      return;
    }
    reset();
  }

  private void onLineInlayUpdate(@NotNull Inlay<?> inlay) {
    if (myDuringDocumentUpdate) {
      if (inlay.getPlacement() == Inlay.Placement.AFTER_LINE_END) {
        myAfterLineEndInlayUpdated = true;
      }
      return;
    }
    int offset = inlay.getOffset();
    if (inlay.getPlacement() == Inlay.Placement.AFTER_LINE_END) {
      DocumentText document = myDocument.getDocumentText();
      offset = DocumentTextUtil.getLineEndOffsetAt(document, offset);
    }
    doInvalidateRange(offset, offset);
  }

  private void onSoftWrapRecalculationEnd(IncrementalCacheUpdateEvent event) {
    if (myDocument.isInBulkUpdate()) {
      return;
    }
    boolean invalidate = true;
    if (myFoldingModel.isInBatchFoldingOperation()) {
      myFoldingChangeStartOffset = Math.min(myFoldingChangeStartOffset, event.getStartOffset());
      myFoldingChangeEndOffset = Math.max(myFoldingChangeEndOffset, event.getActualEndOffset());
      invalidate = false;
    }
    if (myDuringDocumentUpdate) {
      myDocumentChangeStartOffset = Math.min(myDocumentChangeStartOffset, event.getStartOffset());
      myDocumentChangeEndOffset = Math.max(myDocumentChangeEndOffset, event.getActualEndOffset());
      invalidate = false;
    }
    if (invalidate) {
      doInvalidateRange(event.getStartOffset(), event.getActualEndOffset());
    }
  }

  @NotNull
  Dimension getPreferredSize() {
    if (myInlayModel.isInBatchMode() && myCachedSizeForInlayBatch != null) {
      return new Dimension(myCachedSizeForInlayBatch);
    }
    Insets insets = myView.getInsets();
    int widthWithoutCaret = getTextPreferredWidth() + insets.left;
    int width = widthWithoutCaret;
    if (!myDocument.isInBulkUpdate() &&
        !myInlayModel.isInBatchMode() &&
        !myEditor.isRightAligned() &&
        myEditor.getSettings().isVirtualSpace()) {
      int caretMaxX = (isIteratingOverCarets() ? Stream.of(myCaretModel.getCurrentCaret()) : myCaretModel.getAllCarets().stream())
        .filter(caret -> caret.isUpToDate() && ((CaretImpl)caret).isInVirtualSpace())
        .mapToInt(c -> (int)myView.visualPositionToXY(c.getVisualPosition()).getX())
        .max().orElse(0);
      width = Math.max(width, caretMaxX);
    }
    width = Math.max(width, insets.left + getMaximumVisibleBlockInlayWidth());
    if (shouldRespectAdditionalColumns(widthWithoutCaret)) {
      //noinspection lossy-conversions
      width += myEditor.getSettings().getAdditionalColumnsCount() * myView.getPlainSpaceWidth();
    }
    return new Dimension(width + insets.right, getPreferredHeight());
  }

  void runWithCachedSizeDuringInlayBatch(@NotNull Runnable operation) {
    if (myDocument.isInBulkUpdate() || myInlayModel.isInBatchMode() || myCachedSizeForInlayBatch != null) {
      operation.run();
      return;
    }
    myCachedSizeForInlayBatch = getPreferredSize();
    try {
      operation.run();
    }
    finally {
      myCachedSizeForInlayBatch = null;
    }
  }

  // Returns preferred width of the lines in range.
  // This method is currently used only with "idea.true.smooth.scrolling" experimental option.
  // We may unite the code with the getPreferredSize() method.
  int getPreferredWidth(int beginLine, int endLine) {
    Insets insets = myView.getInsets();
    int widthWithoutCaret = getTextPreferredWidthWithoutCaret(beginLine, endLine) + insets.left;
    int width = widthWithoutCaret;
    if (!myDocument.isInBulkUpdate() && !myInlayModel.isInBatchMode() && !myEditor.isRightAligned()) {
      int caretMaxX = (isIteratingOverCarets() ? Stream.of(myCaretModel.getCurrentCaret()) : myCaretModel.getAllCarets().stream())
        .filter(Caret::isUpToDate)
        .filter(caret -> caret.getVisualPosition().line >= beginLine && caret.getVisualPosition().line < endLine)
        .mapToInt(c -> (int)myView.visualPositionToXY(c.getVisualPosition()).getX())
        .max().orElse(0);
      width = Math.max(width, caretMaxX);
    }
    if (shouldRespectAdditionalColumns(widthWithoutCaret)) {
      //noinspection lossy-conversions
      width += myEditor.getSettings().getAdditionalColumnsCount() * myView.getPlainSpaceWidth();
    }
    return width + insets.right;
  }

  int getPreferredHeight() {
    int lineHeight = myView.getLineHeight();
    if (myEditor.isOneLineMode()) {
      return lineHeight;
    }
    int size = myView.visualLineToY(myView.getVisibleLineCount());
    EditorSettings settings = myEditor.getSettings();
    if (settings.isAdditionalPageAtBottom()) {
      int visibleAreaHeight = myScrollingModel.getVisibleArea().height;
      // There is a possible case that user with 'show additional page at bottom' scrolls to that virtual page; switched to another
      // editor (another tab); and then returns to the previously used editor (the one scrolled to virtual page). We want to preserve
      // correct view size then because viewport position is set to the end of the original text otherwise.
      if (visibleAreaHeight > 0 || myVirtualPageHeight <= 0) {
        myVirtualPageHeight = Math.max(visibleAreaHeight - 2 * lineHeight, lineHeight);
      }
      size += Math.max(myVirtualPageHeight, 0);
    }
    else {
      size += settings.getAdditionalLinesCount() * lineHeight;
    }
    Insets insets = myEditor.getShouldIgnoreViewportInsets() ? JBUI.emptyInsets() : myView.getInsets();
    return size + insets.top + insets.bottom + myEditor.getAdditionalSizeForMeasure();
  }

  private boolean shouldRespectAdditionalColumns(int widthWithoutCaret) {
    return !mySoftWrapModel.isSoftWrappingEnabled()
           || mySoftWrapModel.isRespectAdditionalColumns()
           || widthWithoutCaret > myScrollingModel.getVisibleArea().getWidth();
  }

  /**
   * Measures the changed lines in passes until the stored maximum width is valid.
   * A text layout or a soft wrap recalculation during a pass can change more lines.
   * Then the pass keeps the width invalid, and the next pass measures the changed lines again.
   */
  private int getTextPreferredWidth() {
    applyPendingLayouts();
    for (int pass = 1; !myWidthIsValid && pass <= MAX_WIDTH_PASSES; pass++) {
      assert !myDocument.isInBulkUpdate();
      assert !myInlayModel.isInBatchMode();
      int invalidationCount = myWidthInvalidationCount;
      var grid = myEditor.getCharacterGrid();
      var columns = grid == null ? 0 : grid.getColumns();
      if (columns > 0 && mySoftWrapModel.isSoftWrappingEnabled()) {
        myWidthInPixels = (int)Math.ceil(columns * grid.getCharWidth());
        myWidthDefiningLineNumber = 0; // not used anyway
      }
      else {
        boolean needFullScan = true;
        if (myStartInvalidLine <= myEndInvalidLine && (myStartInvalidLine > 0 || myEndInvalidLine < myView.getVisibleLineCount() - 1)) {
          IntPair pair = calculateTextPreferredWidth(myStartInvalidLine, myEndInvalidLine);
          needFullScan = pair.first < myWidthInPixels &&
                         myStartInvalidLine <= myWidthDefiningLineNumber &&
                         myWidthDefiningLineNumber <= myEndInvalidLine;
          if (pair.first >= myWidthInPixels) {
            myWidthInPixels = pair.first;
            myWidthDefiningLineNumber = pair.second;
          }
        }
        if (needFullScan) {
          IntPair pair = calculateTextPreferredWidth(0, Integer.MAX_VALUE);
          myWidthInPixels = pair.first;
          myWidthDefiningLineNumber = pair.second;
        }
      }
      applyPendingLayouts();
      if (myWidthInvalidationCount == invalidationCount || pass == MAX_WIDTH_PASSES) {
        myWidthIsValid = true;
        myStartInvalidLine = Integer.MAX_VALUE;
        myEndInvalidLine = 0;
      }
    }
    validateMaxLineWithExtension();
    return Math.max(myWidthInPixels, myMaxLineWithExtensionWidth);
  }

  // This method is currently used only with "idea.true.smooth.scrolling" experimental option.
  // We may optimize this computation by caching results and performing incremental updates.
  private int getTextPreferredWidthWithoutCaret(int beginLine, int endLine) {
    applyPendingLayouts();
    if (!myWidthIsValid) {
      assert !myDocument.isInBulkUpdate();
      assert !myInlayModel.isInBatchMode();
      calculateTextPreferredWidth(0, Integer.MAX_VALUE);
    }
    int maxWidth = beginLine == 0 && endLine == 0 ? (int)myView.getPrefixTextWidthInPixels() : 0;
    for (int i = beginLine; i < endLine && i < myLineWidths.size(); i++) {
      maxWidth = Math.max(maxWidth, Math.abs(myLineWidths.getInt(i)));
    }
    validateMaxLineWithExtension();
    return Math.max(maxWidth, myMaxLineWithExtensionWidth);
  }

  private void validateMaxLineWithExtension() {
    if (myMaxLineWithExtensionWidth > 0) {
      boolean hasNoExtensions = myEditor.processLineExtensions(myWidestLineWithExtension, _ -> false);
      if (hasNoExtensions) {
        myMaxLineWithExtensionWidth = 0;
      }
    }
  }

  // first number is the width, second number is the largest visual line number
  private IntPair calculateTextPreferredWidth(int startVisualLine, int endVisualLine) {
    if (checkDirty()) {
      return new IntPair(1, 0);
    }
    assertValidState();
    DocumentText document = myDocument.getDocumentText();
    int maxWidth = 0;
    int largestLineNumber = 0;
    int caretVisualLine = myCaretModel.getVisualPosition().line;
    // The cached widths up to the first line to measure need no iterator. The iterator starts at that line.
    int firstLineToMeasure = startVisualLine;
    if (shouldUseLineWidthCache()) {
      for (; firstLineToMeasure < myLineWidths.size(); firstLineToMeasure++) {
        int width = getCachedLineWidth(firstLineToMeasure, firstLineToMeasure != caretVisualLine);
        if (width == UNKNOWN_WIDTH) {
          break;
        }
        if (width > maxWidth) {
          maxWidth = width;
          largestLineNumber = firstLineToMeasure;
        }
        if (firstLineToMeasure >= endVisualLine) {
          return new IntPair(maxWidth, largestLineNumber);
        }
      }
    }
    VisualLinesIterator iterator = new VisualLinesIterator(document, myView, firstLineToMeasure);
    while (!iterator.atEnd()) {
      int visualLine = iterator.getVisualLine();
      int width = getVisualLineWidth(iterator, visualLine != caretVisualLine);
      if (width > maxWidth) {
        maxWidth = width;
        largestLineNumber = visualLine;
      }
      if (visualLine >= endVisualLine) break;
      iterator.advance();
    }
    return new IntPair(maxWidth, largestLineNumber);
  }

  /**
   * Returns the width of the visual line of {@code visualLinesIterator}.
   * With {@code allowQuickCalculation}, the width can be an estimate. Otherwise, it is exact.
   * An exact width that replaces a different estimated width invalidates the stored maximum width.
   */
  int getVisualLineWidth(VisualLinesIterator visualLinesIterator, boolean allowQuickCalculation) {
    assert !visualLinesIterator.atEnd();
    int visualLine = visualLinesIterator.getVisualLine();
    boolean useCache = shouldUseLineWidthCache();
    int cached = useCache ? getCachedLineWidth(visualLine, allowQuickCalculation) : UNKNOWN_WIDTH;
    if (cached != UNKNOWN_WIDTH) {
      return cached;
    }
    Ref<Boolean> evaluatedQuick = Ref.create(Boolean.FALSE);
    DocumentText document = myDocument.getDocumentText();
    int width = calculateLineWidth(
      document,
      visualLinesIterator,
      allowQuickCalculation ? () -> evaluatedQuick.set(Boolean.TRUE) : null
    );
    if (useCache) {
      int oldWidth = myLineWidths.getInt(visualLine);
      setLineWidth(visualLine, evaluatedQuick.get() ? -width : width);
      if (oldWidth < 0 && -oldWidth != width) {
        invalidateWidth(visualLine, visualLine);
      }
    }
    return width;
  }

  /**
   * Gives the cached width of the visual line {@code visualLine}, or {@link #UNKNOWN_WIDTH} when the cache has no width to use.
   * The cache gives an estimated width only when {@code allowQuickCalculation} is true.
   */
  private int getCachedLineWidth(int visualLine, boolean allowQuickCalculation) {
    int cached = myLineWidths.getInt(visualLine);
    if (cached == UNKNOWN_WIDTH || cached < 0 && !allowQuickCalculation) {
      return UNKNOWN_WIDTH;
    }
    return Math.abs(cached);
  }

  /**
   * Stores {@code width} as the cached width of the visual line {@code visualLine}. A negative width is an estimated width.
   */
  private void setLineWidth(int visualLine, int width) {
    int oldWidth = myLineWidths.set(visualLine, width);
    if (oldWidth < 0) {
      myEstimatedWidthCount--;
    }
    if (width < 0) {
      myEstimatedWidthCount++;
    }
  }

  /**
   * Removes the cached widths of the visual lines from {@code fromVisualLine}, inclusive, to {@code toVisualLine}, exclusive.
   */
  private void removeLineWidths(int fromVisualLine, int toVisualLine) {
    for (int i = fromVisualLine; i < toVisualLine; i++) {
      if (myLineWidths.getInt(i) < 0) {
        myEstimatedWidthCount--;
      }
    }
    myLineWidths.removeElements(fromVisualLine, toVisualLine);
  }

  private int calculateLineWidth(@NotNull DocumentText document, @NotNull VisualLinesIterator iterator, @Nullable Runnable quickEvaluationListener) {
    CustomFoldRegion customFoldRegion = iterator.getCustomFoldRegion();
    if (customFoldRegion != null) {
      return customFoldRegion.getWidthInPixels();
    }
    int visualLine = iterator.getVisualLine();
    FoldRegion[] topLevelRegions = myFoldingModel.fetchTopLevel();
    if (quickEvaluationListener != null &&
        (topLevelRegions == null || topLevelRegions.length == 0) &&
        mySoftWrapModel.getRegisteredSoftWraps().isEmpty() &&
        (document.lineCount() == 0 || !myView.getTextLayoutCache().hasCachedLayoutFor(visualLine)) &&
        !myInlayModel.hasInlineElements() &&
        !myInlayModel.hasAfterLineEndElements() &&
        (visualLine > 0 || myView.getPrefixTextWidthInPixels() == 0)) {
      // fast path - speeds up editor opening
      quickEvaluationListener.run();
      int logicalColumn = myView.offsetToLogicalColumn(
        visualLine,
        document.lineEndOffset(visualLine) - document.lineStartOffset(visualLine)
      );
      return (int)(logicalColumn * myView.getMaxCharWidth());
    }
    float x = visualLine == 0 ? myView.getPrefixTextWidthInPixels() : 0;
    int maxOffset = iterator.getVisualLineStartOffset();
    int leftInset = myView.getInsets().left;
    EditorViewSnapshot viewSnapshot = myView.getSnapshotForTextLayout();
    var fragments = VisualLineFragmentsIterator.create(
      myView,
      viewSnapshot,
      iterator,
      quickEvaluationListener
    );
    for (var fragment : fragments) {
      x = fragment.getEndX() - leftInset;
      maxOffset = Math.max(maxOffset, fragment.getMaxOffset());
    }
    SoftWrapEx lineEndWrap = mySoftWrapModel.getSoftWrapEx(maxOffset);
    if (lineEndWrap != null && lineEndWrap.isPaintable()) {
      x += mySoftWrapModel.getMinDrawingWidthInPixels(SoftWrapDrawingType.BEFORE_SOFT_WRAP_LINE_FEED);
    }
    else {
      List<Inlay<?>> inlays = myInlayModel.getAfterLineEndElementsForLogicalLine(iterator.getEndLogicalLine());
      if (!inlays.isEmpty()) {
        x += myView.getPlainSpaceWidth();
        for (Inlay<?> inlay : inlays) {
          x += inlay.getWidthInPixels();
        }
      }
    }
    return (int)x;
  }

  void reset() {
    assert !myDocument.isInBulkUpdate();
    assert !myInlayModel.isInBatchMode();
    myPendingLayouts.clear();
    doInvalidateRange(0, myDocument.getTextLength());
    invalidateCachedBlockInlayWidth();
  }

  void invalidateRange(int startOffset, int endOffset) {
    if (myDocument.isInBulkUpdate() || myInlayModel.isInBatchMode()) return;
    if (myDuringDocumentUpdate) {
      myDocumentChangeStartOffset = Math.min(myDocumentChangeStartOffset, startOffset);
      myDocumentChangeEndOffset = Math.max(myDocumentChangeEndOffset, endOffset);
    }
    else if (myFoldingChangeEndOffset != Integer.MIN_VALUE) {
      // during batch folding processing we delay invalidation requests, as we cannot perform coordinate conversions immediately
      myFoldingChangeStartOffset = Math.min(myFoldingChangeStartOffset, startOffset);
      myFoldingChangeEndOffset = Math.max(myFoldingChangeEndOffset, endOffset);
    }
    else {
      doInvalidateRange(startOffset, endOffset);
    }
  }

  /**
   * Tells whether the widths of the visual lines go to the cache and come from it.
   * A sticky layout measures the text at the editor font size, so its widths do not describe the lines of the editor,
   * see {@link EditorView#isStickyLayout()}.
   */
  private boolean shouldUseLineWidthCache() {
    if (myView.getEditor().isPurePaintingMode() || myView.isStickyLayout()) {
      return false;
    }
    if (myFoldingModel.isFoldingEnabled()) {
      return true;
    }
    myFoldingModel.setFoldingEnabled(true);
    FoldRegion[] regions;
    try {
      regions = myFoldingModel.fetchTopLevel();
    }
    finally {
      myFoldingModel.setFoldingEnabled(false);
    }
    return regions == null || regions.length == 0;
  }

  private void doInvalidateRange(int startOffset, int endOffset) {
    if (checkDirty()) {
      return;
    }
    int startVisualLine = myView.offsetToVisualLine(startOffset, false);
    int endVisualLine = myView.offsetToVisualLine(endOffset, true);
    if (startVisualLine > endVisualLine) {
      // If startOffset == endOffset and there's a soft-wrap at this offset, startVisualLine > endVisualLine.
      // In this case, we need to invalidate both of the visual lines.
      int swap = startVisualLine;
      startVisualLine = endVisualLine;
      endVisualLine = swap;
    }
    int lineDiff = myView.getVisibleLineCount() - myLineWidths.size();
    int oldEndVisualLine = endVisualLine - lineDiff;
    if (oldEndVisualLine >= startVisualLine) {
      shiftLineNumbers(startVisualLine, oldEndVisualLine, lineDiff);
      invalidateWidth(startVisualLine, endVisualLine);
    }
    else {
      invalidateWidth(0, Integer.MAX_VALUE);
    }
    if (lineDiff > 0) {
      int[] newEntries = new int[lineDiff];
      myLineWidths.addAll(startVisualLine, IntArrayList.wrap(newEntries));
    }
    else if (lineDiff < 0) {
      removeLineWidths(startVisualLine, startVisualLine - lineDiff);
    }
    for (int i = startVisualLine; i <= endVisualLine && i < myLineWidths.size(); i++) {
      setLineWidth(i, UNKNOWN_WIDTH);
    }
  }

  int getMaxLineWithExtensionWidth() {
    return myMaxLineWithExtensionWidth;
  }

  void setMaxLineWithExtensionWidth(int lineNumber, int width) {
    myWidestLineWithExtension = lineNumber;
    myMaxLineWithExtensionWidth = width;
  }

  private int getMaximumVisibleBlockInlayWidth() {
    if (!myWidestBlockInlayValid) {
      myWidestBlockInlayValid = true;
      myWidestBlockInlay = myInlayModel.getWidestVisibleBlockInlay();
    }
    return getCachedWidestBlockInlayWidth();
  }

  private int getCachedWidestBlockInlayWidth() {
    return myWidestBlockInlay == null ? 0 : myWidestBlockInlay.getWidthInPixels();
  }

  private void invalidateCachedBlockInlayWidth() {
    myWidestBlockInlayValid = false;
    myWidestBlockInlay = null;
  }

  /**
   * Takes the new layout of the text from {@code startOffset} to {@code endOffset} of {@code document}.
   * {@code document} is the document text of the view snapshot.
   * The manager applies the layout at the next size query, so a paint and a document listener can call it.
   */
  void textLayoutPerformed(DocumentText document, int startOffset, int endOffset) {
    assert 0 <= startOffset && startOffset < endOffset && endOffset <= document.length()
      : "startOffset=" + startOffset + ", endOffset=" + endOffset;
    if (myDocument.isInBulkUpdate() || myInlayModel.isInBatchMode() || myEstimatedWidthCount == 0) {
      return;
    }
    if (myPendingLayouts.size() >= MAX_PENDING_LAYOUTS) {
      dropEstimatedWidths();
      return;
    }
    if (myPendingLayouts.isEmpty()) {
      myEditor.getContentComponent().revalidate();
    }
    myPendingLayouts.add(new PendingLayout(document, startOffset, endOffset));
  }

  /**
   * Drops the pending text layouts and all estimated widths. It maps no offset, so a document listener can call it.
   */
  private void dropEstimatedWidths() {
    myPendingLayouts.clear();
    for (int i = 0; i < myLineWidths.size(); i++) {
      if (myLineWidths.getInt(i) < 0) {
        setLineWidth(i, UNKNOWN_WIDTH);
      }
    }
    invalidateWidth(0, Integer.MAX_VALUE);
    myEditor.getContentComponent().revalidate();
  }

  /**
   * Applies the pending text layouts of the current document text. A layout of an older document text goes away.
   * The layouts wait during a document change until the manager takes the change, because the line widths still have the old lines.
   * They also wait during a bulk update, an inlay batch and a batch folding operation.
   */
  private void applyPendingLayouts() {
    if (myPendingLayouts.isEmpty() ||
        myDuringDocumentUpdate ||
        myDocument.isInBulkUpdate() ||
        myInlayModel.isInBatchMode() ||
        myFoldingModel.isInBatchFoldingOperation()) {
      return;
    }
    DocumentText document = myView.getPublishedSnapshot().document();
    List<PendingLayout> layouts = new ArrayList<>(myPendingLayouts);
    myPendingLayouts.clear();
    for (PendingLayout layout : layouts) {
      if (layout.document() == document) {
        int startOffset = layout.startOffset();
        onTextLayoutPerformed(document.lineNumber(startOffset), startOffset, layout.endOffset());
      }
    }
  }

  /**
   * Moves the pending text layouts of {@code oldDocument}, the document text before {@code event}, to the document text after it.
   * A layout of a changed text goes away, because the change drops the widths of its lines.
   * A layout of the text after the change stays as it is. A layout of an older text goes away, because its offsets are out of date.
   */
  private void movePendingLayouts(DocumentEvent event, @Nullable DocumentText oldDocument) {
    DocumentText document = myView.getPublishedSnapshot().document();
    int changeStart = event.getOffset();
    int changeEnd = changeStart + event.getOldLength();
    int shift = event.getNewLength() - event.getOldLength();
    for (ListIterator<PendingLayout> it = myPendingLayouts.listIterator(); it.hasNext(); ) {
      PendingLayout layout = it.next();
      if (layout.document() == document) {
        continue;
      }
      if (layout.document() != oldDocument) {
        it.remove();
      } else if (layout.endOffset() <= changeStart) {
        it.set(new PendingLayout(document, layout.startOffset(), layout.endOffset()));
      } else if (layout.startOffset() >= changeEnd) {
        it.set(new PendingLayout(document, layout.startOffset() + shift, layout.endOffset() + shift));
      } else {
        it.remove();
      }
    }
  }

  private void onTextLayoutPerformed(int logicalLine, int startOffset, int endOffset) {
    if (checkDirty() || myEstimatedWidthCount == 0) {
      return;
    }
    boolean purePaintingMode = myEditor.isPurePaintingMode();
    boolean foldingEnabled = myFoldingModel.isFoldingEnabled();
    myEditor.setPurePaintingMode(false);
    myFoldingModel.setFoldingEnabled(true);
    try {
      int startVisualLine;
      int endVisualLine;
      if (isOnLine(logicalLine, startOffset, endOffset)) {
        startVisualLine = myView.offsetToVisualLine(startOffset, logicalLine, false);
        endVisualLine = myView.offsetToVisualLine(endOffset, logicalLine, true);
      }
      else {
        startVisualLine = myView.offsetToVisualLine(startOffset, false);
        endVisualLine = myView.offsetToVisualLine(endOffset, true);
      }
      boolean sizeInvalidated = false;
      for (int i = startVisualLine; i <= endVisualLine; i++) {
        if (myLineWidths.getInt(i) < 0) {
          setLineWidth(i, UNKNOWN_WIDTH);
          sizeInvalidated = true;
        }
      }
      if (sizeInvalidated) {
        invalidateWidth(startVisualLine, endVisualLine);
      }
    }
    finally {
      myEditor.setPurePaintingMode(purePaintingMode);
      myFoldingModel.setFoldingEnabled(foldingEnabled);
    }
  }

  /**
   * Says whether the text from {@code startOffset} to {@code endOffset} is on the logical line {@code logicalLine}
   * of the current document text.
   */
  private boolean isOnLine(int logicalLine, int startOffset, int endOffset) {
    DocumentText document = myDocument.getDocumentText();
    return logicalLine >= 0 &&
           logicalLine < document.lineCount() &&
           document.lineStartOffset(logicalLine) <= startOffset &&
           endOffset <= document.lineEndOffset(logicalLine);
  }

  /**
   * Marks the visual lines from {@code startVisualLine} to {@code endVisualLine}, both inclusive, as changed.
   * Give the numbers of the lines after the change.
   */
  private void invalidateWidth(int startVisualLine, int endVisualLine) {
    myWidthIsValid = false;
    myWidthInvalidationCount++;
    myStartInvalidLine = Math.min(myStartInvalidLine, startVisualLine);
    myEndInvalidLine = Math.max(myEndInvalidLine, endVisualLine);
  }

  /**
   * Moves the stored line numbers to the numbering after a change that replaces the visual lines
   * from {@code startVisualLine} to {@code oldEndVisualLine}, both inclusive, and adds {@code lineDiff} lines.
   * A line after the replaced lines moves by {@code lineDiff}.
   * A replaced line moves to {@code startVisualLine}, so it stays in the changed range.
   */
  private void shiftLineNumbers(int startVisualLine, int oldEndVisualLine, int lineDiff) {
    if (lineDiff == 0) {
      return;
    }
    myWidthDefiningLineNumber = shiftLineNumber(myWidthDefiningLineNumber, startVisualLine, oldEndVisualLine, lineDiff);
    if (myStartInvalidLine <= myEndInvalidLine) {
      myStartInvalidLine = shiftLineNumber(myStartInvalidLine, startVisualLine, oldEndVisualLine, lineDiff);
      if (myEndInvalidLine != Integer.MAX_VALUE) {
        myEndInvalidLine = shiftLineNumber(myEndInvalidLine, startVisualLine, oldEndVisualLine, lineDiff);
      }
    }
  }

  private static int shiftLineNumber(int visualLine, int startVisualLine, int oldEndVisualLine, int lineDiff) {
    if (visualLine > oldEndVisualLine) {
      return visualLine + lineDiff;
    }
    return Math.min(visualLine, startVisualLine);
  }

  private boolean checkDirty() {
    if (mySoftWrapModel.isDirty()) {
      myDirty = true;
      return true;
    }
    if (myDirty) {
      int visibleLineCount = myView.getVisibleLineCount();
      int lineDiff = visibleLineCount - myLineWidths.size();
      if (lineDiff > 0) {
        myLineWidths.addAll(IntArrayList.wrap(new int[lineDiff]));
      }
      else if (lineDiff < 0) {
        removeLineWidths(visibleLineCount, visibleLineCount - lineDiff);
      }
      for (int i = 0; i < visibleLineCount; i++) {
        setLineWidth(i, UNKNOWN_WIDTH);
      }
      invalidateWidth(0, Integer.MAX_VALUE);
      myDirty = false;
    }
    return false;
  }

  @Override
  public @NotNull String dumpState() {
    return "[cached width: " + myWidthInPixels +
           ", longest visual line: " + myWidthDefiningLineNumber +
           ", cached width is valid: " + myWidthIsValid +
           ", widest block inlay: " + myWidestBlockInlay +
           ", widest block inlay is valid: " + myWidestBlockInlayValid +
           ", invalid visual lines: [" + myStartInvalidLine + ", " + myEndInvalidLine + "]" +
           ", max line with extension width: " + myMaxLineWithExtensionWidth +
           ", estimated widths: " + myEstimatedWidthCount +
           ", pending layouts: " + myPendingLayouts.size() +
           ", line widths: " + myLineWidths + "]";
  }

  private void assertValidState() {
    if (myDocument.isInBulkUpdate() || myInlayModel.isInBatchMode() || myDirty) {
      return;
    }
    DocumentText document = myDocument.getDocumentText();
    // 'getVisibleLineCount' should be called before accessing 'myLineWidths', as it can trigger soft wrap calculations
    if (myView.getVisibleLineCount(document) != myLineWidths.size()) {
      LOG.error("Inconsistent state", new Attachment("editor.txt", myEditor.dumpState()));
      reset();
      assert myView.getVisibleLineCount(document) == myLineWidths.size();
    }
  }

  private void assertCorrectCachedWidths() {
    if (myDocument.isInBulkUpdate() || myInlayModel.isInBatchMode() || myDirty) {
      return;
    }
    for (int visualLine = 0; visualLine < myLineWidths.size(); visualLine++) {
      int cachedWidth = myLineWidths.getInt(visualLine);
      if (cachedWidth < 0 || cachedWidth == UNKNOWN_WIDTH) {
        continue;
      }
      Ref<Boolean> quickEvaluation = new Ref<>();
      DocumentText document = myDocument.getDocumentText();
      int actualWidth = calculateLineWidth(
        document,
        new VisualLinesIterator(document, myView, visualLine),
        () -> quickEvaluation.set(Boolean.TRUE)
      );
      assert !quickEvaluation.isNull() || actualWidth == cachedWidth :
        "Wrong cached width for visual line " + visualLine + ", cached: " + cachedWidth + ", actual: " + actualWidth;
    }
  }

  private boolean isIteratingOverCarets() {
    return (myCaretModel instanceof CaretModelImpl impl) && impl.isIteratingOverCarets();
  }

  private void assertCorrectEstimatedWidthCount() {
    int count = 0;
    for (int visualLine = 0; visualLine < myLineWidths.size(); visualLine++) {
      if (myLineWidths.getInt(visualLine) < 0) {
        count++;
      }
    }
    assert count == myEstimatedWidthCount : "Wrong count of estimated widths, kept: " + myEstimatedWidthCount + ", actual: " + count;
  }

  /**
   * Checks the stored maximum width while it is valid. Then no cached width is unknown,
   * the stored maximum is the maximum of the cached widths, and the longest visual line has that width.
   * <p>
   * The check skips an editor with a character grid, because such an editor can take its width from the grid.
   * The check expects that each size query used the line width cache. A query without the cache, for example with disabled folding
   * and some fold regions, leaves unknown widths while the width is valid. The check then fails.
   */
  private void assertCorrectStoredMaximum() {
    if (!myWidthIsValid ||
        myDocument.isInBulkUpdate() ||
        myInlayModel.isInBatchMode() ||
        myDirty ||
        mySoftWrapModel.isDirty() ||
        myEditor.getCharacterGrid() != null ||
        !shouldUseLineWidthCache()) {
      return;
    }
    int maxWidth = 0;
    for (int visualLine = 0; visualLine < myLineWidths.size(); visualLine++) {
      int cachedWidth = myLineWidths.getInt(visualLine);
      assert cachedWidth != UNKNOWN_WIDTH :
        "Unknown width of visual line " + visualLine + " while the stored maximum width is valid, state: " + dumpState();
      maxWidth = Math.max(maxWidth, Math.abs(cachedWidth));
    }
    assert maxWidth == myWidthInPixels :
      "Wrong stored maximum width, stored: " + myWidthInPixels + ", maximum of the cached widths: " + maxWidth + ", state: " + dumpState();
    assert 0 <= myWidthDefiningLineNumber &&
           myWidthDefiningLineNumber < myLineWidths.size() &&
           Math.abs(myLineWidths.getInt(myWidthDefiningLineNumber)) == myWidthInPixels :
      "Wrong longest visual line " + myWidthDefiningLineNumber + " for the stored maximum width " + myWidthInPixels +
      ", state: " + dumpState();
  }

  @TestOnly
  void validateState() {
    assertValidState();
    assertCorrectCachedWidths();
    assertCorrectEstimatedWidthCount();
    assertCorrectStoredMaximum();
  }

  /**
   * A new text layout that the manager applies at the next size query. Thread-safe.
   *
   * @param document    the document text of the view snapshot of the layout
   * @param startOffset the start of the laid out text in {@code document}
   * @param endOffset   the end of the laid out text in {@code document}
   */
  private record PendingLayout(DocumentText document, int startOffset, int endOffset) {
  }
}
