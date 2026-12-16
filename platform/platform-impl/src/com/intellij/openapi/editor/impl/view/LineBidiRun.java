// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl.view;

import com.intellij.util.BitUtil;
import com.intellij.util.SmartList;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * A run of a line layout with one bidi level, and its chunks in logical order. The run and its list of chunks never change.
 * Not thread-safe, because its chunks are not.
 */
final class LineBidiRun {
  /**
   * The largest number of characters in a chunk. A chunk end moves back to a code point boundary, so a chunk can be shorter.
   */
  static final int CHUNK_CHARACTERS = 1024;

  private final List<LineChunk> chunks; // in logical order
  private final int startOffset;
  private final int endOffset;
  private final byte level;
  private final int visualStartLogicalColumn;

  private LineBidiRun(
    int startOffset,
    int endOffset,
    byte level,
    int visualStartLogicalColumn,
    List<LineChunk> chunks
  ) {
    this.chunks = chunks;
    this.startOffset = startOffset;
    this.endOffset = endOffset;
    this.level = level;
    this.visualStartLogicalColumn = visualStartLogicalColumn;
  }

  /**
   * Creates the run of {@code levelRun} with its chunks.
   * The offsets of the run count from {@code startOffsetInText} in {@code text}, which gives the code point boundaries.
   */
  static LineBidiRun create(
    BidiRunUtil.LevelRun levelRun,
    int visualStartLogicalColumn,
    CharSequence text,
    int startOffsetInText
  ) {
    int startOffset = levelRun.startOffset();
    int endOffset = levelRun.endOffset();
    List<LineChunk> chunks = createChunks(
      startOffset,
      endOffset,
      text,
      startOffsetInText
    );
    return new LineBidiRun(
      startOffset,
      endOffset,
      levelRun.level(),
      visualStartLogicalColumn,
      chunks
    );
  }

  /**
   * Splits the text from {@code startOffset} to {@code endOffset} into chunks of at most {@link #CHUNK_CHARACTERS} characters.
   * The offsets count from {@code startOffsetInText} in {@code text}, which gives the code point boundaries.
   */
  static List<LineChunk> createChunks(
    int startOffset,
    int endOffset,
    CharSequence text,
    int startOffsetInText
  ) {
    int chunkCount = (endOffset - startOffset + CHUNK_CHARACTERS - 1) / CHUNK_CHARACTERS;
    List<LineChunk> chunks = new ArrayList<>(chunkCount);
    for (int i = 0; i < chunkCount; i++) {
      int from = startOffset + i * CHUNK_CHARACTERS;
      int to = i == chunkCount - 1 ? endOffset : from + CHUNK_CHARACTERS;
      int chunkStart = alignToCodePointBoundary(text, from + startOffsetInText) - startOffsetInText;
      int chunkEnd = alignToCodePointBoundary(text, to + startOffsetInText) - startOffsetInText;
      chunks.add(new LineChunk(chunkStart, chunkEnd));
    }
    return chunks;
  }

  boolean isRtl() {
    return BitUtil.isSet(level, 1);
  }

  int getStartOffset() {
    return startOffset;
  }

  int getEndOffset() {
    return endOffset;
  }

  byte getLevel() {
    return level;
  }

  int getVisualStartLogicalColumn() {
    return visualStartLogicalColumn;
  }

  void forEachChunk(@NotNull Consumer<? super LineChunk> action) {
    List<LineChunk> chunks = this.chunks;
    for (int i = 0; i < chunks.size(); i++) {
      action.accept(chunks.get(i));
    }
  }

  /**
   * Returns the largest font families metric of the chunks that were laid out, see {@link LineChunk#getFontFamiliesMetric}.
   * Returns -1 when no chunk was laid out.
   */
  int getFontFamiliesMetric(boolean descent) {
    List<LineChunk> chunks = this.chunks;
    int max = -1;
    for (int i = 0; i < chunks.size(); i++) {
      max = Math.max(max, chunks.get(i).getFontFamiliesMetric(descent));
    }
    return max;
  }

  /**
   * Returns the part of the run from {@code targetStartOffset} to {@code targetEndOffset}, which must overlap the run.
   * Both offsets count from the start of the line. {@code cache} must be the cache that gave the line layout of the run.
   */
  @NotNull SubRun subRun(
    @NotNull TextLayoutCache cache,
    @NotNull EditorViewSnapshot viewSnapshot,
    int line,
    int targetStartOffset,
    int targetEndOffset,
    @Nullable Runnable quickEvaluationListener
  ) {
    assert targetStartOffset < getEndOffset();
    assert targetEndOffset > getStartOffset();
    int start = Math.max(getStartOffset(), targetStartOffset);
    int end = Math.min(getEndOffset(), targetEndOffset);
    List<SubChunk> subChunks = new SmartList<>();
    List<LineChunk> chunks = this.chunks;
    for (int i = (start - getStartOffset()) / CHUNK_CHARACTERS, size = chunks.size(); i < size; i++) {
      LineChunk chunk = chunks.get(i);
      if (chunk.getEndOffset() <= start) {
        continue;
      }
      if (chunk.getStartOffset() >= end) {
        break;
      }
      SubChunk subChunk = chunk.subChunk(
        cache,
        viewSnapshot,
        line,
        start,
        end,
        getLevel(),
        quickEvaluationListener
      );
      subChunks.add(subChunk);
    }
    int visualColumn = (isRtl() ? end == getEndOffset() : start == getStartOffset())
                       ? getVisualStartLogicalColumn()
                       : viewSnapshot.offsetToLogicalColumn(line, isRtl() ? end : start);
    return new SubRun(
      start,
      end,
      getLevel(),
      visualColumn,
      subChunks
    );
  }

  private static int alignToCodePointBoundary(CharSequence text, int offset) {
    if (offset > 0 &&
        offset < text.length() &&
        Character.isHighSurrogate(text.charAt(offset - 1)) &&
        Character.isLowSurrogate(text.charAt(offset))) {
      return offset - 1;
    }
    return offset;
  }
}
