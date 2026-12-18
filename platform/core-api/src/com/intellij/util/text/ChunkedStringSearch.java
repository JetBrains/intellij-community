// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.util.text;

import com.intellij.openapi.progress.ProgressManager;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.VisibleForTesting;
import org.jetbrains.annotations.Nullable;

/**
 * Runs {@link StringSearcher#scan} in interruptible chunks.
 * <p>
 * One {@code scan} call walks its whole range and does not check for cancellation.
 * On a large text, it blocks the thread until it completes.
 * These methods scan the range in chunks and call {@link ProgressManager#checkCanceled()} between two chunks.
 * The chunks overlap, so an occurrence that straddles a chunk boundary is not missed.
 * <p>
 * The result is the same as the result of one {@code scan} call over the whole range.
 */
@ApiStatus.Internal
public final class ChunkedStringSearch {
  /** The number of candidate offsets that a scan examines between two cancellation checks. */
  @VisibleForTesting
  public static final int CHUNK_SIZE = 64 * 1024;

  private ChunkedStringSearch() {
  }

  public static int scan(@NotNull StringSearcher searcher, @NotNull CharSequence text, int start, int end) {
    return scan(searcher, text, null, start, end);
  }

  /**
   * @see StringSearcher#scan(CharSequence, char[], int, int)
   */
  public static int scan(@NotNull StringSearcher searcher,
                         @NotNull CharSequence text,
                         char @Nullable [] textArray,
                         int start,
                         int end) {
    // A chunk reaches this far past its last candidate offset, so it finds an occurrence that straddles its boundary.
    int overlap = searcher.getPatternLength() - 1;
    if (searcher.isForwardDirection()) {
      // Chunk N finds the occurrences that start in [start + N * CHUNK_SIZE, start + (N + 1) * CHUNK_SIZE).
      // So the first occurrence that a chunk finds is the leftmost one in the range.
      // The bounds use `end - chunkStart`, so they do not overflow near Integer.MAX_VALUE.
      for (int chunkStart = start; chunkStart < end; chunkStart += Math.min(CHUNK_SIZE, end - chunkStart)) {
        ProgressManager.checkCanceled();
        int found = searcher.scan(text, textArray, chunkStart, chunkStart + Math.min(CHUNK_SIZE + overlap, end - chunkStart));
        if (found >= 0) return found;
      }
    }
    else {
      // The backward walk starts at the end, so the first occurrence that a chunk finds is the rightmost one in the range.
      for (int chunkEnd = end; chunkEnd > start; chunkEnd -= CHUNK_SIZE) {
        ProgressManager.checkCanceled();
        int found = searcher.scan(text, textArray, Math.max(chunkEnd - CHUNK_SIZE - overlap, start), chunkEnd);
        if (found >= 0) return found;
      }
    }
    return -1;
  }
}
