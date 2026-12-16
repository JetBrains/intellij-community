// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl.view;

import com.intellij.diagnostic.Dumpable;
import com.intellij.ide.ui.UISettings;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.Application;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.diagnostic.Attachment;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.editor.CustomFoldRegion;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.FoldRegion;
import com.intellij.openapi.editor.LogicalPosition;
import com.intellij.openapi.editor.ScrollingModel;
import com.intellij.openapi.editor.SelectionModel;
import com.intellij.openapi.editor.VisualPosition;
import com.intellij.openapi.editor.colors.EditorColorsScheme;
import com.intellij.openapi.editor.colors.EditorFontType;
import com.intellij.openapi.editor.colors.FontPreferences;
import com.intellij.openapi.editor.colors.TextAttributesKey;
import com.intellij.openapi.editor.colors.impl.FontPreferencesSnapshot;
import com.intellij.openapi.editor.event.DocumentEvent;
import com.intellij.openapi.editor.event.VisibleAreaEvent;
import com.intellij.openapi.editor.event.VisibleAreaListener;
import com.intellij.openapi.editor.ex.DocumentEx;
import com.intellij.openapi.editor.ex.DocumentText;
import com.intellij.openapi.editor.ex.EditorModel;
import com.intellij.openapi.editor.ex.InlayModelEx;
import com.intellij.openapi.editor.ex.MarkupModelEx;
import com.intellij.openapi.editor.ex.PrioritizedDocumentListener;
import com.intellij.openapi.editor.highlighter.EditorHighlighter;
import com.intellij.openapi.editor.impl.CaretModelImpl;
import com.intellij.openapi.editor.impl.DocumentImpl;
import com.intellij.openapi.editor.impl.EditorDocumentPriorities;
import com.intellij.openapi.editor.impl.EditorImpl;
import com.intellij.openapi.editor.impl.EditorStateSnapshot;
import com.intellij.openapi.editor.impl.FocusModeModel;
import com.intellij.openapi.editor.impl.FoldingKeys;
import com.intellij.openapi.editor.impl.FoldingModelInternal;
import com.intellij.openapi.editor.impl.FontInfo;
import com.intellij.openapi.editor.impl.SettingsSnapshot;
import com.intellij.openapi.editor.impl.SoftWrapModelImpl;
import com.intellij.openapi.editor.impl.caret.model.CaretCursor;
import com.intellij.openapi.editor.impl.caret.model.CaretRectangle;
import com.intellij.openapi.editor.impl.caret.model.CaretRepaintMetrics;
import com.intellij.openapi.editor.impl.TextDrawingCallback;
import com.intellij.openapi.editor.impl.view.animation.EditorPainterCache;
import com.intellij.openapi.editor.markup.FontFamilies;
import com.intellij.openapi.editor.markup.TextAttributes;
import com.intellij.openapi.editor.registry.EditorRegistry;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.Key;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.util.concurrency.annotations.RequiresEdt;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.util.ui.JdkConstants.FontStyle;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.TestOnly;
import org.jetbrains.annotations.VisibleForTesting;

import javax.swing.border.Border;
import javax.swing.border.CompoundBorder;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Insets;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.event.HierarchyEvent;
import java.awt.event.HierarchyListener;
import java.awt.font.FontRenderContext;
import java.awt.font.LineMetrics;
import java.awt.geom.AffineTransform;
import java.awt.geom.Point2D;
import java.beans.PropertyChangeListener;
import java.text.Bidi;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReferenceFieldUpdater;

import static com.intellij.diagnostic.ControlFlowExceptionsKt.rethrowControlFlowException;

/**
 * A facade for components responsible for drawing editor contents, managing editor size 
 * and coordinate conversions (offset <-> logical position <-> visual position <-> x,y).
 * <p>
 * Also contains a cache of several font-related quantities (line height, space width, etc).
 */
@ApiStatus.Internal
public final class EditorView implements TextDrawingCallback, Disposable, Dumpable, HierarchyListener, VisibleAreaListener {
  private static final Logger LOG = Logger.getInstance(EditorView.class);
  private static final Key<FoldRegionTextLayout> FOLD_REGION_TEXT_LAYOUT = Key.create("text.layout");
  private static final AtomicReferenceFieldUpdater<EditorView, EditorViewSnapshot> SNAPSHOT_UPDATER
    = AtomicReferenceFieldUpdater.newUpdater(EditorView.class, EditorViewSnapshot.class, "mySnapshot");
  private static final String BORDER_PROPERTY = "border";
  private static final String UI_PROPERTY = "UI";

  private volatile EditorViewSnapshot mySnapshot;
  private final PropertyChangeListener myInsetsListener = _ -> updateInsets();
  private final EditorImpl myEditor;
  private final EditorModel myEditorModel;
  private final DocumentEx myDocument;
  private final EditorPainter myPainter;
  private final EditorCoordinateMapper myMapper;
  private final EditorSizeManager mySizeManager;
  private final TextLayoutCache myTextLayoutCache;
  private @Nullable TextLayoutCache myStickyTextLayoutCache; // the sticky line layouts at the editor font size, or null before a use

  public EditorView(
    @NotNull EditorImpl editor,
    @NotNull EditorModel editorModel,
    @NotNull EditorPainterCache painterCache
  ) {
    myEditor = editor;
    myEditorModel = editorModel;
    myDocument = myEditorModel.getDocument();
    SettingsSnapshot settings = editor.getSettingsSnapshot();
    mySnapshot = new EditorViewSnapshot(
      normalizeFontRenderContext(readFontRenderContext(), true),
      myDocument.getDocumentText(),
      myEditorModel.getHighlighter(),
      readTabSize(settings),
      settings.isRtlEnabled(),
      settings.isCaretInsideTabs(),
      readInsets()
    );
    myPainter = new EditorPainter(this, new EditorCaretPainter(this), painterCache);
    myMapper = new EditorCoordinateMapper(this);
    mySizeManager = new EditorSizeManager(this);
    myTextLayoutCache = createTextLayoutCache(false);
    var documentListener = new PrioritizedDocumentListener() {
      @Override
      public int getPriority() {
        return EditorDocumentPriorities.LOGICAL_POSITION_CACHE;
      }

      @Override
      public void documentChanged(@NotNull DocumentEvent event) {
        applyDocumentChange(event);
      }
    };
    myDocument.addDocumentListener(documentListener, this);

    myEditor.getContentComponent().addHierarchyListener(this);
    myEditor.getContentComponent().addPropertyChangeListener(BORDER_PROPERTY, myInsetsListener);
    myEditor.getContentComponent().addPropertyChangeListener(UI_PROPERTY, myInsetsListener);
    getScrollingModel().addVisibleAreaListener(this);

    Disposer.register(this, mySizeManager);
  }

  @RequiresEdt
  public int yToVisualLine(int y) {
    assertNotInBulkMode();
    return myMapper.yToVisualLine(y);
  }

  @RequiresEdt
  public int visualLineToY(int line) {
    assertNotInBulkMode();
    DocumentText document = myDocument.getDocumentText();
    return myMapper.visualLineToY(document, line);
  }

  @RequiresEdt
  public int @NotNull [] visualLineToYRange(int line) {
    assertNotInBulkMode();
    DocumentText document = myDocument.getDocumentText();
    return myMapper.visualLineToYRange(document, line);
  }

  public @NotNull LogicalPosition offsetToLogicalPosition(int offset) {
    return mySnapshot.offsetToLogicalPosition(offset);
  }

  public int offsetToLogicalColumn(int line, int intraLineOffset) {
    return mySnapshot.offsetToLogicalColumn(line, intraLineOffset);
  }

  public int logicalPositionToOffset(@NotNull LogicalPosition pos) {
    return mySnapshot.logicalPositionToOffset(pos);
  }

  @RequiresEdt
  public @NotNull VisualPosition logicalToVisualPosition(@NotNull LogicalPosition pos, boolean beforeSoftWrap) {
    assertNotInBulkMode();
    getSoftWrapModel().prepareToMapping();
    DocumentText document = myDocument.getDocumentText();
    return myMapper.logicalToVisualPosition(document, pos, beforeSoftWrap);
  }

  @RequiresEdt
  public @NotNull LogicalPosition visualToLogicalPosition(@NotNull VisualPosition pos) {
    assertNotInBulkMode();
    getSoftWrapModel().prepareToMapping();
    DocumentText document = myDocument.getDocumentText();
    return myMapper.visualToLogicalPosition(document, pos);
  }

  @RequiresEdt
  public @NotNull VisualPosition offsetToVisualPosition(int offset, boolean leanTowardsLargerOffsets, boolean beforeSoftWrap) {
    assertNotInBulkMode();
    getSoftWrapModel().prepareToMapping();
    DocumentText document = myDocument.getDocumentText();
    return myMapper.offsetToVisualPosition(document, offset, leanTowardsLargerOffsets, beforeSoftWrap);
  }

  /**
   * Returns {@link #offsetToVisualPosition}{@code (offset, false, false)} with the x of {@link #visualPositionToXY} for that
   * position.
   */
  @RequiresEdt
  VisualPoint offsetToVisualPoint(int offset) {
    assertNotInBulkMode();
    getSoftWrapModel().prepareToMapping();
    DocumentText document = myDocument.getDocumentText();
    return myMapper.offsetToVisualPoint(document, offset);
  }

  @RequiresEdt
  public int visualPositionToOffset(VisualPosition visualPosition) {
    assertNotInBulkMode();
    getSoftWrapModel().prepareToMapping();
    DocumentText document = myDocument.getDocumentText();
    return myMapper.visualPositionToOffset(document, visualPosition);
  }

  @RequiresEdt
  public int offsetToVisualLine(int offset, boolean beforeSoftWrap) {
    assertNotInBulkMode();
    getSoftWrapModel().prepareToMapping();
    DocumentText document = myDocument.getDocumentText();
    return myMapper.offsetToVisualLine(document, offset, beforeSoftWrap);
  }

  /**
   * Gives the result of {@link #offsetToVisualLine(int, boolean)} for an offset on the logical line {@code logicalLine}.
   * The offset must be inside that line of the current document text.
   */
  @RequiresEdt
  int offsetToVisualLine(int offset, int logicalLine, boolean beforeSoftWrap) {
    return offsetToVisualLine(myDocument.getDocumentText(), offset, logicalLine, beforeSoftWrap);
  }

  /**
   * Gives the result of {@link #offsetToVisualLine(int, boolean)} for an offset on the logical line {@code logicalLine} of {@code document}.
   * The {@code document} must be the current text of the document of the editor.
   */
  @ApiStatus.Internal
  @RequiresEdt
  public int offsetToVisualLine(DocumentText document, int offset, int logicalLine, boolean beforeSoftWrap) {
    assertNotInBulkMode();
    getSoftWrapModel().prepareToMapping();
    return myMapper.offsetToVisualLine(document, offset, logicalLine, beforeSoftWrap);
  }

  @RequiresEdt
  public int visualLineToOffset(int visualLine) {
    assertNotInBulkMode();
    getSoftWrapModel().prepareToMapping();
    DocumentText document = myDocument.getDocumentText();
    return myMapper.visualLineToOffset(document, visualLine);
  }

  @RequiresEdt
  public @NotNull VisualPosition xyToVisualPosition(@NotNull Point2D p) {
    assertNotInBulkMode();
    getSoftWrapModel().prepareToMapping();
    DocumentText document = myDocument.getDocumentText();
    return myMapper.xyToVisualPosition(document, p);
  }

  @RequiresEdt
  public @NotNull Point2D visualPositionToXY(@NotNull VisualPosition pos) {
    assertNotInBulkMode();
    getSoftWrapModel().prepareToMapping();
    DocumentText document = myDocument.getDocumentText();
    return myMapper.visualPositionToXY(document, pos);
  }

  @RequiresEdt
  public @NotNull Point2D offsetToXY(int offset, boolean leanTowardsLargerOffsets, boolean beforeSoftWrap) {
    assertNotInBulkMode();
    getSoftWrapModel().prepareToMapping();
    DocumentText document = myDocument.getDocumentText();
    return myMapper.offsetToXY(document, offset, leanTowardsLargerOffsets, beforeSoftWrap);
  }

  public float getPrefixTextWidthInPixels() {
    StandaloneTextLayout layout = getPrefixLayout();
    return layout == null ? 0 : layout.getWidth();
  }

  public void paint(@NotNull Graphics2D g) {
    getSoftWrapModel().prepareToMapping();
    checkFontRenderContext(g.getFontRenderContext());
    myPainter.paint(g);
    runPaintCallback();
  }

  @RequiresEdt
  public @NotNull CaretRepaintMetrics getCaretRepaintMetrics() {
    EditorViewSnapshot snapshot = getSnapshotWithMetrics();
    return new CaretRepaintMetrics(snapshot.caretHeight(), snapshot.caretTopOverhang());
  }

  public void repaintCarets(@NotNull CaretCursor caretCursor) {
    myPainter.repaintCarets(caretCursor);
  }

  @RequiresEdt
  public @NotNull Dimension getPreferredSize() {
    assert !myEditor.isPurePaintingMode();
    getSoftWrapModel().prepareToMapping();
    return mySizeManager.getPreferredSize();
  }

  /**
   * Uses the current preferred size during inlay batches within the operation.
   */
  @RequiresEdt
  public void runWithCachedSizeDuringInlayBatch(@NotNull Runnable operation) {
    mySizeManager.runWithCachedSizeDuringInlayBatch(operation);
  }

  /**
   * Returns preferred pixel width of the lines in range.
   * <p>
   * This method is currently used only with "idea.true.smooth.scrolling" experimental option.
   *
   * @param beginLine begin visual line (inclusive)
   * @param endLine   end visual line (exclusive), may be greater than the actual number of lines
   * @return preferred pixel width
   */
  @RequiresEdt
  public int getPreferredWidth(int beginLine, int endLine) {
    assert !myEditor.isPurePaintingMode();
    getSoftWrapModel().prepareToMapping();
    return mySizeManager.getPreferredWidth(beginLine, endLine);
  }

  @RequiresEdt
  public int getPreferredHeight() {
    assert !myEditor.isPurePaintingMode();
    getSoftWrapModel().prepareToMapping();
    return mySizeManager.getPreferredHeight();
  }

  @RequiresEdt
  public int getMaxWidthInRange(int startOffset, int endOffset) {
    int startVisualLine = offsetToVisualLine(startOffset, false);
    int endVisualLine = offsetToVisualLine(endOffset, true);
    return getMaxTextWidthInLineRange(startVisualLine, endVisualLine) + getInsets().left;
  }

  @RequiresEdt
  public boolean isRtlLocation(@NotNull VisualPosition visualPosition) {
    EditorViewSnapshot viewSnapshot = mySnapshot;
    DocumentText document = viewSnapshot.document();
    if (document.length() == 0) {
      return false;
    }
    LogicalPosition logicalPosition = visualToLogicalPosition(visualPosition);
    int offset = logicalPositionToOffset(logicalPosition);
    if (!logicalPosition.equals(offsetToLogicalPosition(offset))) {
      return false; // virtual space
    }
    if (getSoftWrapModel().getSoftWrap(offset) != null) {
      VisualPosition beforeWrapPosition = offsetToVisualPosition(offset, true, true);
      if (visualPosition.line == beforeWrapPosition.line && 
          (visualPosition.column > beforeWrapPosition.column || 
           visualPosition.column == beforeWrapPosition.column && visualPosition.leansRight)) {
        return false;
      }
      VisualPosition afterWrapPosition = offsetToVisualPosition(offset, false, false);
      if (visualPosition.line == afterWrapPosition.line &&
          (visualPosition.column < afterWrapPosition.column ||
           visualPosition.column == afterWrapPosition.column && !visualPosition.leansRight)) {
        return false;
      }
    } 
    int line = document.lineNumber(offset);
    DocumentLineLayout layout = getTextLayoutCache().getLineLayout(viewSnapshot, line);
    return layout.isRtlLocation(offset - document.lineStartOffset(line), logicalPosition.leansForward);
  }

  @RequiresEdt
  public boolean isAtBidiRunBoundary(@NotNull VisualPosition visualPosition) {
    int offset = visualPositionToOffset(visualPosition);
    int otherSideOffset = visualPositionToOffset(visualPosition.leanRight(!visualPosition.leansRight));
    return offset != otherSideOffset;
  }

  /**
   * Offset of the nearest boundary (not equal to {@code offset}) on the same line is returned. {@code -1} is returned if
   * the corresponding boundary is not found.
   */
  @RequiresEdt
  public int findNearestDirectionBoundary(int offset, boolean lookForward) {
    EditorViewSnapshot viewSnapshot = mySnapshot;
    DocumentText document = viewSnapshot.document();
    int textLength = document.length();
    if (textLength == 0 || offset < 0 || offset > textLength) {
      return -1;
    }
    int line = document.lineNumber(offset);
    DocumentLineLayout layout = getTextLayoutCache().getLineLayout(viewSnapshot, line);
    int lineStartOffset = document.lineStartOffset(line);
    int relativeOffset = layout.findNearestDirectionBoundary(offset - lineStartOffset, lookForward);
    return relativeOffset < 0 ? -1 : lineStartOffset + relativeOffset;
  }

  public int offsetToVisualColumnInFoldRegion(@NotNull FoldRegion region, int offset, boolean leanTowardsLargerOffsets) {
    if (offset < 0 || offset == 0 && !leanTowardsLargerOffsets) return 0;
    String text = region.getPlaceholderText();
    if (offset > text.length()) {
      offset = text.length();
      leanTowardsLargerOffsets = true;
    }
    int maxColumn = 0;
    int logicalColumn = StandaloneTextLayout.logicalColumn(text, offset);
    for (PositionedLineFragment fragment : getFoldRegionLayout(region).getFragmentsInVisualOrder(0)) {
      int minLogicalColumn = fragment.getMinLogicalColumn();
      int maxLogicalColumn = fragment.getMaxLogicalColumn();
      if (logicalColumn > minLogicalColumn && logicalColumn < maxLogicalColumn ||
          logicalColumn == minLogicalColumn && leanTowardsLargerOffsets ||
          logicalColumn == maxLogicalColumn && !leanTowardsLargerOffsets) {
        return fragment.logicalToVisualColumn(logicalColumn);
      }
      maxColumn = fragment.getEndVisualColumn();
    }
    return maxColumn;
  }

  public int visualColumnToOffsetInFoldRegion(@NotNull FoldRegion region, int visualColumn, boolean leansRight) {
    if (visualColumn < 0 || visualColumn == 0 && !leansRight) return 0;
    String text = region.getPlaceholderText();
    for (PositionedLineFragment fragment : getFoldRegionLayout(region).getFragmentsInVisualOrder(0)) {
      int startVC = fragment.getStartVisualColumn();
      int endVC = fragment.getEndVisualColumn();
      if (visualColumn > startVC && visualColumn < endVC ||
          visualColumn == startVC && leansRight ||
          visualColumn == endVC && !leansRight) {
        int logicalColumn = fragment.visualToLogicalColumn(visualColumn);
        return StandaloneTextLayout.logicalOffset(text, logicalColumn);
      }
    }
    return text.length();
  }

  public int getVisibleLineCount() {
    DocumentText document = myDocument.getDocumentText();
    return myMapper.getVisibleLineCount(document);
  }

  public int getVisibleLineCount(DocumentText document) {
    return myMapper.getVisibleLineCount(document);
  }

  public @NotNull LogicalPosition xyToLogicalPosition(@NotNull Point p) {
    Point pp = p.x >= 0 && p.y >= 0 ? p : new Point(Math.max(p.x, 0), Math.max(p.y, 0));
    return visualToLogicalPosition(xyToVisualPosition(pp));
  }

  @Override
  public void drawChars(@NotNull Graphics g, char @NotNull [] data, int start, int end, int x, int y, @NotNull Color color, @NotNull FontInfo fontInfo) {
    myPainter.drawChars(g, data, start, end, x, y, color, fontInfo);
  }

  @RequiresEdt
  public void setPrefix(@Nullable String prefixText, @Nullable TextAttributes attributes) {
    checkPrefixAttributes(prefixText, attributes);
    var prefix = (prefixText == null || prefixText.isEmpty()) && attributes == null
                 ? null
                 : new EditorPrefix(prefixText, attributes, StandaloneTextLayout.UNINITIALIZED);
    SNAPSHOT_UPDATER.updateAndGet(this, snapshot -> snapshot.withPrefix(prefix));
    mySizeManager.invalidateRange(0, 0);
  }

  /**
   * @see EditorImpl#setPaintCallback(Runnable)
   */
  public void setPaintCallback(@Nullable Runnable paintCallback) {
    SNAPSHOT_UPDATER.updateAndGet(this, snapshot -> snapshot.withPaintCallback(paintCallback));
  }

  public void invalidateAnimationCaches(@Nullable Rectangle clip) {
    myPainter.invalidateCache(clip);
  }

  public void prefetchCaretFrames(@NotNull List<CaretRectangle> locations, @NotNull CaretRepaintMetrics repaintMetrics, boolean forcePrefetch) {
    myPainter.prefetchCaretFrames(locations, repaintMetrics, forcePrefetch);
  }

  @RequiresEdt
  public void reinitSettings() {
    invalidateAnimationCaches(null);
    SettingsSnapshot settings = myEditor.getSettingsSnapshot();
    int newBidiFlags = readBidiFlags(settings);
    int newTabSize = readTabSize(settings);
    CharacterGridSpec newGridSpec = myEditor.getCharacterGridSpec();
    EditorHighlighter newHighlighter = myEditorModel.getHighlighter();
    SNAPSHOT_UPDATER.updateAndGet(this, snapshot -> {
      FontRenderContext newFontRenderContext = readFontRenderContext(snapshot);
      return snapshot
        .withFontRenderContext(newFontRenderContext)
        .withMetrics(EditorViewMetrics.UNINITIALIZED)
        .withFontResolver(createFontResolver(newFontRenderContext, snapshot.fontResolver().resolvedKeys(), newGridSpec))
        .withTabSize(newTabSize)
        .withBidiFlags(newBidiFlags)
        .withRtlEnabled(settings.isRtlEnabled())
        .withCaretInsideTabs(settings.isCaretInsideTabs())
        .withPrefixLayout(StandaloneTextLayout.UNINITIALIZED)
        .withGridSpec(newGridSpec)
        .withHighlighter(newHighlighter);
    });
    resetTextLayoutCaches(mySnapshot.document());
    mySizeManager.reset();
  }

  @RequiresEdt
  public void invalidateRange(@NotNull DocumentText document, int startOffset, int endOffset, boolean invalidateSize) {
    invalidateAnimationCaches(null);
    int textLength = document.length();
    if (startOffset > endOffset || startOffset >= textLength || endOffset < 0) {
      return;
    }
    int startLine = document.lineNumber(Math.max(0, startOffset));
    int endLine = document.lineNumber(Math.min(textLength, endOffset));
    myTextLayoutCache.invalidateLines(startLine, endLine);
    TextLayoutCache stickyCache = myStickyTextLayoutCache;
    if (stickyCache != null) {
      stickyCache.invalidateLines(startLine, endLine);
    }
    if (invalidateSize) {
      mySizeManager.invalidateRange(startOffset, endOffset);
    }
  }

  /**
   * Invoked when a document might have changed, but no notifications were sent (for a hacky document in EditorTextFieldCellRenderer)
   */
  @RequiresEdt
  public void reset() {
    invalidateAnimationCaches(null);
    DocumentText document = myDocument.getDocumentText();
    SNAPSHOT_UPDATER.updateAndGet(this, snapshot -> snapshot.withDocument(document));
    resetTextLayoutCaches(document);
    mySizeManager.reset();
  }

  /**
   * Gives the snapshot and the text layout cache the document text after {@code event}.
   * A change that does not match the snapshot gives both the current document text from scratch.
   * Such a change also logs an error.
   */
  @VisibleForTesting
  void applyDocumentChange(@NotNull DocumentEvent event) {
    DocumentText newDocument = myDocument.getDocumentText();
    EditorViewSnapshot oldSnapshot;
    try {
      oldSnapshot = SNAPSHOT_UPDATER.getAndUpdate(this, snapshot -> snapshot.withDocumentChange(newDocument, event));
    } catch (RuntimeException e) {
      rethrowControlFlowException(e);
      LOG.error("The logical positions of the editor view do not match the document change", e);
      SNAPSHOT_UPDATER.updateAndGet(this, snapshot -> snapshot.withDocument(newDocument));
      resetTextLayoutCaches(newDocument);
      return;
    }
    myTextLayoutCache.applyDocumentChange(oldSnapshot.document(), newDocument, event);
    TextLayoutCache stickyCache = myStickyTextLayoutCache;
    if (stickyCache != null) {
      stickyCache.applyDocumentChange(oldSnapshot.document(), newDocument, event);
    }
  }

  private void resetTextLayoutCaches(DocumentText document) {
    myTextLayoutCache.reset(document);
    TextLayoutCache stickyCache = myStickyTextLayoutCache;
    if (stickyCache != null) {
      stickyCache.reset(document);
    }
  }

  public void invalidateFoldRegionLayout(@NotNull FoldRegion region) {
    region.putUserData(FOLD_REGION_TEXT_LAYOUT, null);
  }

  @Override
  public void dispose() {
    getScrollingModel().removeVisibleAreaListener(this);
    myEditor.getContentComponent().removePropertyChangeListener(UI_PROPERTY, myInsetsListener);
    myEditor.getContentComponent().removePropertyChangeListener(BORDER_PROPERTY, myInsetsListener);
    myEditor.getContentComponent().removeHierarchyListener(this);
  }

  @Override
  public void hierarchyChanged(@NotNull HierarchyEvent e) {
    if ((e.getChangeFlags() & HierarchyEvent.SHOWING_CHANGED) != 0 && e.getComponent().isShowing()) {
      checkFontRenderContext(null);
      updateInsets();
    }
  }

  @Override
  public void visibleAreaChanged(@NotNull VisibleAreaEvent e) {
    invalidateAnimationCaches(null);
    checkFontRenderContext(null);
  }

  @Override
  public @NotNull String dumpState() {
    return "[" + mySnapshot.dumpState() + ", size manager: " + mySizeManager.dumpState() + "]";
  }

  @TestOnly
  public void validateState() {
    mySizeManager.validateState();
  }

  /**
   * If {@code quickEvaluationListener} is provided, quick approximate size evaluation becomes enabled, listener will be invoked
   * if approximation will in fact be used during width calculation.
   */
  int getMaxTextWidthInLineRange(int startVisualLine, int endVisualLine) {
    getSoftWrapModel().prepareToMapping();
    int maxWidth = 0;
    DocumentText document = myDocument.getDocumentText();
    VisualLinesIterator iterator = new VisualLinesIterator(document, this, startVisualLine);
    while (!iterator.atEnd() && iterator.getVisualLine() <= endVisualLine) {
      int width = mySizeManager.getVisualLineWidth(iterator, false);
      maxWidth = Math.max(maxWidth, width);
      iterator.advance();
    }
    return maxWidth;
  }

  @Nullable StandaloneTextLayout getPrefixLayout() {
    FoldRegion[] topLevelRegions = getFoldingModel().fetchTopLevel();
    if (topLevelRegions != null && topLevelRegions.length > 0) {
      FoldRegion firstRegion = topLevelRegions[0];
      if (firstRegion instanceof CustomFoldRegion && firstRegion.getStartOffset() == 0) {
        return null; // prefix is hidden
      }
    }
    return getOrComputePrefixLayout();
  }

  EditorImpl getEditor() {
    return myEditor;
  }

  DocumentEx getDocument() {
    return myDocument;
  }

  FoldingModelInternal getFoldingModel() {
    return myEditorModel.getFoldingModel();
  }

  InlayModelEx getInlayModel() {
    return myEditorModel.getInlayModel();
  }

  SoftWrapModelImpl getSoftWrapModel() {
    return (SoftWrapModelImpl)myEditorModel.getSoftWrapModel();
  }

  MarkupModelEx getFilteredDocumentMarkupModel() {
    return myEditorModel.getDocumentMarkupModel();
  }

  MarkupModelEx getMarkupModel() {
    return myEditorModel.getEditorMarkupModel();
  }

  CaretModelImpl getCaretModel() {
    return (CaretModelImpl)myEditorModel.getCaretModel();
  }

  SelectionModel getSelectionModel() {
    return myEditorModel.getSelectionModel();
  }

  EditorHighlighter getHighlighter() {
    return myEditorModel.getHighlighter();
  }

  FocusModeModel getFocusModel() {
    return myEditorModel.getFocusModel();
  }

  ScrollingModel getScrollingModel() {
    return myEditorModel.getScrollingModel();
  }

  EditorSizeManager getSizeManager() {
    return mySizeManager;
  }

  /**
   * Gives the cache of the layouts that the current paint reads.
   * While the sticky lines panel paints a line of an editor with a font size in em, it gives the layouts of the panel.
   * Otherwise, it gives the layouts of the editor.
   */
  TextLayoutCache getTextLayoutCache() {
    if (isStickyLayout()) {
      return getStickyTextLayoutCache();
    }
    return myTextLayoutCache;
  }

  /**
   * Tells whether the current paint lays out the text of the sticky lines panel at the editor font size.
   * These layouts do not describe the lines of the editor, so they go to a cache of their own.
   */
  boolean isStickyLayout() {
    return myEditor.isStickyLinePainting() && getFontResolver().hasFontSizeEm();
  }

  /**
   * Tells whether a font size in em changes the size of the text, see {@link com.intellij.openapi.editor.markup.FontSizeEm}.
   * When the font families are off, the text keeps the editor font size.
   */
  @ApiStatus.Internal
  public boolean resizesText() {
    return getFontResolver().resizesText();
  }

  /**
   * Returns the headroom and the footroom of the tall lines that the snapshot holds, see {@link EditorViewSnapshot#lineRooms()}.
   */
  @ApiStatus.Internal
  public LineRooms getLineRooms() {
    return mySnapshot.lineRooms();
  }

  /**
   * Puts {@code lineRooms} into the snapshot, see {@link com.intellij.openapi.editor.impl.EditorLineMetrics}.
   */
  @ApiStatus.Internal
  @RequiresEdt
  public void publishLineRooms(LineRooms lineRooms) {
    SNAPSHOT_UPDATER.updateAndGet(this, snapshot -> snapshot.withLineRooms(lineRooms));
  }

  private TextLayoutCache getStickyTextLayoutCache() {
    TextLayoutCache cache = myStickyTextLayoutCache;
    if (cache == null) {
      cache = createTextLayoutCache(true);
      myStickyTextLayoutCache = cache;
    }
    return cache;
  }

  private TextLayoutCache createTextLayoutCache(boolean sticky) {
    TextLayoutCache cache = new TextLayoutCache(
      this,
      mySnapshot.document(),
      new ComponentVisibilityTracker(myEditor.getContentComponent()),
      sticky
    );
    Disposer.register(this, cache);
    return cache;
  }

  float getRightAlignmentLineStartX(int visualLine, @NotNull EditorStateSnapshot state) {
    return myMapper.getRightAlignmentLineStartX(visualLine, state);
  }

  int getRightAlignmentMarginX(@NotNull EditorStateSnapshot state) {
    return myMapper.getRightAlignmentMarginX(state);
  }

  /**
   * Returns the width of the placeholder of a collapsed fold region.
   */
  @ApiStatus.Internal
  public float getCollapsedFoldRegionWidth(@NotNull FoldRegion foldRegion) {
    return VisualLineFragment.FoldRegionFragment.calculateWidthInPixels(this, foldRegion);
  }

  /**
   * Returns the layout of the placeholder of a collapsed fold region.
   * A cached layout is valid while the text layout inputs and the {@link FoldingKeys#PLACEHOLDER_ATTRIBUTES} of the region stay the same.
   * Without this key, the font style of the folding model placeholder attributes must also stay the same.
   * With this key, the color scheme gives the font style only on a cache miss.
   * A change of the color scheme gives new text layout inputs, see {@link #reinitSettings}.
   * A change of the placeholder text drops the layout, see {@link #invalidateFoldRegionLayout}.
   */
  @NotNull StandaloneTextLayout getFoldRegionLayout(@NotNull FoldRegion foldRegion) {
    EditorViewSnapshot viewSnapshot = getSnapshotForTextLayout();
    TextLayoutInputs inputs = viewSnapshot.textLayoutInputs();
    TextAttributesKey attributesKey = foldRegion.getUserData(FoldingKeys.PLACEHOLDER_ATTRIBUTES);
    FoldRegionTextLayout cached = foldRegion.getUserData(FOLD_REGION_TEXT_LAYOUT);
    if (cached == null || cached.inputs() != inputs || cached.attributesKey() != attributesKey ||
        attributesKey == null && cached.fontStyle() != getFontStyle(getFoldingModel().getPlaceholderAttributes())) {
      @FontStyle int fontStyle = getFontStyle(getPlaceholderAttributes(foldRegion));
      StandaloneTextLayout layout = layOutStandaloneText(
        viewSnapshot,
        StringUtil.replace(foldRegion.getPlaceholderText(), "\n", " "),
        fontStyle
      );
      cached = new FoldRegionTextLayout(inputs, attributesKey, fontStyle, layout);
      foldRegion.putUserData(FOLD_REGION_TEXT_LAYOUT, cached);
    }
    return cached.layout();
  }

  /**
   * Lays out a text outside the document in one font style, see {@link StandaloneTextLayout#create}.
   * The editor hears about a text that needs bidi runs.
   */
  StandaloneTextLayout layOutStandaloneText(
    EditorViewSnapshot viewSnapshot,
    CharSequence text,
    @FontStyle int fontStyle
  ) {
    StandaloneTextLayout layout = StandaloneTextLayout.create(viewSnapshot, text, fontStyle);
    if (layout.hasBidiText()) {
      myEditor.bidiTextFound();
    }
    return layout;
  }

  private static @FontStyle int getFontStyle(@Nullable TextAttributes attributes) {
    return attributes == null ? Font.PLAIN : attributes.getFontType();
  }

  /**
   * The layout of a fold placeholder, with the inputs that it was laid out with.
   */
  private record FoldRegionTextLayout(
    @NotNull TextLayoutInputs inputs,
    @Nullable TextAttributesKey attributesKey,
    @FontStyle int fontStyle,
    @NotNull StandaloneTextLayout layout
  ) {}

  /** Returns the attributes for the placeholder of {@code foldRegion}, see {@link FoldingKeys#PLACEHOLDER_ATTRIBUTES}. */
  @Nullable TextAttributes getPlaceholderAttributes(@NotNull FoldRegion foldRegion) {
    TextAttributesKey key = foldRegion.getUserData(FoldingKeys.PLACEHOLDER_ATTRIBUTES);
    return key == null ? getFoldingModel().getPlaceholderAttributes() : myEditor.getColorsScheme().getAttributes(key);
  }

  /**
   * Returns the font resolver of the current font settings.
   * {@link #reinitSettings} and a render context change build the resolver at once.
   * A reader before the first {@link #reinitSettings} creates a resolver without font families.
   */
  @NotNull EditorFontResolver getFontResolver() {
    while (true) {
      EditorViewSnapshot snapshot = mySnapshot;
      EditorFontResolver resolver = snapshot.fontResolver();
      if (resolver != EditorFontResolver.UNINITIALIZED) {
        return resolver;
      }
      EditorFontResolver newResolver = createFontResolver(snapshot.fontRenderContext(), List.of(), snapshot.gridSpec());
      if (SNAPSHOT_UPDATER.compareAndSet(this, snapshot, snapshot.withFontResolver(newResolver))) {
        return newResolver;
      }
    }
  }

  /**
   * Resolves font families values at the editor font size, see {@link #resolveTextFonts}.
   *
   * @return whether a value was new
   */
  public boolean resolveFontFamilies(Collection<FontFamilies> values) {
    return resolveTextFonts(ContainerUtil.map(values, TextFontsKey::of));
  }

  /**
   * Resolves keys: the resolver creates their fonts now, so that the layout and the paint only read them.
   * The caller then lays out the text with these keys again.
   * It is safe to call on any thread.
   *
   * @return whether a key was new
   * @see EditorFontResolver#withKeys
   */
  public boolean resolveTextFonts(Collection<TextFontsKey> keys) {
    while (true) {
      EditorViewSnapshot snapshot = mySnapshot;
      EditorFontResolver resolver = snapshot.fontResolver();
      if (resolver == EditorFontResolver.UNINITIALIZED) {
        getFontResolver();
        continue;
      }
      EditorFontResolver newResolver = resolver.withKeys(keys);
      if (newResolver == resolver) {
        return false;
      }
      if (SNAPSHOT_UPDATER.compareAndSet(this, snapshot, snapshot.withFontResolver(newResolver))) {
        return true;
      }
    }
  }

  /**
   * Creates the font resolver of the current font settings for the render context.
   * It resolves the font families, the font families of the text attributes of the scheme, and the font families of the editor highlighter.
   * See {@link EditorColorsScheme#getTextAttributesFontFamilies()} and {@link EditorHighlighter#getTextAttributesFontFamilies()}.
   * So the text of the editor highlighter gets the fonts of its font families.
   * Like {@link #createNewMetrics}, it can run on any thread.
   */
  private @NotNull EditorFontResolver createFontResolver(
    FontRenderContext context,
    Collection<TextFontsKey> keys,
    @Nullable CharacterGridSpec gridSpec
  ) {
    EditorColorsScheme colorsScheme = myEditor.getColorsScheme();
    Font specialCharacterFont = myEditor.getSettings().isShowingSpecialChars() ? colorsScheme.getFont(EditorFontType.PLAIN) : null;
    boolean fontFamiliesEnabled = EditorRegistry.current().isFontFamiliesEnabled();
    return EditorFontResolver.create(
      layoutFontPreferences(colorsScheme, gridSpec),
      context,
      specialCharacterFont,
      fontFamiliesEnabled,
      withSourceFontFamilies(keys, colorsScheme)
    );
  }

  /**
   * Returns the font preferences of the text layout.
   * A grid editor, such as the terminal, has its own column spacing, so its text layout has no letter spacing.
   */
  private static @NotNull FontPreferences layoutFontPreferences(@NotNull EditorColorsScheme colorsScheme, @Nullable CharacterGridSpec gridSpec) {
    FontPreferences preferences = colorsScheme.getFontPreferences();
    if (gridSpec == null || preferences.getLetterSpacing() == 0) {
      return preferences;
    }
    FontPreferences current = preferences.getSnapshot();
    if (current instanceof FontPreferencesSnapshot snapshot) {
      return snapshot.withLetterSpacing(0);
    }
    return current;
  }

  /**
   * Returns true when the text layout adds a letter spacing, see {@link FontPreferences#getLetterSpacing()}.
   */
  public boolean hasLetterSpacing() {
    return layoutFontPreferences(myEditor.getColorsScheme(), mySnapshot.gridSpec()).getLetterSpacing() != 0;
  }

  private Collection<TextFontsKey> withSourceFontFamilies(Collection<TextFontsKey> keys, EditorColorsScheme scheme) {
    Set<FontFamilies> schemeFontFamilies = scheme.getTextAttributesFontFamilies();
    Set<FontFamilies> highlighterFontFamilies = myEditor.getHighlighter().getTextAttributesFontFamilies();
    if (schemeFontFamilies.isEmpty() && highlighterFontFamilies.isEmpty()) {
      return keys;
    }
    List<TextFontsKey> result = new ArrayList<>(keys);
    for (FontFamilies fontFamilies : schemeFontFamilies) {
      result.add(TextFontsKey.of(fontFamilies));
    }
    for (FontFamilies fontFamilies : highlighterFontFamilies) {
      result.add(TextFontsKey.of(fontFamilies));
    }
    return result;
  }

  /**
   * Returns the content component insets from the snapshot. The caller owns the result.
   * The snapshot takes new insets at a border change, at a UI update, when the editor becomes showing,
   * and at each call of {@link #updateInsets}.
   */
  public Insets getInsets() {
    return mySnapshot.insets().toInsets();
  }

  private @NotNull EditorInsets readInsets() {
    Insets insets = myEditor.getContentComponent().getInsets();
    return new EditorInsets(insets.top, insets.left, insets.bottom, insets.right);
  }

  /**
   * Puts the current insets of the content component into the snapshot.
   * Returns true when they differ from the insets of the previous snapshot.
   */
  public boolean updateInsets() {
    EditorInsets insets = readInsets();
    EditorViewSnapshot previous = SNAPSHOT_UPDATER.getAndUpdate(this, snapshot -> snapshot.withInsets(insets));
    return !previous.insets().equals(insets);
  }

  /**
   * Describes how the snapshot insets differ from the content component insets.
   * Returns null when they are equal.
   */
  public @Nullable String findInsetsMismatch() {
    EditorInsets snapshotInsets = mySnapshot.insets();
    EditorInsets componentInsets = readInsets();
    if (snapshotInsets.equals(componentInsets)) {
      return null;
    }
    return "The content component insets changed without an event that updates the snapshot." +
           " Snapshot: " + snapshotInsets +
           ", component: " + componentInsets +
           ", border: " + describeBorder(myEditor.getContentComponent().getBorder());
  }

  /**
   * Reports a result of {@link #findInsetsMismatch}.
   * It is an error in tests and in the internal mode, and a warning elsewhere.
   */
  public static void reportInsetsMismatch(@Nullable String mismatch) {
    if (mismatch == null) {
      return;
    }
    reportContractViolation(mismatch);
  }

  /**
   * Reports a broken contract of the view snapshot or of a cache that reads it.
   * It is an error with the attachments in tests and in the internal mode, and a warning elsewhere.
   */
  static void reportContractViolation(@NotNull String message, Attachment @NotNull ... attachments) {
    Application application = ApplicationManager.getApplication();
    if (application.isUnitTestMode() || application.isInternal()) {
      LOG.error(message, new Throwable(message), attachments);
    } else {
      LOG.warn(message);
    }
  }

  private static String describeBorder(@Nullable Border border) {
    if (border == null) {
      return "null";
    }
    if (border instanceof CompoundBorder compound) {
      String outside = describeBorder(compound.getOutsideBorder());
      String inside = describeBorder(compound.getInsideBorder());
      return "CompoundBorder(" + outside + ", " + inside + ")";
    }
    return border.getClass().getName();
  }

  private void runPaintCallback() {
    Runnable callback = mySnapshot.paintCallback();
    if (callback != null) {
      callback.run();
    }
  }

  public float getPlainSpaceWidth() {
    return getSnapshotWithMetrics().plainSpaceWidth();
  }

  /**
   * Returns the editor font size of the colors scheme that the current metrics were measured with.
   */
  int getEditorFontSize() {
    return getSnapshotWithMetrics().metrics().editorFontSize();
  }

  public int getCaretHeight() {
    return getSnapshotWithMetrics().caretHeight();
  }

  public int getLineHeight() {
    return getSnapshotWithMetrics().lineHeight();
  }

  public int getDescent() {
    return getSnapshotWithMetrics().descent();
  }

  public int getCharHeight() {
    return getSnapshotWithMetrics().charHeight();
  }

  public int getAscent() {
    return getSnapshotWithMetrics().ascent();
  }

  public int getTopOverhang() {
    return getSnapshotWithMetrics().topOverhang();
  }

  /**
   * Returns the ascent of the glyphs of the editor font, without the line spacing.
   */
  @ApiStatus.Internal
  public int getGlyphAscent() {
    return getSnapshotWithMetrics().glyphAscent();
  }

  /**
   * Returns the descent of the glyphs of the editor font, without the line spacing.
   */
  @ApiStatus.Internal
  public int getGlyphDescent() {
    return getSnapshotWithMetrics().glyphDescent();
  }

  public int getBottomOverhang() {
    return getSnapshotWithMetrics().bottomOverhang();
  }

  public int getTabSize() {
    return mySnapshot.tabSize();
  }

  /**
   * Returns the width estimate of the widest character in the editor fonts and in the resolved font families.
   * The width estimates before the layout use it.
   */
  float getMaxCharWidth() {
    return getSnapshotWithMetrics().maxCharWidth();
  }

  /**
   * Returns the metrics of the editor fonts. They do not cover the font families of the text.
   */
  EditorViewMetrics getMetrics() {
    return getSnapshotWithMetrics().metrics();
  }

  public int getBidiFlags() {
    return mySnapshot.bidiFlags();
  }

  public boolean isRtlEnabled() {
    return mySnapshot.rtlEnabled();
  }

  /**
   * Returns whether the text of other visual lines can reach into the line box of the visual line.
   * The editor fonts reach only with a line spacing below 1.
   * The fonts of font families reach from the lines nearby, when they are taller than the line box.
   * A line outside the visible area is not painted, so it does not count.
   * A visible line with an unknown layout counts, because its old pixels can still be on the screen.
   */
  @RequiresEdt
  public boolean isOverhungByOtherLines(int visualLine) {
    EditorViewSnapshot current = getSnapshotWithMetrics();
    EditorViewMetrics metrics = current.metrics();
    if (metrics.topOverhang() > 0 || metrics.bottomOverhang() > 0) {
      return true; // the editor fonts reach outside their own line box
    }
    int topOverhang = Math.max(0, current.topOverhang());
    int bottomOverhang = Math.max(0, current.bottomOverhang());
    if (topOverhang == 0 && bottomOverhang == 0) {
      return false; // no resolved font family is taller than the line box
    }
    assertNotInBulkMode();
    DocumentText document = myDocument.getDocumentText();
    int[] lineRange = myMapper.visualLineToYRange(document, visualLine);
    Rectangle visibleArea = myEditor.getScrollingModel().getVisibleArea();
    int top = Math.max(visibleArea.y, lineRange[0] - bottomOverhang);
    int bottom = Math.min(visibleArea.y + visibleArea.height, lineRange[1] + topOverhang);
    VisualLinesIterator iterator = new VisualLinesIterator(document, this, yToVisualLine(top));
    while (!iterator.atEnd() && iterator.getY() < bottom) {
      int line = iterator.getVisualLine();
      if (line != visualLine && !iterator.isCustomFoldRegionLine()) {
        boolean above = line < visualLine;
        int gap = above ? lineRange[0] - iterator.getY() - iterator.getLineHeight() : iterator.getY() - lineRange[1];
        if (getFontFamiliesOverhang(iterator, above, current) > gap) {
          return true; // a painted line nearby reaches across the gap into the line box
        }
      }
      iterator.advance();
    }
    return false; // no painted line nearby reaches into the line box
  }

  /**
   * Returns the current snapshot with all its lazy values: the metrics, the font resolver and the prefix layout.
   * It computes the values that the snapshot does not have yet.
   */
  public @NotNull EditorViewSnapshot getSnapshot() {
    while (true) {
      EditorViewSnapshot snapshot = mySnapshot;
      if (snapshot.metrics() != EditorViewMetrics.UNINITIALIZED &&
          snapshot.fontResolver() != EditorFontResolver.UNINITIALIZED &&
          snapshot.prefixLayout() != StandaloneTextLayout.UNINITIALIZED) {
        return snapshot;
      }
      initAllLazyFields();
    }
  }

  private void initAllLazyFields() {
    getOrComputePrefixLayout();
  }

  private @NotNull FontRenderContext readFontRenderContext(@NotNull EditorViewSnapshot snapshot) {
    FontRenderContext oldContext = snapshot.fontRenderContext();
    FontRenderContext context = computeFontRenderContext(oldContext, null);
    FontRenderContext newFontRenderContext = context != null ? context : oldContext;
    return newFontRenderContext;
  }

  private static int readBidiFlags(@NotNull SettingsSnapshot settings) {
    return switch (settings.getBidiTextDirection()) {
      case LTR -> Bidi.DIRECTION_LEFT_TO_RIGHT;
      case RTL -> Bidi.DIRECTION_RIGHT_TO_LEFT;
      default -> Bidi.DIRECTION_DEFAULT_LEFT_TO_RIGHT;
    };
  }

  /**
   * Reads the tab size, and keeps it positive, because a setter of the settings accepts any value.
   */
  private static int readTabSize(@NotNull SettingsSnapshot settings) {
    return Math.max(1, settings.getTabSize());
  }

  /**
   * Returns the prefix layout, and computes it when the snapshot holds {@link StandaloneTextLayout#UNINITIALIZED}.
   */
  private @Nullable StandaloneTextLayout getOrComputePrefixLayout() {
    while (true) {
      EditorViewSnapshot snapshot = getSnapshotForTextLayout();
      StandaloneTextLayout layout = snapshot.prefixLayout();
      if (layout != StandaloneTextLayout.UNINITIALIZED) {
        return layout;
      }
      String prefixText = snapshot.prefixText();
      TextAttributes attributes = snapshot.prefixAttributes();
      // setPrefix rejects a text without attributes, so the last test only makes the null safety local.
      StandaloneTextLayout newPrefixLayout = prefixText == null || prefixText.isEmpty() || attributes == null
                                             ? null
                                             : layOutStandaloneText(snapshot, prefixText, attributes.getFontType());
      EditorViewSnapshot newSnapshot = snapshot.withPrefixLayout(newPrefixLayout);
      if (SNAPSHOT_UPDATER.compareAndSet(this, snapshot, newSnapshot)) {
        return newPrefixLayout;
      }
    }
  }

  /**
   * Returns how far the text of the visual line of the iterator reaches below its line box, or with {@code above} false, above it.
   * A collapsed fold shows only the first and the last logical line. An unknown layout reaches any distance.
   */
  private int getFontFamiliesOverhang(VisualLinesIterator iterator, boolean above, EditorViewSnapshot current) {
    int first = getFontFamiliesMetric(iterator.getStartLogicalLine(), above);
    int last = getFontFamiliesMetric(iterator.getEndLogicalLine(), above);
    if (first < 0 || last < 0) {
      return Integer.MAX_VALUE;
    }
    return Math.max(first, last) - (above ? current.descent() : current.ascent());
  }

  /**
   * Returns the largest descent, or with {@code descent} false the largest ascent, of the font families of the cached layout
   * of the logical line, or -1 when it is unknown.
   */
  private int getFontFamiliesMetric(int logicalLine, boolean descent) {
    DocumentLineLayout layout = myTextLayoutCache.getCachedLineLayout(logicalLine);
    return layout == null ? -1 : layout.getFontFamiliesMetric(descent);
  }

  /**
   * Returns the current snapshot with its metrics, and measures them when the snapshot has none.
   * It leaves the font resolver and the prefix layout alone.
   */
  @NotNull EditorViewSnapshot getSnapshotWithMetrics() {
    while (true) {
      EditorViewSnapshot snapshot = mySnapshot;
      EditorViewMetrics metrics = snapshot.metrics();
      if (metrics != EditorViewMetrics.UNINITIALIZED) {
        return snapshot;
      }
      EditorViewMetrics newMetrics = createNewMetrics(snapshot);
      EditorViewSnapshot newSnapshot = snapshot.withMetrics(newMetrics);
      if (SNAPSHOT_UPDATER.compareAndSet(this, snapshot, newSnapshot)) {
        return newSnapshot;
      }
    }
  }

  /**
   * Returns the current snapshot with its metrics and its font resolver, the values that a text layout reads.
   * It computes the values that the snapshot does not have yet, but not the prefix layout.
   * A text layout can call it, also the layout of the prefix.
   */
  @NotNull EditorViewSnapshot getSnapshotForTextLayout() {
    while (true) {
      EditorViewSnapshot snapshot = mySnapshot;
      if (snapshot.metrics() != EditorViewMetrics.UNINITIALIZED &&
          snapshot.fontResolver() != EditorFontResolver.UNINITIALIZED) {
        return snapshot;
      }
      getSnapshotWithMetrics();
      getFontResolver();
    }
  }

  /**
   * Returns the current snapshot as it is. It computes none of the lazy values: the metrics, the font resolver and the prefix layout.
   */
  @NotNull EditorViewSnapshot getPublishedSnapshot() {
    return mySnapshot;
  }

  /**
   * Measures the font-derived metrics of the editor.
   * <p>
   * Runs on whatever thread first finds the metrics uninitialized, and a background reader can be that thread.
   * The AWT side tolerates that: the font render context comes from {@code snapshot}, no component is touched,
   * and the JDK font APIs measure concurrently. A reader racing a change of the colors scheme can measure the old
   * scheme. The fonts of one scheme are consistent, because {@code EditorColorSchemeDelegate} publishes them in one
   * snapshot. Wrong metrics cost no corrupt state, and they last only until the reinit after the change resets them.
   */
  private @NotNull EditorViewMetrics createNewMetrics(@NotNull EditorViewSnapshot snapshot) {
    Editor editor = myEditor;
    EditorColorsScheme colorsScheme = editor.getColorsScheme();
    return measureMetrics(
      colorsScheme,
      snapshot.fontRenderContext(),
      layoutFontPreferences(colorsScheme, snapshot.gridSpec()).getLetterSpacing(),
      editor.isOneLineMode(),
      editor.getSettings().isFullLineHeightCursor()
    );
  }

  /**
   * Measures the metrics of the editor font of {@code colorsScheme}. It reads no editor, so the font warm-up can call it.
   */
  static @NotNull EditorViewMetrics measureMetrics(
    @NotNull EditorColorsScheme colorsScheme,
    @NotNull FontRenderContext fontRenderContext,
    float letterSpacingRatio,
    boolean editorOneLineMode,
    boolean fullLineHeightCursor
  ) {
    FontLayoutService fontLayout = FontLayoutService.getInstance();
    Font font = colorsScheme.getFont(EditorFontType.PLAIN);
    FontMetrics fm = FontInfo.getFontMetrics(font, fontRenderContext);
    // The fonts have no letter spacing, so the metrics add it as FontInfo.charWidth2D does
    float letterSpacing = FontInfo.letterSpacingPixels(letterSpacingRatio, font.getSize2D(), fontRenderContext);
    float width = fontLayout.charWidth2D(fm, ' ') + letterSpacing;

    float newPlainSpaceWidth = width > 0 ? width : 1;
    int newCharHeight = fontLayout.charWidth(fm, 'a');

    float verticalScalingFactor = editorOneLineMode ? 1 : getVerticalScalingFactor(colorsScheme);
    int fontMetricsHeight = fontLayout.getHeight(fm);
    int lineHeight = getLineHeight(font, fontRenderContext, fontMetricsHeight, verticalScalingFactor);
    int newLineHeight = Math.max(1, lineHeight);

    int descent = fontLayout.getDescent(fm);
    int newDescent = descent + (newLineHeight - fontMetricsHeight) / 2;
    int newTopOverhang = fontMetricsHeight - newLineHeight + newDescent - descent;
    int newBottomOverhang = descent - newDescent;
    int newCaretHeight = fullLineHeightCursor ? newLineHeight : newLineHeight + newTopOverhang + newBottomOverhang;
    // A full line height caret starts at the line top, so it overhangs nothing.
    int newCaretTopOverhang = fullLineHeightCursor ? 0 : newTopOverhang;

    // assuming that bold italic 'W' gives a good approximation of font's widest character
    FontMetrics fmBI = FontInfo.getFontMetrics(colorsScheme.getFont(EditorFontType.BOLD_ITALIC), fontRenderContext);
    float newMaxCharWidth = fontLayout.charWidth2D(fmBI, 'W') + letterSpacing;
    int newCapHeight = (int)font.createGlyphVector(fontRenderContext, "H").getVisualBounds().getHeight();

    return new EditorViewMetrics(
      /* editorFontSize= */ colorsScheme.getEditorFontSize(),
      /* plainSpaceWidth= */ newPlainSpaceWidth,
      /* lineHeight= */ newLineHeight,
      /* descent= */ newDescent,
      /* ascent= */ newLineHeight - newDescent,
      /* charHeight= */ newCharHeight,
      /* maxCharWidth= */ newMaxCharWidth,
      /* capHeight= */ newCapHeight,
      /* topOverhang= */ newTopOverhang,
      /* bottomOverhang= */ newBottomOverhang,
      /* caretHeight= */ newCaretHeight,
      /* caretTopOverhang= */ newCaretTopOverhang
    );
  }

  /**
   * Computes the font render context.
   *
   * @param oldContext the current context, or null before the first computation
   * @param context    the new context, or null to read the context from the content component
   * @return the normalized context, or null when the context did not change
   */
  private @Nullable FontRenderContext computeFontRenderContext(
    @Nullable FontRenderContext oldContext,
    @Nullable FontRenderContext context
  ) {
    boolean fromComponent = context == null;
    FontRenderContext contextToSet = fromComponent ? readFontRenderContext() : context;
    if (areEqualContexts(oldContext, contextToSet)) {
      return null;
    }
    return normalizeFontRenderContext(contextToSet, fromComponent);
  }

  /**
   * Reads the font render context from the content component.
   * <p>
   * The component supplies no context on some platforms. The default context replaces it then. The editor
   * keeps the default context until the component supplies a real one.
   */
  private @NotNull FontRenderContext readFontRenderContext() {
    return FontInfo.getFontRenderContext(myEditor.getContentComponent());
  }

  /**
   * Replaces a degenerate transform, then applies the fractional metrics hint of the UI settings.
   *
   * @param fromComponent true when the content component supplied the context. It only marks the log message.
   */
  static @NotNull FontRenderContext normalizeFontRenderContext(
    @NotNull FontRenderContext context,
    boolean fromComponent
  ) {
    FontRenderContext result = context;
    AffineTransform transform = result.getTransform();
    if (transform.getDeterminant() == 0) {
      LOG.error(
        "Incorrect transform in FontRenderContext" +
        (fromComponent ? " obtained from component" : "") +
        ": " + transform
      );
      result = new FontRenderContext(
        new AffineTransform(),
        result.getAntiAliasingHint(),
        result.getFractionalMetricsHint()
      );
    }
    Object fmHint = UISettings.getEditorFractionalMetricsHint();
    return fmHint == result.getFractionalMetricsHint()
           ? result
           : new FontRenderContext(
             result.getTransform(),
             result.getAntiAliasingHint(),
             fmHint
           );
  }

  private void checkFontRenderContext(@Nullable FontRenderContext context) {
    if (!updateFontRenderContext(context)) {
      return;
    }
    invalidateAnimationCaches(null);
    resetTextLayoutCaches(mySnapshot.document());
    getSoftWrapModel().onTextWidthsChanged();
    getFoldingModel().updateCachedOffsets();
    myEditor.getLineMetrics().invalidate();
    myEditor.getLineMetrics().update();
    // TODO IJPL-255731: also invalidate the cached visual line widths of mySizeManager.
    //  They keep the values that the old context measured. Use invalidateRange, never reset,
    //  because reset reaches offsetToVisualLine, which throws in bulk and batch inlay mode.
  }

  /**
   * Puts a new font render context in the snapshot, and drops the metrics and the prefix layout with it.
   *
   * @return true when the context changed. The caller must then rebuild every cache that holds measured text.
   */
  private boolean updateFontRenderContext(@Nullable FontRenderContext context) {
    while (true) {
      EditorViewSnapshot snapshot = mySnapshot;
      FontRenderContext newContext = computeFontRenderContext(snapshot.fontRenderContext(), context);
      if (newContext == null) {
        return false;
      }
      EditorViewSnapshot newSnapshot = snapshot
        .withFontRenderContext(newContext)
        .withMetrics(EditorViewMetrics.UNINITIALIZED)
        .withFontResolver(createFontResolver(newContext, snapshot.fontResolver().resolvedKeys(), snapshot.gridSpec()))
        .withPrefixLayout(StandaloneTextLayout.UNINITIALIZED);
      if (SNAPSHOT_UPDATER.compareAndSet(this, snapshot, newSnapshot)) {
        return true;
      }
    }
  }

  private void assertNotInBulkMode() {
    if (myDocument instanceof DocumentImpl impl) {
      impl.assertNotInBulkUpdate();
    } else if (myDocument.isInBulkUpdate()) {
      throw new IllegalStateException("Current operation is not permitted in bulk mode");
    }
    if (getInlayModel().isInBatchMode()) {
      throw new IllegalStateException("Current operation is not permitted during batch inlay update");
    }
  }

  private static int getLineHeight(
    @NotNull Font font,
    @NotNull FontRenderContext fontRenderContext,
    int fontMetricsHeight,
    float verticalScalingFactor
  ) {
    EditorRegistry registry = EditorRegistry.current();
    if (registry.isXcodeVerticalSpacing()) {
      //Here we approximate line calculation to the variant used in Xcode 9 editor
      LineMetrics metrics = font.getLineMetrics("", fontRenderContext);
      double height = Math.ceil(metrics.getHeight()) + metrics.getLeading();
      double delta = verticalScalingFactor - 1;
      int spacing;
      if (Math.round((height * delta) / 2) <= 1) {
        spacing = delta > 0 ? 2 : 0;
      } else {
        spacing = ((int)Math.ceil((height * delta) / 2)) * 2;
      }
      return (int)Math.ceil(height) + spacing;
    }
    if (registry.isVerticalSpacingRoundingCorrect()) {
      if (verticalScalingFactor == 1f) {
        return fontMetricsHeight;
      } else {
        Font scaledFont = font.deriveFont(font.getSize() * verticalScalingFactor);
        FontMetrics scaledMetrics = FontInfo.getFontMetrics(scaledFont, fontRenderContext);
        return FontLayoutService.getInstance().getHeight(scaledMetrics);
      }
    }
    return (int)Math.ceil(fontMetricsHeight * verticalScalingFactor);
  }

  private static float getVerticalScalingFactor(@NotNull EditorColorsScheme colorsScheme) {
    float lineSpacing = colorsScheme.getLineSpacing();
    return lineSpacing > 0 ? lineSpacing : 1;
  }

  private static void checkPrefixAttributes(@Nullable String prefixText, @Nullable TextAttributes attributes) {
    if (prefixText != null && !prefixText.isEmpty() && attributes == null) {
      throw new IllegalArgumentException("A prefix with a text needs attributes. The text is: " + prefixText);
    }
  }

  private static boolean areEqualContexts(FontRenderContext c1, FontRenderContext c2) {
    if (c1 == c2) return true;
    if (c1 == null || c2 == null) return false;
    // We ignore fractional metrics aspect of contexts, because we it's not changing during editor's lifecycle.
    // And it has different values for component graphics (ON/OFF) and component's font metrics (DEFAULT), causing
    // unnecessary layout cache resets.
    return c1.getTransform().equals(c2.getTransform()) && c1.getAntiAliasingHint().equals(c2.getAntiAliasingHint());
  }
}
