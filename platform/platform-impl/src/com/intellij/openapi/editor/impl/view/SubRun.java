// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl.view;

import com.intellij.util.BitUtil;
import org.jetbrains.annotations.NotNull;

import java.util.List;

/**
 * The part of a run of a line layout that one fragment pass reads, see {@link DocumentLineLayout#subRuns}.
 * Not thread-safe. The fragment pass creates it and reads it on one thread.
 *
 * @param startOffset              the start of the part, from the start of the line
 * @param endOffset                the end of the part, from the start of the line
 * @param level                    the bidi level of the run
 * @param visualStartLogicalColumn the logical column at the visual start of the part
 * @param subChunks                the parts of the chunks of the run in logical order. The list never changes.
 */
record SubRun(
  int startOffset,
  int endOffset,
  byte level,
  int visualStartLogicalColumn,
  @NotNull List<SubChunk> subChunks
) {
  static final SubRun[] EMPTY_ARRAY = new SubRun[0];

  boolean isRtl() {
    return BitUtil.isSet(level, 1);
  }
}
