// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl.view;

import com.intellij.util.SmartList;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.function.Consumer;

final class SingleChunkLayout extends DocumentLineLayout {
  private final @Nullable LineChunk chunk;

  SingleChunkLayout(@Nullable LineChunk chunk, boolean bidiText) {
    super(bidiText);
    this.chunk = chunk;
  }

  @Override
  void forEachChunk(@NotNull Consumer<? super LineChunk> action) {
    LineChunk chunk = this.chunk;
    if (chunk != null) {
      action.accept(chunk);
    }
  }

  @Override
  int getFontFamiliesMetric(boolean descent) {
    LineChunk chunk = this.chunk;
    return chunk == null ? 0 : chunk.getFontFamiliesMetric(descent);
  }

  @Override
  boolean isLtr() {
    return true;
  }

  @Override
  boolean isRtlLocation(int offset, boolean leanForward) {
    return false;
  }

  @Override
  int findNearestDirectionBoundary(int offset, boolean lookForward) {
    return -1;
  }

  /**
   * Returns the one left-to-right part of the chunk, or no part for a line without text.
   * The range is inside the chunk, because the chunk covers the whole line.
   */
  @Override
  SubRun @NotNull [] subRuns(
    TextLayoutCache cache,
    EditorViewSnapshot viewSnapshot,
    int line,
    int startOffset,
    int endOffset,
    @Nullable Runnable quickEvaluationListener
  ) {
    LineChunk chunk = this.chunk;
    if (chunk == null) {
      return SubRun.EMPTY_ARRAY;
    }
    SubChunk subChunk = chunk.subChunk(
      cache,
      viewSnapshot,
      line,
      startOffset,
      endOffset,
      (byte) 0,
      quickEvaluationListener
    );
    int visualStartColumn = startOffset == 0 ? 0 : viewSnapshot.offsetToLogicalColumn(line, startOffset);
    SubRun subRun = new SubRun(
      startOffset,
      endOffset,
      (byte) 0,
      visualStartColumn,
      new SmartList<>(subChunk)
    );
    return new SubRun[]{subRun};
  }
}
