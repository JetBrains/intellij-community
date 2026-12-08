// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.gradle.toolingExtension.util;

import org.gradle.api.Project;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

public final class ApplicationPluginUtil {

  private static @NotNull ApplicationPluginAccessor getApplicationPluginAccessor(@NotNull Project gradleProject) {
    return new ExtensionApplicationPluginAccessor(gradleProject);
  }

  public static @Nullable String getMainClass(@NotNull Project gradleProject) {
    return getApplicationPluginAccessor(gradleProject).getMainClass();
  }
}
