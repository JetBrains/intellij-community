// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.actions.runAnything.handlers;

import com.intellij.execution.filters.TextConsoleBuilder;
import com.intellij.execution.process.KillableProcessHandler;
import com.intellij.openapi.extensions.ExtensionPointName;
import com.intellij.openapi.extensions.TechnologyAware;
import com.intellij.openapi.extensions.TechnologyAwareExtensionPointName;
import com.intellij.openapi.project.Project;
import com.intellij.util.containers.ContainerUtil;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * This class customizes 'run anything' command execution settings depending on input command
 */
@TechnologyAware
public abstract class RunAnythingCommandHandler {
  public static final ExtensionPointName<RunAnythingCommandHandler> EP_NAME =
    ExtensionPointName.create("com.intellij.runAnything.commandHandler");
  private static final TechnologyAwareExtensionPointName<RunAnythingCommandHandler> HANDLERS =
    new TechnologyAwareExtensionPointName<>(EP_NAME);

  public abstract boolean isMatched(@NotNull Project project, @NotNull String commandLine);

  /**
   * See {@link KillableProcessHandler#shouldKillProcessSoftly()} for details.
   */
  public boolean shouldKillProcessSoftly() {
    return true;
  }

  /**
   * Provides custom output to be printed in console on the process terminated.
   * E.g. command execution time could be reported on a command execution terminating.
   *
   * @param creationTime time of process created and started to execute
   */
  public @Nullable String getProcessTerminatedCustomOutput(long creationTime) {
    return null;
  }

  /**
   * Creates console builder for matched command
   */
  public abstract TextConsoleBuilder getConsoleBuilder(@NotNull Project project);

  /**
   * Returns the first handler that applies to {@code project} and matches {@code commandLine}.
   */
  public static @Nullable RunAnythingCommandHandler getMatchedHandler(@NotNull Project project, @NotNull String commandLine) {
    return ContainerUtil.find(HANDLERS.extensionList(project), handler -> handler.isMatched(project, commandLine));
  }
}