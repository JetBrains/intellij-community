// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl.view;

import com.intellij.openapi.editor.ex.util.EditorUtil;
import org.jetbrains.annotations.NotNull;

import java.awt.Graphics2D;
import java.util.function.Consumer;

/**
 * A single tab character.
 * Its x coordinates are relative to the text origin of the line, so its tab stops are multiples of the tab width.
 * The view snapshot gives the values, see {@link EditorViewSnapshot#tabFragment()}.
 *
 * @param tabSize         the number of columns between two tab stops
 * @param plainSpaceWidth the width of one column
 * @param caretInsideTabs whether an x inside the tab maps to a column inside it, see
 *                        {@link com.intellij.openapi.editor.EditorSettings#isCaretInsideTabs()}
 */
record TabFragment(int tabSize, float plainSpaceWidth, boolean caretInsideTabs) implements LineFragment {
  @Override
  public int getLength() {
    return 1;
  }

  @Override
  public int getLogicalColumnCount(int startColumn) {
    return tabSize - startColumn % tabSize;
  }

  @Override
  public int getVisualColumnCount(float startX) {
    float x = getNextTabStop(startX);
    return EditorUtil.columnsNumber(x - startX, plainSpaceWidth);
  }

  @Override
  public @NotNull Consumer<Graphics2D> draw(float x, float y, int startColumn, int endColumn) {
    return _ -> {};
  }

  @Override
  public @NotNull LineFragment subFragment(int startOffset, int endOffset) {
    return this;
  }

  @Override
  public float offsetToX(float startX, int startOffset, int offset) {
    return trimOffset(offset) <= trimOffset(startOffset) ? startX : getNextTabStop(startX);
  }

  @Override
  public int logicalToVisualColumn(float startX, int startColumn, int column) {
    int visualColumnCount = getVisualColumnCount(startX);
    int logicalColumnCount = getLogicalColumnCount(startColumn);
    return column == logicalColumnCount ? visualColumnCount : Math.min(column, visualColumnCount - 1);
  }

  @Override
  public int visualToLogicalColumn(float startX, int startColumn, int column) {
    int visualColumnCount = getVisualColumnCount(startX);
    int logicalColumnCount = getLogicalColumnCount(startColumn);
    return column == visualColumnCount ? logicalColumnCount : Math.min(column, logicalColumnCount - 1);
  }

  @Override
  public int visualColumnToOffset(float startX, int column) {
    int visualColumnCount = getVisualColumnCount(startX);
    return column == visualColumnCount ? 1 : 0;
  }

  @Override
  public @NotNull VisualColumn xToVisualColumn(float startX, float x) {
    if (x <= startX) {
      return new VisualColumn(0, false);
    }
    float nextTabStop = getNextTabStop(startX);
    if (x > nextTabStop) {
      return new VisualColumn(getVisualColumnCount(startX), true);
    }
    int column;
    boolean leansRight;
    if (caretInsideTabs) {
      column = Math.round((x - startX)/plainSpaceWidth);
      leansRight = (x - startX) > (column * plainSpaceWidth);
    } else {
      column = x > (startX + nextTabStop) / 2 ? getVisualColumnCount(startX) : 0;
      leansRight = column == 0;
    }
    return new VisualColumn(column, leansRight);
  }

  @Override
  public float visualColumnToX(float startX, int column) {
    if (column <= 0) {
      return startX;
    }
    if (column >= getVisualColumnCount(startX)) {
      return getNextTabStop(startX);
    }
    return startX + plainSpaceWidth * column;
  }

  private float getNextTabStop(float x) {
    return EditorUtil.nextTabStop(x, plainSpaceWidth, tabSize);
  }

  private static int trimOffset(int offset) {
    return offset <= 0 ? 0 : 1;
  }
}
