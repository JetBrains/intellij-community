// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl.view;

import com.intellij.openapi.editor.ex.DocumentText;
import com.intellij.openapi.editor.ex.DocumentTextUtil;
import com.intellij.util.text.CharArrayUtil;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.text.Bidi;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.function.Consumer;

/**
 * Layout of a single line of document text. Consists of a series of BidiRuns, which, in turn, consist of LineFragments.
 * LineFragments within BidiRun are grouped into Chunks for performance reasons, glyph layout is performed per-Chunk, and only
 * for required Chunks.
 */
sealed abstract class DocumentLineLayout implements DocumentLineState permits SingleChunkLayout, MultiChunkLayout {
  private final boolean bidiText;

  DocumentLineLayout(boolean bidiText) {
    this.bidiText = bidiText;
  }

  /**
   * Creates the layout of a logical line of the document text of {@code viewSnapshot}.
   * It reads the highlighting lazily, when a chunk is laid out.
   * With {@code skipBidiLayout}, the line is one left-to-right run.
   */
  static @NotNull DocumentLineLayout create(
    @NotNull EditorViewSnapshot viewSnapshot,
    int line,
    boolean skipBidiLayout
  ) {
    DocumentText document = viewSnapshot.document();
    int lineStartOffset = document.lineStartOffset(line);
    int lineEndOffset = document.lineEndOffset(line);
    if (lineEndOffset <= lineStartOffset) {
      return createLayout(
        Collections.emptyList(),
        viewSnapshot,
        line,
        false
      );
    }
    if (skipBidiLayout) {
      List<BidiRunUtil.LevelRun> runs = Collections.singletonList(
        new BidiRunUtil.LevelRun(0, lineEndOffset - lineStartOffset, (byte) 0)
      );
      return createLayout(
        runs,
        viewSnapshot,
        line,
        false
      );
    }
    char[] chars = CharArrayUtil.fromSequence(document.chars(), lineStartOffset, lineEndOffset);
    boolean bidiText = BidiRunUtil.needsBidiRuns(viewSnapshot, chars);
    List<BidiRunUtil.LevelRun> runs = BidiRunUtil.createRuns(
      viewSnapshot,
      chars,
      lineStartOffset,
      bidiText
    );
    return createLayout(
      runs,
      viewSnapshot,
      line,
      bidiText
    );
  }

  /**
   * Tells whether the text of the line needs bidi runs, see {@link BidiRunUtil#needsBidiRuns}.
   */
  boolean hasBidiText() {
    return bidiText;
  }

  abstract void forEachChunk(@NotNull Consumer<? super LineChunk> action);

  /**
   * Returns the largest descent, or with {@code descent} false the largest ascent, of the font families of the chunks
   * that were laid out, see {@link LineChunk#getFontFamiliesMetric}.
   * Returns -1 when no chunk was laid out, and 0 for a line without text.
   */
  abstract int getFontFamiliesMetric(boolean descent);

  abstract boolean isLtr();

  abstract boolean isRtlLocation(int offset, boolean leanForward);

  abstract int findNearestDirectionBoundary(int offset, boolean lookForward);

  /**
   * Returns the parts of the runs of the line from {@code startOffset} to {@code endOffset} in logical order.
   * Both offsets count from the start of the line, and the range is not empty.
   * {@code cache} must be the cache that gave this line layout.
   */
  abstract SubRun @NotNull [] subRuns(
    TextLayoutCache cache,
    EditorViewSnapshot viewSnapshot,
    int line,
    int startOffset,
    int endOffset,
    @Nullable Runnable quickEvaluationListener
  );

  /**
   * Returns the fragments of the line from {@code startOffset} to {@code endOffset} in visual order.
   * Both offsets count from the start of the line.
   * The document text and the text layout values come from {@code viewSnapshot}.
   * The snapshot must have metrics and a font resolver, see {@link EditorView#getSnapshotForTextLayout}.
   * {@code cache} must be the cache that gave this line layout, because that cache lays out the chunks and counts their use,
   * see {@link TextLayoutCache#ensureLayout}.
   * If {@code quickEvaluationListener} is provided, quick approximate iteration becomes enabled, listener will be invoked
   * if approximation will in fact be used during width calculation.
   */
  Iterator<PositionedLineFragment> getFragmentsInVisualOrder(
    @NotNull TextLayoutCache cache,
    @NotNull EditorViewSnapshot viewSnapshot,
    int line,
    int startOffset,
    int endOffset,
    int startVisualColumn,
    float startX,
    @Nullable Runnable quickEvaluationListener
  ) {
    assert startOffset <= endOffset;
    DocumentText document = viewSnapshot.document();
    int lineStartOffset = document.lineStartOffset(line);
    assert !DocumentTextUtil.isInsideSurrogatePair(document, lineStartOffset + startOffset);
    assert !DocumentTextUtil.isInsideSurrogatePair(document, lineStartOffset + endOffset);
    SubRun[] runs = startOffset == endOffset
                    ? SubRun.EMPTY_ARRAY
                    : subRuns(
                      cache,
                      viewSnapshot,
                      line,
                      startOffset,
                      endOffset,
                      quickEvaluationListener
                    );
    reorderRunsVisually(runs);
    return new VisualOrderIterator(
      cache,
      viewSnapshot,
      line,
      startOffset,
      startVisualColumn,
      startX,
      runs
    );
  }

  /**
   * Creates the layout of the level runs of a document line. The runs and their chunks come from the text of {@code viewSnapshot}.
   * {@code viewSnapshot} gives the logical column at the end of a run. {@code bidiText} is the value of {@link #hasBidiText}.
   */
  private static @NotNull DocumentLineLayout createLayout(
    @NotNull List<BidiRunUtil.LevelRun> runs,
    @NotNull EditorViewSnapshot viewSnapshot,
    int line,
    boolean bidiText
  ) {
    if (runs.isEmpty()) {
      return new SingleChunkLayout(null, bidiText);
    }
    if (runs.size() == 1) {
      BidiRunUtil.LevelRun run = runs.getFirst();
      if (run.level() == 0 && run.endOffset() <= LineBidiRun.CHUNK_CHARACTERS) {
        return new SingleChunkLayout(new LineChunk(0, run.endOffset()), bidiText);
      }
    }
    DocumentText document = viewSnapshot.document();
    CharSequence text = document.chars();
    int lineStartOffset = document.lineStartOffset(line);
    LineBidiRun[] runArray = new LineBidiRun[runs.size()];
    int startColumn = 0;
    for (int i = 0; i < runs.size(); i++) {
      BidiRunUtil.LevelRun run = runs.get(i);
      assert i == 0 || run.startOffset() == runs.get(i - 1).endOffset();
      boolean endColumnNeeded = run.isRtl() || i < runs.size() - 1;
      int visualStartColumn;
      if (endColumnNeeded) {
        int endColumn = viewSnapshot.offsetToLogicalColumn(line, run.endOffset());
        visualStartColumn = run.isRtl() ? endColumn : startColumn;
        startColumn = endColumn;
      } else {
        visualStartColumn = startColumn;
      }
      runArray[i] = LineBidiRun.create(
        run,
        visualStartColumn,
        text,
        lineStartOffset
      );
    }
    return new MultiChunkLayout(runArray, bidiText);
  }

  // runs are supposed to be in logical order initially
  private static void reorderRunsVisually(SubRun @NotNull [] bidiRuns) {
    if (bidiRuns.length <= 1) {
      return;
    }
    byte[] levels = new byte[bidiRuns.length];
    for (int i = 0; i < bidiRuns.length; i++) {
      levels[i] = bidiRuns[i].level();
    }
    Bidi.reorderVisually(levels, 0, bidiRuns, 0, levels.length);
  }
}
