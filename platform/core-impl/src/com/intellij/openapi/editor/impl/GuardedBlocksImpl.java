// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl;

import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.editor.RangeMarker;
import com.intellij.openapi.editor.ex.DocumentEx;
import com.intellij.openapi.editor.ex.RangeMarkerEx;
import com.intellij.openapi.editor.ex.RangeMarkers;
import com.intellij.openapi.util.Ref;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.UnmodifiableView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/// Storage for guarded blocks. Uses [RangeMarkersImpl] for them
final class GuardedBlocksImpl implements GuardedBlocks {
  private static final Logger LOG = Logger.getInstance(GuardedBlocksImpl.class);

  @NotNull private final RangeMarkers myRangeMarkers;
  private List<RangeMarker> myCachedGuardedBlocks;

  GuardedBlocksImpl(@NotNull RangeMarkers rangeMarkers) {
    myRangeMarkers = rangeMarkers;
  }

  @Override
  public @NotNull RangeMarkerEx createGuardedBlock(@NotNull DocumentEx hostDocument, int startOffset, int endOffset) {
    LOG.assertTrue(startOffset <= endOffset, "Should be startOffset <= endOffset");
    RangeMarkerEx block;
    if (RangeMarkers.Holder.USE_PMARKER_IMPLEMENTATION) {
      block = SnapshotGuardedBlock.create((DocumentImpl)hostDocument, startOffset, endOffset);
    }
    else {
      block = new GuardedBlock(hostDocument, startOffset, endOffset);
    }
    myCachedGuardedBlocks = null;
    return block;
  }

  @Override
  public void removeGuardedBlock(@NotNull RangeMarker block) {
    if (!GuardedBlock.isGuard(block)) {
      throw new IllegalArgumentException("range marker is not a guarded block: "+block);
    }
    block.dispose();
    myCachedGuardedBlocks = null;
  }

  /** Reuses the cached list while all its blocks are valid. Rebuilds the list from the marker store after invalidation. */
  @Override
  public @NotNull @UnmodifiableView List<RangeMarker> getGuardedBlocks() {
    List<RangeMarker> cachedBlocks = myCachedGuardedBlocks;
    if (cachedBlocks != null && areValid(cachedBlocks)) {
      return cachedBlocks;
    }
    List<RangeMarker> blocks = collectAllGuardedBlocks();
    myCachedGuardedBlocks = blocks;
    return blocks;
  }

  /**
   * Tells whether every block of the list is valid.
   */
  private static boolean areValid(List<RangeMarker> blocks) {
    for (int i = 0; i < blocks.size(); i++) {
      if (!blocks.get(i).isValid()) {
        return false;
      }
    }
    return true;
  }

  @Override
  public @Nullable RangeMarker getOffsetGuard(int offset) {
    return getRangeGuard(offset, offset);
  }

  /** Returns the first guard that intersects the range. At a shared endpoint, the guard must be greedy at that boundary. */
  @Override
  public @Nullable RangeMarker getRangeGuard(int start, int end) {
    Ref<RangeMarker> blockRef = new Ref<>();
    myRangeMarkers.processDeliciousRangeMarkersOverlappingWith(start, end, GuardedBlock.GUARD_BLOCK_FLAVOR_FLAG, block -> {
      if (rangesIntersect(start, end, true, true,
                          block.getStartOffset(), block.getEndOffset(),
                          block.isGreedyToLeft(),
                          block.isGreedyToRight())) {
        blockRef.set(block);
        return false;
      }
      return true;
    });
    return blockRef.get();
  }

  private @NotNull @UnmodifiableView List<RangeMarker> collectAllGuardedBlocks() {
    List<RangeMarker> blocks = new ArrayList<>();
    myRangeMarkers.processDeliciousRangeMarkersOverlappingWith(0, Integer.MAX_VALUE, GuardedBlock.GUARD_BLOCK_FLAVOR_FLAG, block -> blocks.add(block));
    // prevent the users from being misled that modifying this list affects actual guarded blocks
    return Collections.unmodifiableList(blocks);
  }

  @SuppressWarnings("SameParameterValue")
  private static boolean rangesIntersect(
    int start0, int end0, boolean start0Inclusive, boolean end0Inclusive,
    int start1, int end1, boolean start1Inclusive, boolean end1Inclusive
  ) {
    if (start0 > start1 || start0 == start1 && !start0Inclusive) {
      if (end1 == start0) {
        return start0Inclusive && end1Inclusive;
      }
      return end1 > start0;
    }
    if (end0 == start1) {
      return start1Inclusive && end0Inclusive;
    }
    return end0 > start1;
  }
}
