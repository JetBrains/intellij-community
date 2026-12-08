// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.gradle.toolingExtension.impl.util;

import com.intellij.gradle.toolingExtension.util.GradleReflectionUtil;
import com.intellij.gradle.toolingExtension.util.GradleVersionUtil;
import org.gradle.api.Task;
import org.gradle.api.internal.TaskInternal;
import org.gradle.api.plugins.ExtensionContainer;
import org.gradle.api.plugins.ExtraPropertiesExtension;
import org.gradle.api.tasks.bundling.AbstractArchiveTask;
import org.gradle.api.tasks.testing.Test;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.File;

public final class GradleTaskUtil {

  private static @Nullable Object getProperty(@NotNull Task task, @NotNull String propertyName) {
    ExtensionContainer extensions = task.getExtensions();
    ExtraPropertiesExtension propertiesExtension = extensions.getExtraProperties();
    if (!propertiesExtension.has(propertyName)) {
      return null;
    }
    return propertiesExtension.get(propertyName);
  }

  public static boolean getBooleanProperty(@NotNull Task task, @NotNull String propertyName, boolean defaultValue) {
    Object value = getProperty(task, propertyName);
    if (value == null) {
      return defaultValue;
    }
    return Boolean.parseBoolean(value.toString());
  }

  public static @Nullable Class<?> getTaskIdentityType(@NotNull TaskInternal task) {
    return task.getTaskIdentity().type;
  }

  public static @NotNull File getTaskArchiveFile(@NotNull AbstractArchiveTask task) {
    return task.getArchiveFile().get().getAsFile();
  }

  public static @NotNull String getTaskArchiveFileName(@NotNull AbstractArchiveTask task) {
    return task.getArchiveFileName().get();
  }

  public static void setTaskTestForkEvery(@NotNull Test task, long forkEvery) {
    if (GradleVersionUtil.isCurrentGradleAtLeast("8.1")) {
      task.setForkEvery(forkEvery);
      return;
    }
    GradleReflectionUtil.setValue(task, "setForkEvery", Long.class, forkEvery);
  }
}
