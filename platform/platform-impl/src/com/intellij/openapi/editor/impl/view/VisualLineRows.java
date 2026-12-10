// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl.view;

import com.intellij.openapi.editor.SoftWrap;
import com.intellij.openapi.editor.ex.DocumentText;
import org.jetbrains.annotations.Nullable;

import java.util.Arrays;
import java.util.List;

/**
 * The visual lines of an editor from one line on: the y of each line, and the indent of the soft wrap that starts it.
 * <p>
 * It reads each visual line once. A call for a later line goes on from the line where the last call stopped. A call for a
 * line before the first one reads the lines again from that line.
 */
final class VisualLineRows {
  private static final int[] EMPTY = new int[0];
  private static final int NO_SOFT_WRAP = -1;

  private final DocumentText document;
  private final EditorView view;
  private final List<? extends SoftWrap> softWraps;
  private @Nullable VisualLinesIterator iterator; // the next visual line to read
  private int firstLine; // the first visual line that the rows hold
  private int[] ys = EMPTY;
  private int[] softWrapIndents = EMPTY;
  private int size;

  VisualLineRows(DocumentText document, EditorView view, List<? extends SoftWrap> softWraps) {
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
   * Returns the y of {@code visualLine}, as {@link EditorView#visualLineToY} gives it. Returns {@link Integer#MAX_VALUE}
   * when the editor has no such visual line.
   */
  int y(int visualLine) {
    if (!read(visualLine)) {
      return Integer.MAX_VALUE;
    }
    return ys[visualLine - firstLine];
  }

  /**
   * Returns the indent in columns of the soft wrap that starts {@code visualLine}, or -1 when no soft wrap starts it.
   * The visual line must exist.
   */
  int softWrapIndent(int visualLine) {
    read(visualLine);
    return softWrapIndents[visualLine - firstLine];
  }

  /**
   * Reads the rows up to {@code visualLine}. Returns {@code false} when the editor has no such visual line.
   */
  private boolean read(int visualLine) {
    if (iterator == null || visualLine < firstLine) {
      iterator = new VisualLinesIterator(document, view, visualLine);
      firstLine = visualLine;
      size = 0;
    }
    while (firstLine + size <= visualLine) {
      if (iterator.atEnd()) {
        return false;
      }
      int softWrapIndent = NO_SOFT_WRAP;
      if (iterator.startsWithSoftWrap()) {
        softWrapIndent = softWraps.get(iterator.getStartOrPrevWrapIndex()).getIndentInColumns();
      }
      add(iterator.getY(), softWrapIndent);
      iterator.advance();
    }
    return true;
  }

  private void add(int y, int softWrapIndent) {
    if (size == ys.length) {
      int capacity = Math.max(16, size * 2);
      ys = Arrays.copyOf(ys, capacity);
      softWrapIndents = Arrays.copyOf(softWrapIndents, capacity);
    }
    ys[size] = y;
    softWrapIndents[size] = softWrapIndent;
    size++;
  }
}
