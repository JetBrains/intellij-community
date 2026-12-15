// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl.softwrap;

import java.util.AbstractList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.RandomAccess;

/**
 * A list of soft wraps in which a change costs the distance from the previous change, not the size of the list.
 * <p>
 * The list can hide its tail, the elements from an index to the end.
 * It then shows only the elements before the tail, and it inserts new elements before the tail.
 * <p>
 * Not thread-safe.
 */
final class SoftWrapGapList extends AbstractList<SoftWrapEx> implements RandomAccess {
  private static final int MIN_CAPACITY = 16;

  private SoftWrapEx[] items = new SoftWrapEx[MIN_CAPACITY];
  private int gapStart; // the elements before the gap are at [0, gapStart)
  private int gapEnd = MIN_CAPACITY; // the elements after the gap are at [gapEnd, items.length)
  private boolean tailHidden; // the elements after the gap are the hidden tail

  @Override
  public SoftWrapEx get(int index) {
    Objects.checkIndex(index, size());
    return items[toArrayIndex(index)];
  }

  @Override
  public SoftWrapEx set(int index, SoftWrapEx element) {
    Objects.checkIndex(index, size());
    int arrayIndex = toArrayIndex(index);
    SoftWrapEx previous = items[arrayIndex];
    items[arrayIndex] = element;
    return previous;
  }

  @Override
  public int size() {
    if (tailHidden) {
      return gapStart;
    }
    return gapStart + items.length - gapEnd;
  }

  @Override
  public void add(int index, SoftWrapEx element) {
    Objects.checkIndex(index, size() + 1);
    ensureGap();
    if (tailHidden) {
      moveItems(index, index + 1, gapStart - index);
      items[index] = element;
      gapStart++;
    } else {
      moveGapTo(index);
      items[gapStart++] = element;
    }
    modCount++;
  }

  @Override
  public SoftWrapEx remove(int index) {
    SoftWrapEx removed = get(index);
    removeRange(index, index + 1);
    return removed;
  }

  @Override
  protected void removeRange(int fromIndex, int toIndex) {
    Objects.checkFromToIndex(fromIndex, toIndex, size());
    int count = toIndex - fromIndex;
    if (tailHidden) {
      moveItems(toIndex, fromIndex, gapStart - toIndex);
      clearItems(gapStart - count, gapStart);
      gapStart -= count;
    } else {
      moveGapTo(fromIndex);
      clearItems(gapEnd, gapEnd + count);
      gapEnd += count;
    }
    modCount++;
  }

  /**
   * Hides the elements from the given index to the end, until {@link #showTail} or {@link #dropTail}.
   *
   * @return the hidden elements; the view is valid until {@link #showTail} or {@link #dropTail}
   */
  List<SoftWrapEx> hideTail(int fromIndex) {
    requireTailShown();
    int size = size();
    Objects.checkIndex(fromIndex, size + 1);
    moveGapTo(fromIndex);
    tailHidden = true;
    if (fromIndex < size) {
      modCount++;
    }
    return new HiddenTail();
  }

  /**
   * Removes the first {@code dropCount} hidden elements, and shows the other hidden elements again after the shown ones.
   * Without a hidden tail, {@code dropCount} must be 0, and the call does nothing.
   */
  void showTail(int dropCount) {
    int hiddenSize = hiddenSize();
    Objects.checkFromToIndex(0, dropCount, hiddenSize);
    if (!tailHidden) {
      return;
    }
    clearItems(gapEnd, gapEnd + dropCount);
    gapEnd += dropCount;
    tailHidden = false;
    if (dropCount < hiddenSize) {
      modCount++;
    }
  }

  /**
   * Removes all hidden elements.
   * Without a hidden tail, the call does nothing.
   */
  void dropTail() {
    showTail(hiddenSize());
  }

  private int hiddenSize() {
    if (tailHidden) {
      return items.length - gapEnd;
    }
    return 0;
  }

  private int toArrayIndex(int index) {
    if (index < gapStart) {
      return index;
    }
    return index + gapEnd - gapStart;
  }

  private void moveGapTo(int index) {
    if (index < gapStart) {
      int count = gapStart - index;
      int newGapEnd = gapEnd - count;
      moveItems(index, newGapEnd, count);
      clearItems(index, Math.min(gapStart, newGapEnd));
      gapStart = index;
      gapEnd = newGapEnd;
    } else if (index > gapStart) {
      int count = index - gapStart;
      moveItems(gapEnd, gapStart, count);
      clearItems(Math.max(gapEnd, index), gapEnd + count);
      gapStart = index;
      gapEnd += count;
    }
  }

  private void ensureGap() {
    if (gapStart < gapEnd) {
      return;
    }
    int tailLength = items.length - gapEnd;
    int capacity = Math.max(MIN_CAPACITY, items.length + (items.length >> 1));
    SoftWrapEx[] grown = new SoftWrapEx[capacity];
    System.arraycopy(
      items,
      0,
      grown,
      0,
      gapStart
    );
    System.arraycopy(
      items,
      gapEnd,
      grown,
      capacity - tailLength,
      tailLength
    );
    items = grown;
    gapEnd = capacity - tailLength;
  }

  private void moveItems(int fromIndex, int toIndex, int count) {
    System.arraycopy(
      items,
      fromIndex,
      items,
      toIndex,
      count
    );
  }

  private void clearItems(int fromIndex, int toIndex) {
    Arrays.fill(
      items,
      fromIndex,
      toIndex,
      null
    );
  }

  private void requireTailShown() {
    if (tailHidden) {
      throw new IllegalStateException("The tail is hidden already");
    }
  }

  /**
   * The hidden tail of the list.
   * It is valid until {@link #showTail} or {@link #dropTail}.
   * <p>
   * Not thread-safe.
   */
  private final class HiddenTail extends AbstractList<SoftWrapEx> implements RandomAccess {
    @Override
    public SoftWrapEx get(int index) {
      Objects.checkIndex(index, size());
      return items[gapEnd + index];
    }

    @Override
    public int size() {
      return hiddenSize();
    }
  }
}
