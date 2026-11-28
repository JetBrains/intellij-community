// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl.view;

import com.intellij.openapi.editor.ex.DocumentText;
import com.intellij.openapi.editor.ex.DocumentTextUtil;
import com.intellij.openapi.editor.impl.FontFallbackIterator;
import com.intellij.openapi.util.Ref;
import com.intellij.util.DocumentInternalUtil;
import com.intellij.util.text.CharArrayUtil;
import com.intellij.util.ui.JdkConstants.FontStyle;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.text.Bidi;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.function.Consumer;

/**
 * Layout of a single line of document text. Consists of a series of BidiRuns, which, in turn, consist of LineFragments.
 * LineFragments within BidiRun are grouped into Chunks for performance reasons, glyph layout is performed per-Chunk, and only
 * for required Chunks.
 */
sealed abstract class LineLayout permits SingleChunkLayout, MultiChunkLayout, LineLayoutWithSize {

  /**
   * Creates a layout for a fragment of text from editor.
   * <p>
   * Reads a logical line from {@code document}, uses editor highlighting/attributes lazily, and can skip bidi analysis
   */
  static @NotNull LineLayout createForDocumentLine(
    @NotNull EditorView view,
    @NotNull DocumentText document,
    int line,
    boolean skipBidiLayout
  ) {
    List<LineBidiRun> runs = createRunsForDocumentLine(view, document, line, skipBidiLayout);
    LogicalPositionCache logicalPositionCache = view.getLogicalPositionCache();
    EndColumnSource endColumnSource = (run, _) -> logicalPositionCache.offsetToLogicalColumn(line, run.getEndOffset());
    return createLayout(runs, endColumnSource);
  }

  /**
   * Creates a layout for an arbitrary piece of text (using a common font style).
   * <p>
   * Lays out supplied text eagerly with one font style, performs bidi independently of document highlighting, and precomputes width.
   * It takes the view values from {@code viewSnapshot}.
   * The snapshot must have metrics and a font resolver, see {@link EditorView#getSnapshotForTextLayout}.
   */
  static @NotNull LineLayout createForStandaloneText(
    @NotNull EditorView view,
    @NotNull EditorViewSnapshot viewSnapshot,
    @NotNull CharSequence text,
    @FontStyle int fontStyle
  ) {
    if (text.isEmpty()) {
      return new LineLayoutWithSize(new SingleChunkLayout(null));
    }
    List<LineBidiRun> runs = createRunsForStandaloneText(view, viewSnapshot, text, fontStyle);
    EndColumnSource endColumnSource = (run, startColumn) -> DocumentInternalUtil.calcLogicalColumn(
      text,
      run.getStartOffset(),
      startColumn,
      run.getEndOffset(),
      viewSnapshot.tabSize()
    );
    LineLayout delegate = createLayout(runs, endColumnSource);
    return new LineLayoutWithSize(delegate);
  }

  abstract void forEachChunk(@NotNull Consumer<? super LineChunk> action);

  /**
   * Returns the largest descent, or with {@code descent} false the largest ascent, of the font families of the chunks
   * that were laid out, see {@link LineChunk#getFontFamiliesDescent()}.
   * Returns -1 when no chunk was laid out, and 0 for a line without chunks.
   */
  final int getFontFamiliesMetric(boolean descent) {
    Ref<Integer> max = Ref.create(-1);
    Ref<Boolean> hasChunks = Ref.create(false);
    forEachChunk(chunk -> {
      hasChunks.set(true);
      max.set(Math.max(max.get(), descent ? chunk.getFontFamiliesDescent() : chunk.getFontFamiliesAscent()));
    });
    return hasChunks.get() ? max.get() : 0;
  }

  abstract boolean isLtr();

  abstract boolean isRtlLocation(int offset, boolean leanForward);

  abstract int findNearestDirectionBoundary(int offset, boolean lookForward);

  abstract LineBidiRun @NotNull [] getRunsInLogicalOrder();

  abstract LineBidiRun @NotNull [] getRunsInVisualOrder();

  float getWidth() {
    throw new RuntimeException("This LineLayout instance doesn't have precalculated width");
  }

  Iterable<PositionedLineFragment> getFragmentsInVisualOrder(float startX) {
    return () -> new VisualOrderIterator(null, null, 0, 0, 0, startX, getRunsInVisualOrder());
  }

  /**
   * If {@code quickEvaluationListener} is provided, quick approximate iteration becomes enabled, listener will be invoked
   * if approximation will in fact be used during width calculation.
   */
  Iterator<PositionedLineFragment> getFragmentsInVisualOrder(
    @NotNull EditorView view,
    @NotNull DocumentText document,
    int line,
    int startOffset,
    int endOffset,
    int startVisualColumn,
    float startX,
    @Nullable Runnable quickEvaluationListener
  ) {
    assert startOffset <= endOffset;
    int lineStartOffset = document.lineStartOffset(line);
    assert !DocumentTextUtil.isInsideSurrogatePair(document, lineStartOffset + startOffset);
    assert !DocumentTextUtil.isInsideSurrogatePair(document, lineStartOffset + endOffset);
    LineBidiRun[] runs;
    if (startOffset == endOffset) {
      runs = LineBidiRun.EMPTY_ARRAY;
    } else {
      List<LineBidiRun> runList = new ArrayList<>();
      for (LineBidiRun run : getRunsInLogicalOrder()) {
        if (run.getEndOffset() <= startOffset) {
          continue;
        }
        if (run.getStartOffset() >= endOffset) {
          break;
        }
        LineBidiRun subRun = run.subRun(view, document, line, startOffset, endOffset, quickEvaluationListener);
        runList.add(subRun);
      }
      runs = runList.toArray(LineBidiRun.EMPTY_ARRAY);
    }
    reorderRunsVisually(runs);
    return new VisualOrderIterator(view, document, line, startOffset, startVisualColumn, startX, runs);
  }

  private static List<LineBidiRun> createRunsForDocumentLine(
    @NotNull EditorView view,
    @NotNull DocumentText document,
    int line,
    boolean skipBidiLayout
  ) {
    int lineStartOffset = document.lineStartOffset(line);
    int lineEndOffset = document.lineEndOffset(line);
    if (lineEndOffset <= lineStartOffset) {
      return Collections.emptyList();
    }
    if (skipBidiLayout) {
      return Collections.singletonList(new LineBidiRun(lineEndOffset - lineStartOffset));
    }
    char[] chars = CharArrayUtil.fromSequence(document.chars(), lineStartOffset, lineEndOffset);
    EditorViewSnapshot viewSnapshot = view.getPublishedSnapshot();
    return BidiRunUtil.createRuns(view, viewSnapshot.rtlEnabled(), viewSnapshot.bidiFlags(), chars, lineStartOffset);
  }

  private static List<LineBidiRun> createRunsForStandaloneText(
    @NotNull EditorView view,
    @NotNull EditorViewSnapshot viewSnapshot,
    @NotNull CharSequence text,
    @FontStyle int fontStyle
  ) {
    EditorFontResolver fontResolver = viewSnapshot.fontResolver();
    FontFallbackIterator ffi = new FontFallbackIterator(
      fontResolver.editorFonts(),
      fontResolver.fontRenderContext(),
      fontStyle
    );
    char[] chars = CharArrayUtil.fromSequence(text);
    List<LineBidiRun> runs = BidiRunUtil.createRuns(view, viewSnapshot.rtlEnabled(), viewSnapshot.bidiFlags(), chars, -1);
    for (LineBidiRun run : runs) {
      for (LineChunk chunk : run.getChunks(text, 0)) {
        chunk.addFragments(chars, run.getLevel(), ffi, viewSnapshot);
      }
    }
    return runs;
  }

  /**
   * Creates the layout of the runs of a text. {@code endColumnSource} gives the logical column at the end of a run.
   */
  private static @NotNull LineLayout createLayout(@NotNull List<LineBidiRun> runs, @NotNull EndColumnSource endColumnSource) {
    if (runs.isEmpty()) {
      return new SingleChunkLayout(null);
    }
    if (runs.size() == 1) {
      LineBidiRun run = runs.getFirst();
      if (run.isSingle()) {
        return new SingleChunkLayout(run.getFirstChunk());
      }
    }
    LineBidiRun[] runArray = new LineBidiRun[runs.size()];
    int startColumn = 0;
    for (int i = 0; i < runs.size(); i++) {
      LineBidiRun run = runs.get(i);
      assert i == 0 || run.getStartOffset() == runs.get(i - 1).getEndOffset();
      boolean endColumnNeeded = run.isRtl() || i < runs.size() - 1;
      if (endColumnNeeded) {
        int endColumn = endColumnSource.endColumn(run, startColumn);
        run.setVisualStartLogicalColumn(run.isRtl() ? endColumn : startColumn);
        startColumn = endColumn;
      } else {
        run.setVisualStartLogicalColumn(startColumn);
      }
      runArray[i] = run;
    }
    LineBidiRun[] runsInVisualOrder = runArray.length > 1 ? runArray.clone() : runArray;
    reorderRunsVisually(runsInVisualOrder);
    return new MultiChunkLayout(runArray, runsInVisualOrder);
  }

  // runs are supposed to be in logical order initially
  private static void reorderRunsVisually(LineBidiRun @NotNull [] bidiRuns) {
    if (bidiRuns.length <= 1) {
      return;
    }
    byte[] levels = new byte[bidiRuns.length];
    for (int i = 0; i < bidiRuns.length; i++) {
      levels[i] = bidiRuns[i].getLevel();
    }
    Bidi.reorderVisually(levels, 0, bidiRuns, 0, levels.length);
  }

  /**
   * Gives the logical column at the end of a run, from the logical column at its start.
   */
  @FunctionalInterface
  private interface EndColumnSource {
    int endColumn(@NotNull LineBidiRun run, int startColumn);
  }
}
