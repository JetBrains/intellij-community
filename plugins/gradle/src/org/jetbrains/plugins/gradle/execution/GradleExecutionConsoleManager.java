// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.execution;

import com.intellij.build.BuildViewSettingsProvider;
import com.intellij.execution.filters.Filter;
import com.intellij.execution.runners.ExecutionEnvironment;
import com.intellij.execution.ui.ConsoleView;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.externalSystem.model.ProjectSystemId;
import com.intellij.openapi.externalSystem.model.task.ExternalSystemTask;
import com.intellij.openapi.externalSystem.service.execution.DefaultExternalSystemExecutionConsoleManager;
import com.intellij.openapi.externalSystem.service.internal.ExternalSystemExecuteTaskTask;
import com.intellij.openapi.externalSystem.service.internal.ExternalSystemResolveProjectTask;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Ref;
import com.intellij.util.containers.ContainerUtil;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.plugins.gradle.execution.build.GradleBuildViewSettingsProvider;
import org.jetbrains.plugins.gradle.execution.filters.ReRunSyncFilter;
import org.jetbrains.plugins.gradle.execution.filters.ReRunTaskFilter;
import org.jetbrains.plugins.gradle.util.GradleConstants;

import java.util.ArrayList;

/**
 * @author Vladislav.Soroka
 */
public class GradleExecutionConsoleManager extends DefaultExternalSystemExecutionConsoleManager {

  @Override
  public @NotNull ProjectSystemId getExternalSystemId() {
    return GradleConstants.SYSTEM_ID;
  }

  @Override
  protected @NotNull ConsoleView createConsoleView(@NotNull Project project,
                                                   @NotNull ExternalSystemTask task,
                                                   @Nullable ExecutionEnvironment env) {
    var executionConsole = super.createConsoleView(project, task, env);
    for (var filter : getConsoleFilters(project, task, env)) {
      executionConsole.addMessageFilter(filter);
    }
    return decorateConsole(project, task, env, executionConsole);
  }

  @Override
  public @NotNull BuildViewSettingsProvider getExecutionConsoleSettings() {
    return GradleBuildViewSettingsProvider.INSTANCE;
  }

  @Override
  public boolean isApplicableFor(@NotNull ExternalSystemTask task) {
    return GradleConstants.SYSTEM_ID.equals(task.getId().getProjectSystemId());
  }

  @Override
  public Filter[] getCustomExecutionFilters(@NotNull Project project,
                                            @NotNull ExternalSystemTask task,
                                            @Nullable ExecutionEnvironment env) {
    var filters = new ArrayList<Filter>();
    GradleExecutionConsoleContributor.EP_NAME.forEachExtensionSafe(contributor -> {
      ContainerUtil.addAll(filters, contributor.getConsoleFilters(project, task, env));
    });
    ContainerUtil.addAll(filters, super.getCustomExecutionFilters(project, task, env));

    if (task instanceof ExternalSystemExecuteTaskTask executeTaskTask) {
      filters.add(new ReRunTaskFilter(executeTaskTask, env));
    }
    if (task instanceof ExternalSystemResolveProjectTask resolveProjectTask) {
      filters.add(new ReRunSyncFilter(resolveProjectTask, project));
    }

    return filters.toArray(Filter.EMPTY_ARRAY);
  }

  @Override
  public AnAction[] getCustomContextActions(@NotNull Project project,
                                            @NotNull ExternalSystemTask task,
                                            @Nullable ExecutionEnvironment env) {
    var actions = new ArrayList<AnAction>();
    GradleExecutionConsoleContributor.EP_NAME.forEachExtensionSafe(contributor -> {
      ContainerUtil.addAll(actions, contributor.getContextActions(project, task, env));
    });
    ContainerUtil.addAll(actions, super.getCustomContextActions(project, task, env));
    return actions.toArray(AnAction.EMPTY_ARRAY);
  }

  private static @NotNull ConsoleView decorateConsole(@NotNull Project project,
                                                      @NotNull ExternalSystemTask task,
                                                      @Nullable ExecutionEnvironment env,
                                                      @NotNull ConsoleView console) {
    var decoratedConsole = new Ref<>(console);
    GradleExecutionConsoleContributor.EP_NAME.forEachExtensionSafe(contributor -> {
      decoratedConsole.set(contributor.decorateConsole(project, task, env, decoratedConsole.get()));
    });
    return decoratedConsole.get();
  }
}
