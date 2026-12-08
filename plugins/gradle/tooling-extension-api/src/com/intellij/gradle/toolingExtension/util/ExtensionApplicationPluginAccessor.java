// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.gradle.toolingExtension.util;

import org.gradle.api.Project;
import org.gradle.api.plugins.JavaApplication;
import org.jetbrains.annotations.Nullable;

class ExtensionApplicationPluginAccessor implements ApplicationPluginAccessor {

  private static final boolean is64OrBetter = GradleVersionUtil.isCurrentGradleAtLeast("6.4");

  private final Project myGradleProject;

  ExtensionApplicationPluginAccessor(Project gradleProject) {
    myGradleProject = gradleProject;
  }

  @Override
  public @Nullable String getMainClass() {
    JavaApplication javaApplicationExtension = myGradleProject.getExtensions().findByType(JavaApplication.class);
    if (javaApplicationExtension == null) return null;
    // JavaApplication#getMainClass was added in Gradle 6.4
    if (is64OrBetter) {
      return javaApplicationExtension.getMainClass().get();
    }
    // JavaApplication#getMainClassName was removed in Gradle 8.0
    return GradleReflectionUtil.getValue(javaApplicationExtension, "getMainClassName", String.class);
  }
}
