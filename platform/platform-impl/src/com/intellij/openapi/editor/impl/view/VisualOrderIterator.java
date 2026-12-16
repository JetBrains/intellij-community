// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl.view;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;

final class VisualOrderIterator implements Iterator<PositionedLineFragment> {
  private final TextLayoutCache cache;
  private final EditorViewSnapshot viewSnapshot;
  private final int line;
  private final SubRun[] runs;

  private final PositionedLineFragment current;
  private int runIndex;
  private int chunkIndex;
  private int fragmentIndex;
  private int offsetInsideRun;
  private int runChunkCount;
  /**
   * The fragments of the chunk at the current position, or null before the iteration reaches the chunk.
   */
  private LineFragment @Nullable [] chunkFragments;

  VisualOrderIterator(
    @NotNull TextLayoutCache cache,
    @NotNull EditorViewSnapshot viewSnapshot,
    int line,
    int startOffset,
    int startVisualColumn,
    float startX,
    SubRun @NotNull [] runsInVisualOrder
  ) {
    this.cache = cache;
    this.viewSnapshot = viewSnapshot;
    this.line = line;
    this.runs = runsInVisualOrder;
    this.current = new PositionedLineFragment(startOffset, startVisualColumn, startX);
  }

  @Override
  public boolean hasNext() {
    LineFragment[] fragments = currentChunkFragments();
    return fragments != null && fragmentIndex < fragments.length;
  }

  @Override
  public PositionedLineFragment next() {
    LineFragment[] fragments = currentChunkFragments();
    if (fragments == null || fragmentIndex >= fragments.length) {
      throw new NoSuchElementException();
    }
    SubRun run = runs[runIndex];
    int fragmentIndexRtl = run.isRtl() ? (fragments.length - fragmentIndex - 1) : fragmentIndex;
    LineFragment fragment = fragments[fragmentIndexRtl];
    setCurrentFragment(run, fragment);
    offsetInsideRun += fragment.getLength();
    fragmentIndex++;
    if (fragmentIndex >= fragments.length) {
      fragmentIndex = 0;
      chunkIndex++;
      chunkFragments = null;
      if (chunkIndex >= runChunkCount) {
        chunkIndex = 0;
        offsetInsideRun = 0;
        runIndex++;
      }
    }
    return current;
  }

  /**
   * Gives the fragments of the chunk at the current position, or null after the last run.
   * It lays the chunk out once and keeps its fragments, also when the layout cache drops the layout of the chunk.
   */
  private LineFragment @Nullable [] currentChunkFragments() {
    LineFragment[] known = chunkFragments;
    if (known != null) {
      return known;
    }
    if (runIndex >= runs.length) {
      return null;
    }
    // run -> chunk -> fragment
    SubRun run = runs[runIndex];
    List<SubChunk> chunks = run.subChunks();
    if (chunkIndex >= chunks.size()) {
      return null;
    }
    int chunkIndexRtl = run.isRtl() ? (chunks.size() - chunkIndex - 1) : chunkIndex;
    LineFragment[] fragments = fragmentsOf(chunks.get(chunkIndexRtl), run.level());
    runChunkCount = chunks.size();
    chunkFragments = fragments;
    return fragments;
  }

  /**
   * Returns the fragments of {@code chunk} in logical order. A whole chunk gets them from the text layout cache.
   */
  private LineFragment[] fragmentsOf(SubChunk chunk, byte level) {
    return switch (chunk) {
      case LineChunk lineChunk -> cache.ensureLayout(
        lineChunk,
        viewSnapshot,
        line,
        level
      );
      case ChunkSlice slice -> slice.fragments();
    };
  }

  private void setCurrentFragment(@NotNull SubRun run, @NotNull LineFragment fragment) {
    boolean isFirstFragmentInRun = chunkIndex == 0 && fragmentIndex == 0;
    boolean isFirstFragment = runIndex == 0 && isFirstFragmentInRun;
    int startLogicalColumn = isFirstFragmentInRun
                             ? run.visualStartLogicalColumn()
                             : current.getEndLogicalColumn();
    int startVisualColumn = isFirstFragment
                            ? current.getStartVisualColumn()
                            : current.getEndVisualColumn();
    float startX = isFirstFragment
                   ? current.getStartX()
                   : current.getEndX();
    int startOffset = run.isRtl()
                      ? run.endOffset() - offsetInsideRun
                      : run.startOffset() + offsetInsideRun;
    current.setState(
      fragment,
      startOffset,
      startLogicalColumn,
      startVisualColumn,
      startX,
      run.isRtl()
    );
  }

  @Override
  public void remove() {
    throw new UnsupportedOperationException();
  }
}
