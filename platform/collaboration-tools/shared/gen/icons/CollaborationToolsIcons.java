// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package icons;

import com.intellij.ui.IconManager;
import org.jetbrains.annotations.NotNull;

import javax.swing.*;

/**
 * NOTE THIS FILE IS AUTO-GENERATED
 * DO NOT EDIT IT BY HAND, run "Generate icon classes" configuration instead
 */
public final class CollaborationToolsIcons {
  private static @NotNull Icon load(@NotNull String path, int cacheKey, int flags) {
    return IconManager.getInstance().loadRasterizedIcon(path, CollaborationToolsIcons.class.getClassLoader(), cacheKey, flags);
  }
  private static @NotNull Icon load(@NotNull String expUIPath, int expUICacheKey, int expUIFlags, @NotNull String path, int cacheKey, int flags) {
    return IconManager.getInstance().loadRasterizedIcon(path, expUIPath, CollaborationToolsIcons.class.getClassLoader(), cacheKey, flags, expUICacheKey, expUIFlags);
  }
  /** 16x16 */ public static final @NotNull Icon AddEmoji = load("icons/expui/addEmoji.svg", -2139026487, 66, "icons/addEmoji.svg", -1387552992, 64);
  /** 16x16 */ public static final @NotNull Icon AddEmojiHovered = load("icons/addEmojiHovered.svg", 1679333898, 64);
  /** 16x16 */ public static final @NotNull Icon Comment = load("icons/expui/comment.svg", -1885914731, 66, "icons/comment.svg", 585242443, 64);
  /** 16x16 */ public static final @NotNull Icon Delete = load("icons/delete.svg", -26771446, 64);
  /** 16x16 */ public static final @NotNull Icon DeleteHovered = load("icons/deleteHovered.svg", -505177250, 64);
  /** 16x16 */ public static final @NotNull Icon PullRequestClosed = load("icons/expui/pullRequestClosed.svg", -184391816, 66, "icons/pullRequestClosed.svg", 1915762689, 64);
  /** 16x16 */ public static final @NotNull Icon PullRequestOpen = load("icons/expui/pullRequestOpen.svg", 1884927618, 66, "icons/pullRequestOpen.svg", 410240917, 64);

  public static final class Review {
    /** 16x16 */ public static final @NotNull Icon BranchCurrent = load("icons/review/branchCurrent.svg", -1058941099, 64);
    /** 16x16 */ public static final @NotNull Icon CommentHovered = load("icons/review/commentHovered.svg", 2035016330, 64);
    /** 16x16 */ public static final @NotNull Icon CommentReadMany = load("icons/review/commentReadMany.svg", -653630789, 66);
    /** 16x16 */ public static final @NotNull Icon CommentUnread = load("icons/expui/review/commentUnread.svg", 551181164, 66, "icons/review/commentUnread.svg", 1972289510, 64);
    /** 16x16 */ public static final @NotNull Icon CommentUnreadMany = load("icons/review/commentUnreadMany.svg", 2062007617, 66);
    /** 16x16 */ public static final @NotNull Icon CommentUnresolved = load("icons/expui/comment.svg", -1885914731, 66, "icons/review/commentUnresolved.svg", 75435315, 64);
    /** 16x16 */ public static final @NotNull Icon DefaultAvatar = load("icons/expui/review/defaultAvatar.svg", -899484329, 66, "icons/review/defaultAvatar.svg", -5156320, 64);
    /** 16x16 */ public static final @NotNull Icon FileUnread = load("icons/expui/review/fileUnread.svg", 1530302232, 66, "icons/review/fileUnread.svg", 776396787, 64);
    /** 16x16 */ public static final @NotNull Icon NonMergeable = load("icons/review/nonMergeable.svg", 717316511, 64);
  }

  /** 16x16 */ public static final @NotNull Icon Send = load("icons/send.svg", 1522034072, 64);
  /** 16x16 */ public static final @NotNull Icon SendHovered = load("icons/sendHovered.svg", -698602769, 64);
}
