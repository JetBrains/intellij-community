// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl.view;

import com.intellij.openapi.editor.CustomFoldRegion;
import com.intellij.openapi.editor.FoldRegion;
import com.intellij.openapi.editor.Inlay;
import com.intellij.openapi.editor.ex.DocumentText;
import com.intellij.openapi.editor.ex.FoldingModelEx;
import com.intellij.openapi.editor.ex.InlayModelEx;
import com.intellij.openapi.editor.ex.util.EditorUtil;
import com.intellij.openapi.editor.impl.EditorStateSnapshot;
import com.intellij.openapi.editor.impl.SoftWrapModelImpl;
import com.intellij.openapi.editor.impl.softwrap.CustomWrapToSoftWrapAdapter;
import com.intellij.openapi.editor.impl.softwrap.SoftWrapEx;
import com.intellij.openapi.editor.impl.view.VisualLineFragment.FoldRegionFragment;
import com.intellij.openapi.editor.impl.view.VisualLineFragment.InlayFragment;
import com.intellij.openapi.editor.impl.view.VisualLineFragment.TextFragment;
import com.intellij.ui.paint.PaintUtil;
import com.intellij.ui.scale.ScaleContext;
import com.intellij.util.ObjectUtils;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.function.Supplier;

/**
 * Iterator over visual line's fragments. Fragment's text has the same font and directionality. Collapsed fold regions are also represented
 * as fragments.
 * An iteration reads the document text and the text layouts of the view snapshot that its factory gets.
 * That snapshot must have the text layout values, see {@link EditorView#getSnapshotForTextLayout}.
 */
final class VisualLineFragmentsIterator implements Iterator<VisualLineFragment> {
  /**
   * Iterates over the fragments of the visual line at {@code offset}. The line starts at the left inset.
   */
  static @NotNull Iterable<VisualLineFragment> create(
    @NotNull EditorView view,
    @NotNull EditorViewSnapshot viewSnapshot,
    int offset,
    boolean beforeSoftWrap
  ) {
    return () -> new VisualLineFragmentsIterator(
      view,
      viewSnapshot,
      offset,
      beforeSoftWrap,
      view.getInsets().left,
      componentScaleContext(view)
    );
  }

  /**
   * Iterates over the fragments of the visual line at {@code offset}. The line starts where the text alignment of
   * {@code state} puts it.
   */
  static @NotNull Iterable<VisualLineFragment> createAligned(
    @NotNull EditorView view,
    @NotNull EditorViewSnapshot viewSnapshot,
    int offset,
    boolean beforeSoftWrap,
    @NotNull EditorStateSnapshot state
  ) {
    return () -> {
      float xOffset = alignedXOffset(view, state, offset, beforeSoftWrap);
      return new VisualLineFragmentsIterator(
        view,
        viewSnapshot,
        offset,
        beforeSoftWrap,
        xOffset,
        componentScaleContext(view)
      );
    };
  }

  /**
   * Iterates over the fragments of the current line of {@code visualLinesIterator}. The line starts at the left inset.
   * If {@code quickEvaluationListener} is provided, quick approximate iteration mode becomes enabled, listener will be invoked
   * if approximation will in fact be used during width calculation.
   */
  static @NotNull Iterable<VisualLineFragment> create(
    @NotNull EditorView view,
    @NotNull EditorViewSnapshot viewSnapshot,
    @NotNull VisualLinesIterator visualLinesIterator,
    @Nullable Runnable quickEvaluationListener
  ) {
    return () -> {
      float xOffset = view.getInsets().left;
      return new VisualLineFragmentsIterator(
        view,
        viewSnapshot,
        visualLinesIterator,
        quickEvaluationListener,
        xOffset,
        componentScaleContext(view)
      );
    };
  }

  /**
   * Iterates over the fragments of the current line of {@code visualLinesIterator}. The line starts where the text
   * alignment of {@code state} puts it.
   * The iteration aligns the inlay widths and the soft wrap indents with the scale context of
   * {@code scaleContextSupplier}. It asks {@code scaleContextSupplier} only when the line has such a width,
   * and at most once.
   */
  static @NotNull Iterable<VisualLineFragment> createAligned(
    @NotNull EditorView view,
    @NotNull EditorViewSnapshot viewSnapshot,
    @NotNull VisualLinesIterator visualLinesIterator,
    @NotNull EditorStateSnapshot state,
    Supplier<ScaleContext> scaleContextSupplier
  ) {
    return () -> {
      float xOffset = alignedXOffset(view, state, visualLinesIterator.getVisualLine());
      return new VisualLineFragmentsIterator(
        view,
        viewSnapshot,
        visualLinesIterator,
        null,
        xOffset,
        scaleContextSupplier
      );
    };
  }

  /**
   * Gives a supplier that creates a new scale context of the editor component on each call.
   */
  private static Supplier<ScaleContext> componentScaleContext(EditorView view) {
    return () -> ScaleContext.create(view.getEditor().getContentComponent());
  }

  private static float alignedXOffset(
    @NotNull EditorView view,
    @NotNull EditorStateSnapshot state,
    int offset,
    boolean beforeSoftWrap
  ) {
    if (state.isRightAligned()) {
      int visualLine = view.offsetToVisualLine(offset, beforeSoftWrap);
      return view.getRightAlignmentLineStartX(visualLine, state);
    }
    return view.getInsets().left;
  }

  private static float alignedXOffset(@NotNull EditorView view, @NotNull EditorStateSnapshot state, int visualLine) {
    if (state.isRightAligned()) {
      return view.getRightAlignmentLineStartX(visualLine, state);
    }
    return view.getInsets().left;
  }

  private final EditorView myView;
  private final EditorViewSnapshot myViewSnapshot;
  private final DocumentText myDocument;
  private final InlayModelEx myInlayModel;
  private final TextLayoutCache myTextLayoutCache;
  private final FoldRegion[] myRegions;
  private final @Nullable SoftWrapEx myNextWrap;
  private final @Nullable Runnable myQuickEvaluationListener;
  private final int myVisualLineStartOffset;
  private final float myXOffset;
  private final TextFragment myTextFragment;
  private final Supplier<ScaleContext> myScaleContextSupplier; // asked at the first alignment of a width
  private @Nullable ScaleContext myScaleContext; // null before the first alignment of a width
  private @Nullable InlayFragment myInlayFragment; // null before the first inlay
  private @Nullable FoldRegionFragment myFoldRegionFragment; // null before the first fold region

  private int mySegmentStartOffset;
  private int mySegmentEndOffset;
  private float myCurrentX;
  private int myCurrentVisualColumn;
  private int myCurrentEndLogicalLine;
  private Iterator<PositionedLineFragment> myFragmentIterator;
  private List<Inlay<?>> myInlays;
  private int myCurrentInlayIndex;
  private int myCurrentFoldRegionIndex;
  private Step myNextStep;

  private VisualLineFragmentsIterator(
    @NotNull EditorView view,
    @NotNull EditorViewSnapshot viewSnapshot,
    int offset,
    boolean beforeSoftWrap,
    float xOffset,
    Supplier<ScaleContext> scaleContextSupplier
  ) {
    DocumentText document = viewSnapshot.document();
    FoldingModelEx foldingModel = view.getFoldingModel();
    SoftWrapModelImpl softWrapModel = view.getSoftWrapModel();
    int startOrPrevWrapIndex = calculateStartOrPrevWrapIndex(softWrapModel, offset, beforeSoftWrap);
    int visualLineStartOffset = calculateVisualLineStartOffset(
      document,
      foldingModel,
      softWrapModel,
      offset,
      startOrPrevWrapIndex
    );
    int startFoldingIndex = foldingModel.getLastCollapsedRegionBefore(visualLineStartOffset) + 1;
    int startLogicalLine = document.lineNumber(visualLineStartOffset);
    this(
      view,
      viewSnapshot,
      visualLineStartOffset,
      startLogicalLine,
      startOrPrevWrapIndex,
      startFoldingIndex,
      null,
      xOffset,
      scaleContextSupplier
    );
  }

  private VisualLineFragmentsIterator(
    @NotNull EditorView view,
    @NotNull EditorViewSnapshot viewSnapshot,
    @NotNull VisualLinesIterator visualLinesIterator,
    @Nullable Runnable quickEvaluationListener,
    float xOffset,
    Supplier<ScaleContext> scaleContextSupplier
  ) {
    assert !visualLinesIterator.atEnd();
    this(
      view,
      viewSnapshot,
      visualLinesIterator.getVisualLineStartOffset(),
      visualLinesIterator.getStartLogicalLine(),
      visualLinesIterator.getStartOrPrevWrapIndex(),
      visualLinesIterator.getStartFoldingIndex(),
      quickEvaluationListener,
      xOffset,
      scaleContextSupplier
    );
  }

  private VisualLineFragmentsIterator(
    @NotNull EditorView view,
    @NotNull EditorViewSnapshot viewSnapshot,
    int visualLineStartOffset,
    int startLogicalLine,
    int startOrPrevWrapIndex,
    int startFoldingIndex,
    @Nullable Runnable quickEvaluationListener,
    float xOffset,
    Supplier<ScaleContext> scaleContextSupplier
  ) {
    myView = view;
    myViewSnapshot = viewSnapshot;
    myDocument = viewSnapshot.document();
    myInlayModel = view.getInlayModel();
    myTextLayoutCache = view.getTextLayoutCache();
    myQuickEvaluationListener = quickEvaluationListener;
    myVisualLineStartOffset = visualLineStartOffset;
    myXOffset = xOffset;
    myScaleContextSupplier = scaleContextSupplier;
    myTextFragment = new TextFragment(view, visualLineStartOffset, xOffset);
    myRegions = fetchTopLevelFoldings(view);
    var softWraps = view.getSoftWrapModel().getRegisteredSoftWrapsEx();
    myNextWrap = getSoftWrap(softWraps, startOrPrevWrapIndex + 1);
    init(visualLineStartOffset, startLogicalLine, startFoldingIndex, getSoftWrap(softWraps, startOrPrevWrapIndex));
  }

  @Override
  public boolean hasNext() {
    return myNextStep != Step.END;
  }

  @Override
  public VisualLineFragment next() {
    if (!hasNext()) {
      throw new NoSuchElementException();
    }
    float startX = myCurrentX;
    int startLogicalLine = myCurrentEndLogicalLine;
    VisualLineFragment fragment;
    if (myNextStep == Step.FOLD_REGION) {
      fragment = moveToFoldRegion();
    } else if (myNextStep == Step.INLAY) {
      fragment = moveToInlay();
    } else {
      fragment = moveToText();
    }
    fragment.setBounds(
      startX,
      myCurrentX,
      myCurrentVisualColumn,
      startLogicalLine,
      myCurrentEndLogicalLine
    );
    return fragment;
  }

  private @NotNull VisualLineFragment moveToFoldRegion() {
    FoldRegion foldRegion = myRegions[myCurrentFoldRegionIndex];
    assert foldRegion.isValid();
    int foldRegionColumns = FoldRegionFragment.calculateWidthInColumns(myView, foldRegion);
    float foldRegionWidth = FoldRegionFragment.calculateWidthInPixels(myView, foldRegion);
    int segmentStartOffset = foldRegion.getEndOffset();
    int logicalLine = myDocument.lineNumber(segmentStartOffset);
    int visualColumn = myCurrentVisualColumn + foldRegionColumns;
    float x = myCurrentX + foldRegionWidth;
    if (foldRegion instanceof CustomFoldRegion) {
      endVisualLine(logicalLine, visualColumn, x);
    } else {
      enterSegment(
        segmentStartOffset,
        logicalLine,
        myCurrentFoldRegionIndex + 1,
        visualColumn,
        x,
        null
      );
    }
    FoldRegionFragment fragment = foldRegionFragment();
    fragment.set(foldRegion, foldRegionColumns);
    return fragment;
  }

  private @NotNull FoldRegionFragment foldRegionFragment() {
    FoldRegionFragment fragment = myFoldRegionFragment;
    if (fragment == null) {
      fragment = new FoldRegionFragment(myView, myVisualLineStartOffset, myXOffset);
      myFoldRegionFragment = fragment;
    }
    return fragment;
  }

  private void endVisualLine(int logicalLine, int visualColumn, float x) {
    myCurrentEndLogicalLine = logicalLine;
    myCurrentVisualColumn = visualColumn;
    myCurrentX = x;
    myNextStep = Step.END;
  }

  private @NotNull VisualLineFragment moveToInlay() {
    Inlay<?> inlay = myInlays.get(myCurrentInlayIndex);
    float x = (float)(myCurrentX + alignToInt(inlay.getWidthInPixels()));
    int visualColumn = myCurrentVisualColumn + 1;
    int inlayIndex = myCurrentInlayIndex + 1;
    Iterator<PositionedLineFragment> fragmentIterator = Collections.emptyIterator();
    Step nextStep = Step.INLAY;
    if (inlayIndex >= myInlays.size() ||
        myInlays.get(inlayIndex).getOffset() > inlay.getOffset()) {
      fragmentIterator = createFragmentIterator(
        mySegmentStartOffset,
        mySegmentEndOffset,
        myCurrentEndLogicalLine,
        myCurrentFoldRegionIndex,
        myInlays,
        inlayIndex,
        visualColumn,
        x
      );
      nextStep = fragmentIterator.hasNext() ? Step.TEXT : Step.END;
    }
    myCurrentX = x;
    myCurrentVisualColumn = visualColumn;
    myCurrentInlayIndex = inlayIndex;
    myFragmentIterator = fragmentIterator;
    myNextStep = nextStep;
    InlayFragment fragment = inlayFragment();
    fragment.set(inlay);
    return fragment;
  }

  private @NotNull InlayFragment inlayFragment() {
    InlayFragment fragment = myInlayFragment;
    if (fragment == null) {
      fragment = new InlayFragment(myView, myVisualLineStartOffset, myXOffset);
      myInlayFragment = fragment;
    }
    return fragment;
  }

  private @NotNull VisualLineFragment moveToText() {
    PositionedLineFragment delegate = myFragmentIterator.next();
    float x = delegate.getEndX();
    int visualColumn = delegate.getEndVisualColumn();
    int lineStartOffset = myDocument.lineStartOffset(myCurrentEndLogicalLine);
    Step nextStep = Step.TEXT;
    if (!myFragmentIterator.hasNext()) {
      if (myCurrentInlayIndex < myInlays.size()) {
        nextStep = Step.INLAY;
      } else if (mySegmentEndOffset == getFoldRegionStartOffset(myCurrentFoldRegionIndex)) {
        nextStep = Step.FOLD_REGION;
      } else {
        nextStep = Step.END;
      }
    }
    myCurrentX = x;
    myCurrentVisualColumn = visualColumn;
    myNextStep = nextStep;
    myTextFragment.set(delegate, lineStartOffset);
    return myTextFragment;
  }

  private void init(
    int visualLineStartOffset,
    int startLogicalLine,
    int startFoldingIndex,
    @Nullable SoftWrapEx startOrPrevWrap
  ) {
    float startX = calculateStartX(visualLineStartOffset, startOrPrevWrap);
    int startVisualColumn = calculateStartVisualColumn(visualLineStartOffset, startOrPrevWrap);
    enterSegment(
      visualLineStartOffset,
      startLogicalLine,
      startFoldingIndex,
      startVisualColumn,
      startX,
      startOrPrevWrap
    );
  }

  /**
   * Returns the x of the start of the visual line, relative to the text origin.
   */
  private float calculateStartX(int visualLineStartOffset, @Nullable SoftWrapEx startOrPrevWrap) {
    if (visualLineStartOffset == 0) {
      return myView.getPrefixTextWidthInPixels();
    }
    if (startOrPrevWrap != null && visualLineStartOffset == startOrPrevWrap.getStart()) {
      return (float)alignToInt(startOrPrevWrap.getIndentInPixels());
    }
    return 0;
  }

  private void enterSegment(
    int segmentStartOffset,
    int logicalLine,
    int foldRegionIndex,
    int visualColumn,
    float x,
    @Nullable SoftWrapEx startWrap
  ) {
    int foldRegionStartOffset = getFoldRegionStartOffset(foldRegionIndex);
    if (foldRegionStartOffset < segmentStartOffset) {
      String message = assertMessage(segmentStartOffset, foldRegionStartOffset, foldRegionIndex, null, 0);
      myView.getEditor().throwEditorInvariantBroken(message);
    }
    int segmentEndOffset = foldRegionStartOffset;
    List<Inlay<?>> inlays = List.of();
    Iterator<PositionedLineFragment> fragmentIterator = Collections.emptyIterator();
    Step nextStep = Step.FOLD_REGION;
    if (segmentStartOffset < foldRegionStartOffset) {
      segmentEndOffset = calculateSegmentEndOffset(logicalLine, foldRegionStartOffset);
      inlays = calculateInlays(segmentStartOffset, segmentEndOffset, foldRegionStartOffset, startWrap);
      nextStep = Step.INLAY;
      if (inlays.isEmpty() || inlays.getFirst().getOffset() > segmentStartOffset) {
        fragmentIterator = createFragmentIterator(
          segmentStartOffset,
          segmentEndOffset,
          logicalLine,
          foldRegionIndex,
          inlays,
          0,
          visualColumn,
          x
        );
        nextStep = fragmentIterator.hasNext() ? Step.TEXT : Step.END;
      }
    }
    mySegmentStartOffset = segmentStartOffset;
    mySegmentEndOffset = segmentEndOffset;
    myCurrentEndLogicalLine = logicalLine;
    myCurrentFoldRegionIndex = foldRegionIndex;
    myCurrentVisualColumn = visualColumn;
    myCurrentX = x;
    myInlays = inlays;
    myCurrentInlayIndex = 0;
    myFragmentIterator = fragmentIterator;
    myNextStep = nextStep;
  }

  private int calculateSegmentEndOffset(int logicalLine, int foldRegionStartOffset) {
    int lineEndOffset = myDocument.lineEndOffset(logicalLine);
    return Math.min(getNextWrapOffset(), Math.min(foldRegionStartOffset, lineEndOffset));
  }

  private @NotNull List<Inlay<?>> calculateInlays(
    int segmentStartOffset,
    int segmentEndOffset,
    int foldRegionStartOffset,
    @Nullable SoftWrapEx startWrap
  ) {
    boolean normalLineEnd = segmentEndOffset < foldRegionStartOffset &&
                            (segmentEndOffset < getNextWrapOffset() || myNextWrap instanceof CustomWrapToSoftWrapAdapter);
    int effectiveEndOffset = normalLineEnd ? segmentEndOffset : segmentEndOffset - 1;
    if (effectiveEndOffset < segmentStartOffset) {
      return List.of();
    }
    // including inlays at line end
    List<Inlay<?>> inlays = myInlayModel.getInlineElementsInRange(segmentStartOffset, effectiveEndOffset);
    if (myNextWrap instanceof CustomWrapToSoftWrapAdapter customWrap &&
        customWrap.getStart() == segmentEndOffset) {
      for (int i = inlays.size() - 1; i >= 0; i--) {
        Inlay<?> inlay = inlays.get(i);
        if (inlay.getOffset() < segmentEndOffset) {
          break;
        }
        if (!inlay.isRelatedToPrecedingText()) {
          inlays.remove(i);
        }
      }
    }
    if (startWrap instanceof CustomWrapToSoftWrapAdapter customWrap &&
        customWrap.getStart() == segmentStartOffset) {
      for (var it = inlays.iterator(); it.hasNext();) {
        Inlay<?> inlay = it.next();
        if (inlay.getOffset() > segmentStartOffset) {
          break;
        }
        if (inlay.isRelatedToPrecedingText()) {
          it.remove();
        }
      }
    }
    return inlays;
  }

  private @NotNull Iterator<PositionedLineFragment> createFragmentIterator(
    int segmentStartOffset,
    int segmentEndOffset,
    int logicalLine,
    int foldRegionIndex,
    @NotNull List<Inlay<?>> inlays,
    int inlayIndex,
    int visualColumn,
    float x
  ) {
    if (logicalLine >= myDocument.lineCount()) {
      // handle empty document case
      return Collections.emptyIterator();
    }
    int startOffset = inlayIndex > 0 ? inlays.get(inlayIndex - 1).getOffset() : segmentStartOffset;
    int endOffset = inlayIndex < inlays.size() ? inlays.get(inlayIndex).getOffset() : segmentEndOffset;
    if (startOffset > endOffset) {
      String message = assertMessage(segmentStartOffset, segmentEndOffset, foldRegionIndex, inlays, inlayIndex);
      myView.getEditor().throwEditorInvariantBroken(message);
    }
    int lineStartOffset = myDocument.lineStartOffset(logicalLine);
    DocumentLineLayout lineLayout = myTextLayoutCache.getLineLayout(myViewSnapshot, logicalLine);
    return lineLayout.getFragmentsInVisualOrder(
      myTextLayoutCache,
      myViewSnapshot,
      logicalLine,
      startOffset - lineStartOffset,
      endOffset - lineStartOffset,
      visualColumn,
      x,
      myQuickEvaluationListener
    );
  }

  private int getFoldRegionStartOffset(int foldRegionIndex) {
    if (foldRegionIndex >= myRegions.length) {
      return Integer.MAX_VALUE;
    }
    int nextFoldingOffset = myRegions[foldRegionIndex].getStartOffset();
    if (nextFoldingOffset < getNextWrapOffset()) {
      return nextFoldingOffset;
    }
    return Integer.MAX_VALUE;
  }

  private double alignToInt(int width) {
    ScaleContext context = myScaleContext;
    if (context == null) {
      context = myScaleContextSupplier.get();
      myScaleContext = context;
    }
    return PaintUtil.alignToInt(width, context);
  }

  private int getNextWrapOffset() {
    return myNextWrap == null ? Integer.MAX_VALUE : myNextWrap.getStart();
  }

  private static int calculateStartOrPrevWrapIndex(
    @NotNull SoftWrapModelImpl softWrapModel,
    int offset,
    boolean beforeSoftWrap
  ) {
    int wrapIndex = softWrapModel.getSoftWrapIndex(offset);
    if (wrapIndex < 0) {
      return -wrapIndex - 2;
    }
    if (beforeSoftWrap) {
      return wrapIndex - 1;
    }
    return wrapIndex;
  }

  private static int calculateVisualLineStartOffset(
    @NotNull DocumentText document,
    @NotNull FoldingModelEx foldingModel,
    @NotNull SoftWrapModelImpl softWrapModel,
    int offset,
    int startOrPrevWrapIndex
  ) {
    int notFoldedLineStartOffset = EditorUtil.getNotFoldedLineStartOffset(document, foldingModel, offset, false);
    SoftWrapEx startOrPrevWrap = getSoftWrap(softWrapModel.getRegisteredSoftWrapsEx(), startOrPrevWrapIndex);
    if (startOrPrevWrap != null && startOrPrevWrap.getStart() > notFoldedLineStartOffset) {
      return startOrPrevWrap.getStart();
    }
    return notFoldedLineStartOffset;
  }

  private static int calculateStartVisualColumn(int visualLineStartOffset, @Nullable SoftWrapEx startOrPrevWrap) {
    if (visualLineStartOffset != 0 &&
        startOrPrevWrap != null &&
        visualLineStartOffset == startOrPrevWrap.getStart()) {
      return startOrPrevWrap.getIndentInColumns();
    }
    return 0;
  }

  private static @Nullable SoftWrapEx getSoftWrap(@NotNull List<? extends SoftWrapEx> softWraps, int index) {
    if (0 <= index && index < softWraps.size()) {
      return softWraps.get(index);
    }
    return null;
  }

  private static @NotNull FoldRegion @NotNull [] fetchTopLevelFoldings(@NotNull EditorView view) {
    FoldingModelEx foldingModel = view.getFoldingModel();
    return ObjectUtils.notNull(foldingModel.fetchTopLevel(), FoldRegion.EMPTY_ARRAY);
  }

  /**
   * The kind of the fragment that {@link #next()} returns, or {@link #END} when the visual line has no more fragments.
   */
  private enum Step {
    TEXT,
    INLAY,
    FOLD_REGION,
    END
  }

  private @NotNull String assertMessage(
    int segmentStartOffset,
    int segmentEndOffset,
    int foldRegionIndex,
    @Nullable List<Inlay<?>> inlays,
    int inlayIndex
  ) {
    String foldRegion = foldRegionIndex < myRegions.length ? myRegions[foldRegionIndex].toString() : "";
    String inlayCount = inlays != null ? String.valueOf(inlays.size()) : "null";
    String inlay = inlays != null && inlayIndex < inlays.size() ? inlays.get(inlayIndex).toString() : "";
    return String.join(
      ", ",
      "startOffset: " + segmentStartOffset,
      "endOffset: " + segmentEndOffset,
      "foldIndex: " + foldRegionIndex,
      "foldCount: " + myRegions.length,
      "fold: " + foldRegion,
      "inlayIndex: " + inlayIndex,
      "inlayCount: " + inlayCount,
      "inlay: " + inlay,
      "textLength: " + myDocument.length()
    );
  }
}
