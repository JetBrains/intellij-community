// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl.view;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

final class MultiChunkLayout extends DocumentLineLayout {
  private final LineBidiRun[] runsInLogicalOrder;

  MultiChunkLayout(LineBidiRun @NotNull [] runsInLogicalOrder, boolean bidiText) {
    super(bidiText);
    this.runsInLogicalOrder = runsInLogicalOrder;
  }

  @Override
  void forEachChunk(@NotNull Consumer<? super LineChunk> action) {
    //noinspection ForLoopReplaceableByForEach
    for (int i = 0; i < runsInLogicalOrder.length; i++) {
      runsInLogicalOrder[i].forEachChunk(action);
    }
  }

  @Override
  int getFontFamiliesMetric(boolean descent) {
    int max = -1;
    for (LineBidiRun run : runsInLogicalOrder) {
      max = Math.max(max, run.getFontFamiliesMetric(descent));
    }
    return max;
  }

  @Override
  boolean isLtr() {
    return runsInLogicalOrder.length == 0 ||
           runsInLogicalOrder.length == 1 && !runsInLogicalOrder[0].isRtl();
  }

  @Override
  boolean isRtlLocation(int offset, boolean leanForward) {
    if (offset == 0 && !leanForward) {
      return false;
    }
    for (LineBidiRun run : runsInLogicalOrder) {
      if (offset < run.getEndOffset() || offset == run.getEndOffset() && !leanForward) {
        return run.isRtl();
      }
    }
    return false;
  }

  @Override
  int findNearestDirectionBoundary(int offset, boolean lookForward) {
    byte originLevel = -1;
    if (lookForward) {
      for (LineBidiRun run : runsInLogicalOrder) {
        if (originLevel >= 0) {
          if (run.getLevel() != originLevel) {
            return run.getStartOffset();
          }
        } else if (run.getEndOffset() > offset) {
          originLevel = run.getLevel();
        }
      }
      return originLevel > 0 ? runsInLogicalOrder[runsInLogicalOrder.length - 1].getEndOffset() : -1;
    } else {
      for (int i = runsInLogicalOrder.length - 1; i >= 0; i--) {
        LineBidiRun run = runsInLogicalOrder[i];
        if (originLevel >= 0) {
          if (run.getLevel() != originLevel) {
            return run.getEndOffset();
          }
        } else if (run.getStartOffset() < offset) {
          originLevel = run.getLevel();
        }
      }
      return originLevel > 0 ? 0 : -1;
    }
  }

  @Override
  SubRun @NotNull [] subRuns(
    TextLayoutCache cache,
    EditorViewSnapshot viewSnapshot,
    int line,
    int startOffset,
    int endOffset,
    @Nullable Runnable quickEvaluationListener
  ) {
    List<SubRun> subRuns = new ArrayList<>();
    for (LineBidiRun run : runsInLogicalOrder) {
      if (run.getEndOffset() <= startOffset) {
        continue;
      }
      if (run.getStartOffset() >= endOffset) {
        break;
      }
      SubRun subRun = run.subRun(
        cache,
        viewSnapshot,
        line,
        startOffset,
        endOffset,
        quickEvaluationListener
      );
      subRuns.add(subRun);
    }
    return subRuns.toArray(SubRun.EMPTY_ARRAY);
  }
}
