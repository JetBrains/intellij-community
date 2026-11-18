package com.intellij.platform.problemView.security.icons;

import com.intellij.ui.IconManager;
import org.jetbrains.annotations.NotNull;

import javax.swing.*;

/**
 * NOTE THIS FILE IS AUTO-GENERATED
 * DO NOT EDIT IT BY HAND, run "Generate icon classes" configuration instead
 */
public final class SecurityProblemsViewIcons {
  private static @NotNull Icon load(@NotNull String path, int cacheKey, int flags) {
    return IconManager.getInstance().loadRasterizedIcon(path, SecurityProblemsViewIcons.class.getClassLoader(), cacheKey, flags);
  }
  private static @NotNull Icon load(@NotNull String expUIPath, int expUICacheKey, int expUIFlags, @NotNull String path, int cacheKey, int flags) {
    return IconManager.getInstance().loadRasterizedIcon(path, expUIPath, SecurityProblemsViewIcons.class.getClassLoader(), cacheKey, flags, expUICacheKey, expUIFlags);
  }

  public static final class SeverityEmpty {
    /** 16x17 */ public static final @NotNull Icon Highall_tree_outline = load("icons/expui/severity-empty/highAllTreeOutline.svg", -1052522176, 66, "icons/severity-empty/highall_tree_outline.svg", 1102551749, 64);
    /** 16x17 */ public static final @NotNull Icon Lowall_tree_outline = load("icons/expui/severity-empty/lowAllTreeOutline.svg", -459914425, 66, "icons/severity-empty/lowall_tree_outline.svg", 1024409186, 64);
    /** 16x17 */ public static final @NotNull Icon Medall_tree_outline = load("icons/expui/severity-empty/mediumAllTreeOutline.svg", 1601861042, 66, "icons/severity-empty/medall_tree_outline.svg", 893664948, 64);
    /** 16x16 */ public static final @NotNull Icon SafeAllTreeOutline = load("icons/expui/severity-empty/safeAllTreeOutline.svg", 164925506, 66);
    /** 16x16 */ public static final @NotNull Icon UncheckedAllTreeOutline = load("icons/expui/severity-empty/uncheckedAllTreeOutline.svg", -418077987, 66);
  }

  public static final class Severity {
    /** 23x23 */ public static final @NotNull Icon Highall = load("icons/expui/severity/highAll.svg", -1395599700, 66, "icons/severity/highall.svg", -1862965573, 64);
    /** 16x16 */ public static final @NotNull Icon Highall_tree = load("icons/expui/severity/highAllTree.svg", -1714460153, 66, "icons/severity/highall_tree.svg", -782706579, 64);
    /** 23x23 */ public static final @NotNull Icon Lowall = load("icons/expui/severity/lowAll.svg", 1169298360, 66, "icons/severity/lowall.svg", -109728571, 66);
    /** 16x16 */ public static final @NotNull Icon Lowall_tree = load("icons/expui/severity/lowAllTree.svg", 57264776, 66, "icons/severity/lowall_tree.svg", -905704210, 66);
    /** 23x23 */ public static final @NotNull Icon Medall = load("icons/expui/severity/mediumAll.svg", 863962118, 66, "icons/severity/medall.svg", 458702419, 64);
    /** 16x16 */ public static final @NotNull Icon Medall_tree = load("icons/expui/severity/mediumAllTree.svg", 389770045, 66, "icons/severity/medall_tree.svg", -1367224275, 64);
    /** 24x24 */ public static final @NotNull Icon SafeAll = load("icons/expui/severity/safeAll.svg", 1498821751, 66);
    /** 16x16 */ public static final @NotNull Icon SafeAllTree = load("icons/expui/severity/safeAllTree.svg", -1606364416, 66);
    /** 24x24 */ public static final @NotNull Icon UncheckedAll = load("icons/expui/severity/uncheckedAll.svg", -1713147470, 66);
    /** 16x16 */ public static final @NotNull Icon UncheckedAllTree = load("icons/expui/severity/uncheckedAllTree.svg", -1974724441, 66);
  }

  public static final class Status {
    /** 16x16 */ public static final @NotNull Icon IssuesFound = load("icons/expui/status/issuesFound.svg", 752487729, 64);
    /** 16x16 */ public static final @NotNull Icon NoIssuesFound = load("icons/expui/status/noIssuesFound.svg", -1443816160, 64);
  }
}
