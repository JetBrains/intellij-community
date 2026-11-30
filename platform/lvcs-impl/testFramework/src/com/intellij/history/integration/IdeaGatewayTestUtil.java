// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.history.integration;

import com.intellij.history.core.tree.Entry;
import com.intellij.history.core.tree.RootEntry;
import com.intellij.openapi.util.text.StringUtil;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

public final class IdeaGatewayTestUtil {
  public static @NotNull String getAllPaths(@NotNull RootEntry rootEntry) {
    List<String> result = new ArrayList<>();
    printAllPaths(rootEntry, result);
    result.sort(Comparator.naturalOrder());
    return StringUtil.join(result, "\n");
  }

  private static void printAllPaths(@NotNull Entry parentEntry, @NotNull List<String> result) {
    for (Entry entry : parentEntry.getChildren()) {
      if (entry.getChildren().isEmpty()) {
        result.add(entry.getPath());
        continue;
      }
      printAllPaths(entry, result);
    }
  }
}
