// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.icons;

import com.intellij.ui.IconManager;
import org.jetbrains.annotations.NotNull;

import javax.swing.*;

/**
 * NOTE THIS FILE IS AUTO-GENERATED
 * DO NOT EDIT IT BY HAND, run "Generate icon classes" configuration instead
 */
public final class TerminalIcons {
  private static @NotNull Icon load(@NotNull String path, int cacheKey, int flags) {
    return IconManager.getInstance().loadRasterizedIcon(path, TerminalIcons.class.getClassLoader(), cacheKey, flags);
  }
  private static @NotNull Icon load(@NotNull String expUIPath, int expUICacheKey, int expUIFlags, @NotNull String path, int cacheKey, int flags) {
    return IconManager.getInstance().loadRasterizedIcon(path, expUIPath, TerminalIcons.class.getClassLoader(), cacheKey, flags, expUICacheKey, expUIFlags);
  }

  public static final class Agents {
    /** 16x16 */ public static final @NotNull Icon ClaudeCode = load("icons/agents/claude-code.svg", 1122203032, 66);
    /** 16x16 */ public static final @NotNull Icon Codex = load("icons/agents/codex.svg", 588760173, 66);
    /** 16x16 */ public static final @NotNull Icon Junie = load("icons/agents/junie.svg", -904787049, 66);
  }

  /** 16x16 */ public static final @NotNull Icon Command = load("icons/command.svg", 957086477, 66);
  /** 13x13 */ public static final @NotNull Icon OpenTerminal_13x13 = load("icons/expui/toolwindow/terminal.svg", -496631426, 450, "icons/OpenTerminal_13x13.svg", 1939257758, 66);
  /** 16x16 */ public static final @NotNull Icon Option = load("icons/option.svg", -1363443188, 66);
  /** 16x16 */ public static final @NotNull Icon Other = load("icons/other.svg", 2034971647, 66);
  /** 16x16 */ public static final @NotNull Icon OtherFile = load("icons/otherFile.svg", 1021254284, 66);
  /** 16x16 */ public static final @NotNull Icon SearchInBlock = load("icons/searchInBlock.svg", 929032536, 66);
}
