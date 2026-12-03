// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.execution.impl;

import com.intellij.execution.ExecutionManager;
import com.intellij.execution.process.ProcessHandler;
import com.intellij.execution.process.ScriptRunnerUtil;
import com.intellij.execution.ui.RunContentDescriptor;
import com.intellij.openapi.util.Conditions;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.util.containers.ContainerUtil;
import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.Objects;

import static org.junit.jupiter.api.Assertions.assertEquals;

public final class ExecutionTestUtil {
  private ExecutionTestUtil() {
  }

  @NotNull
  public static RunContentDescriptor getSingleRunContentDescriptor(@NotNull ExecutionManager executionManager) {
    List<RunContentDescriptor> descriptors = executionManager.getRunningDescriptors(Conditions.alwaysTrue());
    String actualDescriptorsMsg = stringifyDescriptors(descriptors);
    assertEquals(1, descriptors.size(), actualDescriptorsMsg);
    RunContentDescriptor descriptor = ContainerUtil.getFirstItem(descriptors);
    return Objects.requireNonNull(descriptor);
  }

  public static void terminateAllRunningDescriptors(@NotNull ExecutionManager executionManager) {
    List<RunContentDescriptor> descriptors = executionManager.getRunningDescriptors(Conditions.alwaysTrue());
    for (RunContentDescriptor descriptor : descriptors) {
      ProcessHandler processHandler = descriptor.getProcessHandler();
      if (processHandler != null) {
        ScriptRunnerUtil.terminateProcessHandler(processHandler, 0, null);
      }
    }
  }

  @NotNull
  private static String stringifyDescriptors(@NotNull List<? extends RunContentDescriptor> descriptors) {
    return "Actual descriptors: " + StringUtil.join(descriptors, descriptor -> {
      if (descriptor == null) {
        return "null";
      }
      ProcessHandler processHandler = descriptor.getProcessHandler();
      return String.format("[%s, %s]",
                           descriptor.getDisplayName(),
                           processHandler != null ? processHandler.getClass().getName() : null);
    }, ", ");
  }
}
