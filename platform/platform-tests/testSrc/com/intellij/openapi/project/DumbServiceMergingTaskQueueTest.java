// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.project;

import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.project.DumbServiceMergingTaskQueue.QueuedDumbModeTask;
import com.intellij.platform.util.progress.RawProgressReporter;
import com.intellij.platform.util.progress.RawProgressReporterImpl;
import com.intellij.testFramework.junit5.TestApplication;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

@TestApplication
public class DumbServiceMergingTaskQueueTest {
  private final DumbServiceMergingTaskQueue myQueue = new DumbServiceMergingTaskQueue();

  private void runAllTasks() {
    while (true) {
      try (@Nullable QueuedDumbModeTask nextTask = myQueue.extractNextTask()) {
        if (nextTask == null) return;
        nextTask.executeTask(new RawProgressReporter() {});
      }
    }
  }

  @Test
  public void testDumbModeTasksAreNotMergedByDefault() {
    List<Integer> childLog = new ArrayList<>();
    for (int i = 0; i < 100; i++) {
      int taskId = i;
      myQueue.addTask(new DumbModeTask() {
        @Override
        public void performInDumbMode(@NotNull ProgressIndicator indicator) {
          childLog.add(taskId);
        }
      });
    }
    runAllTasks();
    assertEquals(100, childLog.size(), "Every child task are not unique, all must be executed: " + childLog);
  }

}
