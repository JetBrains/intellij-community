// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl.view;

import com.intellij.openapi.editor.ex.DocumentText;
import org.jetbrains.annotations.NotNull;

import java.util.Arrays;
import java.util.Objects;

/**
 * The logical columns of consecutive lines.
 * <p>
 * The first request of a line with unknown columns computes the columns of all lines of the batch.
 * All callers of a batch must give the same tab size.
 * A line with unknown columns must have the same text for all callers.
 * A line with known columns must have these columns in the text of each caller.
 * Then the batch gives the same answers to all callers, and any thread can use it without a lock.
 */
final class LogicalLinesBatch {
  static final int MAX_LINE_COUNT = 32;

  private static final LogicalColumns[] UNKNOWN = new LogicalColumns[MAX_LINE_COUNT];

  private final int lineCount;
  private volatile LogicalColumns @NotNull [] columns; // index: line in the batch, null: unknown; a published array never changes

  private LogicalLinesBatch(int lineCount, LogicalColumns @NotNull [] columns) {
    this.lineCount = lineCount;
    this.columns = columns;
  }

  /**
   * Returns a batch of {@code lineCount} lines with unknown columns.
   */
  static @NotNull LogicalLinesBatch unknown(int lineCount) {
    return new LogicalLinesBatch(lineCount, UNKNOWN);
  }

  /**
   * Returns a batch of the lines {@code [from, from + lineCount)} of {@code columns}.
   * A {@code null} element is a line with unknown columns.
   */
  static @NotNull LogicalLinesBatch create(LogicalColumns @NotNull [] columns, int from, int lineCount) {
    for (int i = from; i < from + lineCount; i++) {
      if (columns[i] != null) {
        return new LogicalLinesBatch(lineCount, Arrays.copyOfRange(columns, from, from + lineCount));
      }
    }
    return unknown(lineCount);
  }

  int lineCount() {
    return lineCount;
  }

  /**
   * Returns the columns of the line {@code index} of the batch.
   * The batch starts at {@code firstLine} of {@code document}.
   */
  @NotNull LogicalColumns columns(@NotNull DocumentText document, int tabSize, int firstLine, int index) {
    var result = columns[index];
    if (result != null) {
      return result;
    }
    return computeColumns(document, tabSize, firstLine)[index];
  }

  /**
   * Returns true when the columns of the lines {@code [from, to)} of the batch are known and trivial.
   */
  boolean isTrivial(int from, int to) {
    var known = columns;
    for (int i = from; i < to; i++) {
      if (known[i] == null || !known[i].isTrivial()) {
        return false;
      }
    }
    return true;
  }

  /**
   * Copies the columns of the lines {@code [from, to)} of the batch to {@code destination}.
   * The copy of a line with unknown columns is {@code null}.
   */
  void copyKnownColumns(int from, int to, LogicalColumns @NotNull [] destination, int destinationPosition) {
    System.arraycopy(columns, from, destination, destinationPosition, to - from);
  }

  /**
   * Returns a batch of the same lines that keeps only the known trivial columns.
   */
  @NotNull LogicalLinesBatch withTrivialColumnsOnly() {
    var known = columns;
    var trivial = new LogicalColumns[lineCount];
    for (int i = 0; i < lineCount; i++) {
      if (known[i] != null && known[i].isTrivial()) {
        trivial[i] = known[i];
      }
    }
    return create(trivial, 0, lineCount);
  }

  void validateState(@NotNull DocumentText document, int tabSize, int firstLine) {
    var known = columns;
    for (int i = 0; i < lineCount; i++) {
      if (known[i] != null && !Objects.equals(known[i], LogicalColumns.create(document, tabSize, firstLine + i))) {
        throw new IllegalStateException("Wrong logical columns at line " + (firstLine + i));
      }
    }
  }

  private LogicalColumns @NotNull [] computeColumns(@NotNull DocumentText document, int tabSize, int firstLine) {
    var known = columns;
    var computed = new LogicalColumns[lineCount];
    for (int i = 0; i < lineCount; i++) {
      computed[i] = known[i] != null ? known[i] : LogicalColumns.create(document, tabSize, firstLine + i);
    }
    columns = computed;
    return computed;
  }
}
