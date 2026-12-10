// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl.view;

import com.intellij.openapi.editor.SoftWrap;
import com.intellij.openapi.editor.ex.DocumentText;
import org.jetbrains.annotations.Nullable;

import java.util.Arrays;
import java.util.List;

/**
 * The visual lines that start with a soft wrap: the y of each line and the indent of its soft wrap in columns.
 * <p>
 * {@link #read} reads each visual line once. A later call goes on from the line where the last call stopped. So callers
 * that ask for rows from the top down read each line of a paint once.
 */
final class SoftWrapRows {
  private static final int[] EMPTY = new int[0];

  private final DocumentText document;
  private final EditorView view;
  private final List<? extends SoftWrap> softWraps;
  private @Nullable VisualLinesIterator iterator; // the next visual line to read
  private int startY; // the rows begin at the visual line of this y
  private int[] ys = EMPTY;
  private int[] indents = EMPTY;
  private int size;

  SoftWrapRows(DocumentText document, EditorView view, List<? extends SoftWrap> softWraps) {
    this.document = document;
    this.view = view;
    this.softWraps = softWraps;
  }

  /**
   * Tells whether the editor has a soft wrap.
   */
  boolean hasSoftWraps() {
    return !softWraps.isEmpty();
  }

  /**
   * Reads the rows from the visual line of {@code fromY} down to the first visual line at or below {@code toY}.
   */
  void read(int fromY, int toY) {
    if (iterator == null || fromY < startY) {
      iterator = new VisualLinesIterator(document, view, view.yToVisualLine(fromY));
      startY = fromY;
      size = 0;
    }
    while (!iterator.atEnd()) {
      int y = iterator.getY();
      if (y >= toY) {
        return;
      }
      if (iterator.startsWithSoftWrap()) {
        add(y, softWraps.get(iterator.getStartOrPrevWrapIndex()).getIndentInColumns());
      }
      iterator.advance();
    }
  }

  /**
   * Returns the index of the first row at or below {@code y}, or {@link #size()} when no row is there.
   */
  int indexOf(int y) {
    int low = 0;
    int high = size;
    while (low < high) {
      int middle = (low + high) >>> 1;
      if (ys[middle] < y) {
        low = middle + 1;
      } else {
        high = middle;
      }
    }
    return low;
  }

  int size() {
    return size;
  }

  int y(int index) {
    return ys[index];
  }

  int indent(int index) {
    return indents[index];
  }

  private void add(int y, int indent) {
    if (size == ys.length) {
      int capacity = Math.max(16, size * 2);
      ys = Arrays.copyOf(ys, capacity);
      indents = Arrays.copyOf(indents, capacity);
    }
    ys[size] = y;
    indents[size] = indent;
    size++;
  }
}
