// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.performancePlugin;

import com.intellij.openapi.project.ProjectManager;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.concurrent.CompletableFuture;

public final class CommandsRunner {
  private static CommandsRunner myCommandsRunner;

  private CompletableFuture<?> actionCallback;
  private volatile CompletableFuture<?> setupCallback;

  static synchronized CommandsRunner getInstance() {
    if (myCommandsRunner == null) {
      myCommandsRunner = new CommandsRunner();
    }
    return myCommandsRunner;
  }

  //TODO: add methode with project in parameter? AT-114
  public static void doRunScript(@NotNull String text) {
    ProjectLoadedKt.runPerformanceScript(ProjectManager.getInstance().getOpenProjects()[0], text, false);
  }

  public static void setActionCallback(CompletableFuture<?> actionCallback) {
    getInstance().actionCallback = actionCallback;
  }

  /**
   * Returns whether the commands of the startup script have finished. Before the script starts, the commands
   * are finished only when the script has none.
   */
  public static boolean haveCommandsFinished() {
    CompletableFuture<?> actionCallback = getInstance().actionCallback;
    if (actionCallback == null) {
      return !ProjectLoadedKt.hasStartupScriptCommands();
    }
    return actionCallback.isDone();
  }

  static void setSetupCallback(@NotNull CompletableFuture<?> setupCallback) {
    getInstance().setupCallback = setupCallback;
  }

  /**
   * Returns whether the setup script has ended. Before the script starts, it returns {@code false}.
   * Unlike {@link #haveCommandsFinished()}, it does not include the test script.
   *
   * @throws IllegalStateException if the setup script failed. The IDE then exits.
   */
  public static boolean hasSetupScriptFinished() {
    if (ProjectLoaded.SETUP_SCRIPT_FILE_PATH == null) return true;
    return hasSucceeded(getInstance().setupCallback);
  }

  static boolean hasSucceeded(@Nullable CompletableFuture<?> setupCallback) {
    if (setupCallback == null || !setupCallback.isDone()) return false;
    Throwable failure = setupCallback.handle((result, error) -> error).join();
    // The Driver sends the exception to the test process, which may not have the class of the failure.
    if (failure != null) throw new IllegalStateException("The setup script failed: " + failure);
    return true;
  }

  public static boolean haveCommandsFinishedSuccessfully() {
    return haveCommandsFinished();
  }

  public static boolean haveCommandsFailed() {
    CompletableFuture<?> actionCallback = getInstance().actionCallback;
    return actionCallback != null && actionCallback.isCompletedExceptionally();
  }

  public static int getPid() {
    return Math.toIntExact(ProcessHandle.current().pid());
  }
}