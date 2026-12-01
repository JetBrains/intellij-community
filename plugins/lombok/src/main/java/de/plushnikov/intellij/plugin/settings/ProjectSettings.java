// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package de.plushnikov.intellij.plugin.settings;

import com.intellij.ide.util.PropertiesComponent;
import com.intellij.openapi.project.Project;
import org.jetbrains.annotations.NotNull;

public final class ProjectSettings {
  private static final String PREFIX = "LombokPlugin";

  public static final String IS_LOMBOK_JPS_FIX_ENABLED = PREFIX + "IS_LOMBOK_JPS_FIX_ENABLED";

  public static boolean isEnabled(@NotNull Project project, final String propertyName) {
    return PropertiesComponent.getInstance(project).getBoolean(propertyName, true);
  }

  public static boolean isEnabled(@NotNull Project project, final String propertyName, boolean defaultValue) {
    return PropertiesComponent.getInstance(project).getBoolean(propertyName, defaultValue);
  }

  public static void setEnabled(@NotNull Project project, final String propertyName, boolean value) {
    PropertiesComponent.getInstance(project).setValue(propertyName, String.valueOf(value), "");
  }
}
