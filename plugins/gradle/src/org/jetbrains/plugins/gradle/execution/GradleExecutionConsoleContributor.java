// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.execution;

import com.intellij.execution.filters.Filter;
import com.intellij.execution.runners.ExecutionEnvironment;
import com.intellij.execution.ui.ConsoleView;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.extensions.ExtensionPointName;
import com.intellij.openapi.externalSystem.model.task.ExternalSystemTask;
import com.intellij.openapi.project.Project;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * Extends the execution console of a Gradle task that {@link GradleExecutionConsoleManager} creates.
 * All contributors apply to the same console, so a contributor doesn't replace the console of the Gradle plugin or of another contributor.
 */
@ApiStatus.Internal
public interface GradleExecutionConsoleContributor {

  ExtensionPointName<GradleExecutionConsoleContributor> EP_NAME =
    ExtensionPointName.create("org.jetbrains.plugins.gradle.executionConsoleContributor");

  /**
   * Decorates the execution console of the given Gradle task.
   */
  default @NotNull ConsoleView decorateConsole(
    @NotNull Project project,
    @NotNull ExternalSystemTask task,
    @Nullable ExecutionEnvironment env,
    @NotNull ConsoleView console
  ) {
    return console;
  }

  /**
   * Provides the actions of the build tree context menu of the given Gradle task.
   */
  default AnAction @NotNull [] getContextActions(
    @NotNull Project project,
    @NotNull ExternalSystemTask task,
    @Nullable ExecutionEnvironment env
  ) {
    return AnAction.EMPTY_ARRAY;
  }

  /**
   * Provides the filters of the build output of the given Gradle task.
   */
  default Filter @NotNull [] getConsoleFilters(
    @NotNull Project project,
    @NotNull ExternalSystemTask task,
    @Nullable ExecutionEnvironment env
  ) {
    return Filter.EMPTY_ARRAY;
  }
}
