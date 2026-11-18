// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package icons;

import com.intellij.ui.IconManager;
import org.jetbrains.annotations.NotNull;

import javax.swing.*;

/**
 * NOTE THIS FILE IS AUTO-GENERATED
 * DO NOT EDIT IT BY HAND, run "Generate icon classes" configuration instead
 */
public final class GradleIcons {
  private static @NotNull Icon load(@NotNull String path, int cacheKey, int flags) {
    return IconManager.getInstance().loadRasterizedIcon(path, GradleIcons.class.getClassLoader(), cacheKey, flags);
  }
  private static @NotNull Icon load(@NotNull String expUIPath, int expUICacheKey, int expUIFlags, @NotNull String path, int cacheKey, int flags) {
    return IconManager.getInstance().loadRasterizedIcon(path, expUIPath, GradleIcons.class.getClassLoader(), cacheKey, flags, expUICacheKey, expUIFlags);
  }
  /** 16x16 */ public static final @NotNull Icon Gradle = load("icons/expui/gradle.svg", 946095880, 450, "icons/gradle.svg", 1785193254, 66);
  /** 16x16 */ public static final @NotNull Icon GradleFile = load("icons/expui/gradle.svg", 946095880, 450, "icons/gradleFile.svg", -392919783, 64);
  /** 16x16 */ public static final @NotNull Icon GradleLoadChanges = load("icons/expui/gradleLoadChanges.svg", -667567906, 66, "icons/gradleLoadChanges.svg", -927115520, 66);
  /** 16x16 */ public static final @NotNull Icon GradleNavigate = load("icons/expui/gradleNavigate.svg", 1523769526, 66, "icons/gradleNavigate.svg", 2045411481, 66);
  /** 16x16 */ public static final @NotNull Icon GradleSubproject = load("icons/gradleSubproject.svg", -908281194, 66);
  /** 13x13 */ public static final @NotNull Icon ToolWindowGradle = load("icons/expui/gradle.svg", 946095880, 450, "icons/toolWindowGradle.svg", 661706798, 66);
}
