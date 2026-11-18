// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package icons;

import com.intellij.ui.IconManager;
import org.jetbrains.annotations.NotNull;

import javax.swing.*;

/**
 * NOTE THIS FILE IS AUTO-GENERATED
 * DO NOT EDIT IT BY HAND, run "Generate icon classes" configuration instead
 */
public final class XpathIcons {
  private static @NotNull Icon load(@NotNull String path, int cacheKey, int flags) {
    return IconManager.getInstance().loadRasterizedIcon(path, XpathIcons.class.getClassLoader(), cacheKey, flags);
  }
  private static @NotNull Icon load(@NotNull String expUIPath, int expUICacheKey, int expUIFlags, @NotNull String path, int cacheKey, int flags) {
    return IconManager.getInstance().loadRasterizedIcon(path, expUIPath, XpathIcons.class.getClassLoader(), cacheKey, flags, expUICacheKey, expUIFlags);
  }
  /** 16x16 */ public static final @NotNull Icon Association_small = load("icons/association_small.svg", -1753879133, 66);
  /** 16x16 */ public static final @NotNull Icon Namespace = load("icons/namespace.svg", 1849515194, 65);
  /** 16x16 */ public static final @NotNull Icon Template = load("icons/template.svg", 414204381, 64);
  /** 16x16 */ public static final @NotNull Icon Xpath = load("icons/expui/xpath.svg", 761127250, 66, "icons/xpath.svg", -220283778, 64);
  /** 16x16 */ public static final @NotNull Icon XsltFiletypeOverlay = load("icons/xslt-filetype-overlay.svg", -935948328, 64);
  /** 16x16 */ public static final @NotNull Icon Xslt = load("icons/xslt.svg", 1017401713, 64);
}
