package com.intellij.grid.core.impl.icons;

import com.intellij.ui.IconManager;
import org.jetbrains.annotations.NotNull;

import javax.swing.*;

/**
 * NOTE THIS FILE IS AUTO-GENERATED
 * DO NOT EDIT IT BY HAND, run "Generate icon classes" configuration instead
 */
@org.jetbrains.annotations.ApiStatus.Internal
public final class GridCoreImplIcons {
  private static @NotNull Icon load(@NotNull String path, int cacheKey, int flags) {
    return IconManager.getInstance().loadRasterizedIcon(path, GridCoreImplIcons.class.getClassLoader(), cacheKey, flags);
  }
  private static @NotNull Icon load(@NotNull String expUIPath, int expUICacheKey, int expUIFlags, @NotNull String path, int cacheKey, int flags) {
    return IconManager.getInstance().loadRasterizedIcon(path, expUIPath, GridCoreImplIcons.class.getClassLoader(), cacheKey, flags, expUICacheKey, expUIFlags);
  }
  /** 16x16 */ public static final @NotNull Icon CellDownload = load("icons/cellDownload.svg", 18297100, 66);
  /** 16x16 */ public static final @NotNull Icon ClearOutputs = load("icons/expui/clearOutputs.svg", -737519268, 66);
  /** 16x16 */ public static final @NotNull Icon ColumnFilter = load("icons/expui/columnFilter.svg", 292557019, 66, "icons/columnFilter.svg", -1426207601, 64);
  /** 16x16 */ public static final @NotNull Icon FilterHistory = load("icons/expui/filterHistory.svg", -1951109013, 66, "icons/filterHistory.svg", 686246081, 64);
  /** 16x16 */ public static final @NotNull Icon SingleRecordView = load("icons/expui/singleRecordView.svg", -1309042619, 66, "icons/singleRecordView.svg", 502511093, 66);
  /** 16x16 */ public static final @NotNull Icon SortHistory = load("icons/expui/sortHistory.svg", -2021316142, 66, "icons/sortHistory.svg", 1373397606, 64);
  /** 16x16 */ public static final @NotNull Icon StatisticsPanel = load("icons/expui/statisticsPanel.svg", -153769984, 66, "icons/statisticsPanel.svg", -153769984, 64);
  /** 16x16 */ public static final @NotNull Icon TableHeatmap = load("icons/expui/tableHeatmap.svg", -992154187, 66, "icons/tableHeatmap.svg", -992154187, 64);
}
