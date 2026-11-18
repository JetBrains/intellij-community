// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.lombok.shared.icons;

import com.intellij.ui.IconManager;
import org.jetbrains.annotations.NotNull;

import javax.swing.*;

/**
 * NOTE THIS FILE IS AUTO-GENERATED
 * DO NOT EDIT IT BY HAND, run "Generate icon classes" configuration instead
 */
public final class LombokSharedIcons {
  private static @NotNull Icon load(@NotNull String expUIPath, int expUICacheKey, int expUIFlags, @NotNull String path, int cacheKey, int flags) {
    return IconManager.getInstance().loadRasterizedIcon(path, expUIPath, LombokSharedIcons.class.getClassLoader(), cacheKey, flags, expUICacheKey, expUIFlags);
  }
  /** 16x16 */ public static final @NotNull Icon Config = load("icons/expui/config.svg", 31509702, 66, "icons/config.svg", -951082075, 64);
  /** 16x16 */ public static final @NotNull Icon Lombok = load("icons/expui/lombok.svg", -1136043496, 66, "icons/lombok.svg", 1713619590, 64);

  public static final class Nodes {
    /** 16x16 */ public static final @NotNull Icon LombokClass = load("icons/expui/nodes/lombokClass.svg", -266495194, 66, "icons/nodes/lombokClass.svg", 192706796, 64);
    /** 16x16 */ public static final @NotNull Icon LombokField = load("icons/expui/nodes/lombokField.svg", -763562327, 66, "icons/nodes/lombokField.svg", -2139677246, 64);
    /** 16x16 */ public static final @NotNull Icon LombokMethod = load("icons/expui/nodes/lombokMethod.svg", 727790564, 66, "icons/nodes/lombokMethod.svg", 646423920, 65);
  }
}
