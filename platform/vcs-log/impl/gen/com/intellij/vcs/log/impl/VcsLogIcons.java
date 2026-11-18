// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.vcs.log.impl;

import com.intellij.ui.IconManager;
import org.jetbrains.annotations.NotNull;

import javax.swing.*;

/**
 * NOTE THIS FILE IS AUTO-GENERATED
 * DO NOT EDIT IT BY HAND, run "Generate icon classes" configuration instead
 */
public final class VcsLogIcons {
  private static @NotNull Icon load(@NotNull String path, int cacheKey, int flags) {
    return IconManager.getInstance().loadRasterizedIcon(path, VcsLogIcons.class.getClassLoader(), cacheKey, flags);
  }
  private static @NotNull Icon load(@NotNull String expUIPath, int expUICacheKey, int expUIFlags, @NotNull String path, int cacheKey, int flags) {
    return IconManager.getInstance().loadRasterizedIcon(path, expUIPath, VcsLogIcons.class.getClassLoader(), cacheKey, flags, expUICacheKey, expUIFlags);
  }
  /** 16x16 */ public static final @NotNull Icon IntelliSort = load("icons/new/intelliSort.svg", -392506529, 66, "icons/IntelliSort.svg", -1276475056, 66);

  public static final class Process {
    /** 16x16 */ public static final @NotNull Icon Dots_1 = load("icons/process/dots_1.svg", -2127224195, 64);
    /** 16x16 */ public static final @NotNull Icon Dots_2 = load("icons/process/dots_2.svg", -1953249242, 64);
    /** 16x16 */ public static final @NotNull Icon Dots_3 = load("icons/process/dots_3.svg", 1477615412, 64);
    /** 16x16 */ public static final @NotNull Icon Dots_4 = load("icons/process/dots_4.svg", 69246839, 64);
    /** 16x16 */ public static final @NotNull Icon Dots_5 = load("icons/process/dots_5.svg", 1356653592, 64);
  }
}
