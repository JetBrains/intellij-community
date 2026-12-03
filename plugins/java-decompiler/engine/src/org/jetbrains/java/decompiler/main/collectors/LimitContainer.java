// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.java.decompiler.main.collectors;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.java.decompiler.code.cfg.ControlFlowGraph;
import org.jetbrains.java.decompiler.util.SFormsFastMapDirect;

import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import static org.jetbrains.java.decompiler.main.extern.IFernflowerPreferences.MAX_DIRECT_NODES_COUNT;
import static org.jetbrains.java.decompiler.main.extern.IFernflowerPreferences.MAX_DIRECT_VARIABLE_NODE_COUNT;

public class LimitContainer {

  private final int maxDirectNodeCount;//-1 - don't check
  @NotNull
  private final AtomicLong directNodeCount = new AtomicLong();

  private final int ssaConstructorSparseExRecordCount;//-1 - don't check

  public LimitContainer(@NotNull Map<String, Object> properties) {
    // Command-line options arrive as Strings, programmatic callers pass Integers.
    // Both have to work now that `-mdnc=20000` is reachable from the command line;
    // a bare `(int)` cast would have thrown ClassCastException on the String form.
    maxDirectNodeCount = readLimit(properties, MAX_DIRECT_NODES_COUNT);
    ssaConstructorSparseExRecordCount = readLimit(properties, MAX_DIRECT_VARIABLE_NODE_COUNT);
  }

  private static int readLimit(@NotNull Map<String, Object> properties, @NotNull String key) {
    Object raw = properties.get(key);
    if (raw instanceof Number) {
      return ((Number)raw).intValue();
    }
    if (raw != null) {
      try {
        return Integer.parseInt(raw.toString().trim());
      }
      catch (NumberFormatException ignored) {
        // fall through to the "don't check" sentinel below
      }
    }
    return -1;
  }

  public void incrementAndCheckDirectNodeCount(@NotNull ControlFlowGraph graph) {
    long newValue = directNodeCount.addAndGet(graph.getBlocks().size());
    if (maxDirectNodeCount != -1 && newValue >= maxDirectNodeCount) {
      throw new LimitExceededDecompilerException(maxDirectNodeCount, newValue, "direct nodes");
    }
  }

  public void checkSFormsFastMapDirect(@NotNull Map<String, SFormsFastMapDirect> inVarVersions,
                                       @NotNull Map<String, SFormsFastMapDirect> outVarVersions) {
    int newValue = inVarVersions.size() + outVarVersions.size();
    if (ssaConstructorSparseExRecordCount != -1 &&
        newValue > ssaConstructorSparseExRecordCount) {
      throw new LimitExceededDecompilerException(ssaConstructorSparseExRecordCount, newValue, "variable nodes");
    }
  }

  public static class LimitExceededDecompilerException extends RuntimeException {
    public LimitExceededDecompilerException(long limit, long actualValue, String type) {
      super("Limits for %s are exceeded. Current value: %s, limit: %s".formatted(type, actualValue, limit));
    }
  }
}
