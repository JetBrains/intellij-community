// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl.view;

import com.intellij.openapi.editor.ex.DocumentText;
import org.jetbrains.annotations.NotNull;

import java.util.Arrays;

/**
 * The logical columns of consecutive lines, in batches of {@link LogicalLinesBatch#MAX_LINE_COUNT} lines.
 * <p>
 * A page is immutable for its callers. A method that changes a page returns a new page.
 * The callers of a page must follow the rules of {@link LogicalLinesBatch} for each line of the page.
 */
final class LogicalLinesPage {
  private static final int BATCH_SHIFT = Integer.numberOfTrailingZeros(LogicalLinesBatch.MAX_LINE_COUNT);
  private static final int BATCH_MASK = LogicalLinesBatch.MAX_LINE_COUNT - 1;

  private final int lineCount;
  private final LogicalLinesBatch @NotNull [] batches; // batch i starts at the line i * MAX_LINE_COUNT of the page

  private LogicalLinesPage(int lineCount, LogicalLinesBatch @NotNull [] batches) {
    this.lineCount = lineCount;
    this.batches = batches;
  }

  /**
   * Returns a page of {@code lineCount} lines with unknown columns.
   */
  static @NotNull LogicalLinesPage unknown(int lineCount) {
    var batches = new LogicalLinesBatch[Math.ceilDiv(lineCount, LogicalLinesBatch.MAX_LINE_COUNT)];
    for (int i = 0; i < batches.length; i++) {
      batches[i] = LogicalLinesBatch.unknown(batchLineCount(lineCount, i));
    }
    return new LogicalLinesPage(lineCount, batches);
  }

  /**
   * Returns a page of the lines {@code [from, from + lineCount)} of {@code columns}.
   * A {@code null} element is a line with unknown columns.
   */
  static @NotNull LogicalLinesPage create(LogicalColumns @NotNull [] columns, int from, int lineCount) {
    return new LogicalLinesPage(lineCount, batches(columns, from, lineCount));
  }

  int lineCount() {
    return lineCount;
  }

  /**
   * Returns the columns of the line {@code index} of the page.
   * The page starts at {@code firstLine} of {@code document}.
   */
  @NotNull LogicalColumns columns(@NotNull DocumentText document, int tabSize, int firstLine, int index) {
    var batch = batches[index >>> BATCH_SHIFT];
    return batch.columns(document, tabSize, firstLine + (index & ~BATCH_MASK), index & BATCH_MASK);
  }

  /**
   * Returns true when the columns of the lines {@code [from, to)} of the page are known and trivial.
   */
  boolean isTrivial(int from, int to) {
    int line = from;
    while (line < to) {
      int batchStart = line & ~BATCH_MASK;
      int end = Math.min(batchStart + LogicalLinesBatch.MAX_LINE_COUNT, to);
      if (!batches[line >>> BATCH_SHIFT].isTrivial(line - batchStart, end - batchStart)) {
        return false;
      }
      line = end;
    }
    return true;
  }

  /**
   * Copies the columns of the lines {@code [from, to)} of the page to {@code destination}.
   * The copy of a line with unknown columns is {@code null}.
   */
  void copyKnownColumns(int from, int to, LogicalColumns @NotNull [] destination, int destinationPosition) {
    int line = from;
    while (line < to) {
      int batchStart = line & ~BATCH_MASK;
      int end = Math.min(batchStart + LogicalLinesBatch.MAX_LINE_COUNT, to);
      batches[line >>> BATCH_SHIFT].copyKnownColumns(
        line - batchStart,
        end - batchStart,
        destination,
        destinationPosition + line - from
      );
      line = end;
    }
  }

  /**
   * Returns a page where {@code newLineCount} lines replace the {@code oldLineCount} lines from the line {@code start} of the page.
   * The new lines have trivial columns when {@code trivial} is true, and unknown columns otherwise.
   */
  @NotNull LogicalLinesPage replaceLines(int start, int oldLineCount, int newLineCount, boolean trivial) {
    int sliceStart = start & ~BATCH_MASK;
    int oldSliceEnd = oldLineCount == newLineCount
                      ? Math.min(lineCount, alignUp(start + oldLineCount))
                      : lineCount;
    int newSliceEnd = oldSliceEnd - oldLineCount + newLineCount;
    var columns = new LogicalColumns[newSliceEnd - sliceStart];
    copyKnownColumns(sliceStart, start, columns, 0);
    int newStart = start - sliceStart;
    if (trivial) {
      Arrays.fill(columns, newStart, newStart + newLineCount, LogicalColumns.getTrivial());
    }
    copyKnownColumns(start + oldLineCount, oldSliceEnd, columns, newStart + newLineCount);
    var slice = batches(columns, 0, columns.length);
    int sliceBatch = sliceStart >>> BATCH_SHIFT;
    int afterSliceBatch = Math.ceilDiv(oldSliceEnd, LogicalLinesBatch.MAX_LINE_COUNT);
    var newBatches = new LogicalLinesBatch[sliceBatch + slice.length + batches.length - afterSliceBatch];
    System.arraycopy(batches, 0, newBatches, 0, sliceBatch);
    System.arraycopy(slice, 0, newBatches, sliceBatch, slice.length);
    System.arraycopy(
      batches,
      afterSliceBatch,
      newBatches,
      sliceBatch + slice.length,
      batches.length - afterSliceBatch
    );
    return new LogicalLinesPage(lineCount - oldLineCount + newLineCount, newBatches);
  }

  /**
   * Returns a page of the same lines that keeps only the known trivial columns.
   */
  @NotNull LogicalLinesPage withTrivialColumnsOnly() {
    var newBatches = new LogicalLinesBatch[batches.length];
    for (int i = 0; i < batches.length; i++) {
      newBatches[i] = batches[i].withTrivialColumnsOnly();
    }
    return new LogicalLinesPage(lineCount, newBatches);
  }

  void validateState(@NotNull DocumentText document, int tabSize, int firstLine) {
    if (batches.length != Math.ceilDiv(lineCount, LogicalLinesBatch.MAX_LINE_COUNT)) {
      throw new IllegalStateException("Wrong batch count " + batches.length + " at line " + firstLine);
    }
    for (int i = 0; i < batches.length; i++) {
      int batchFirstLine = firstLine + (i << BATCH_SHIFT);
      if (batches[i].lineCount() != batchLineCount(lineCount, i)) {
        throw new IllegalStateException("Wrong batch size " + batches[i].lineCount() + " at line " + batchFirstLine);
      }
      batches[i].validateState(document, tabSize, batchFirstLine);
    }
  }

  private static LogicalLinesBatch @NotNull [] batches(LogicalColumns @NotNull [] columns, int from, int lineCount) {
    var batches = new LogicalLinesBatch[Math.ceilDiv(lineCount, LogicalLinesBatch.MAX_LINE_COUNT)];
    for (int i = 0; i < batches.length; i++) {
      batches[i] = LogicalLinesBatch.create(columns, from + (i << BATCH_SHIFT), batchLineCount(lineCount, i));
    }
    return batches;
  }

  private static int batchLineCount(int lineCount, int batch) {
    return Math.min(LogicalLinesBatch.MAX_LINE_COUNT, lineCount - (batch << BATCH_SHIFT));
  }

  private static int alignUp(int line) {
    return (line + BATCH_MASK) & ~BATCH_MASK;
  }
}
