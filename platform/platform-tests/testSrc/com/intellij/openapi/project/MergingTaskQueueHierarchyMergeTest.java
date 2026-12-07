// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.project;

import com.intellij.openapi.project.MergingTaskQueueTest.LoggingTask;
import com.intellij.platform.util.progress.RawProgressReporter;
import com.intellij.testFramework.junit5.TestApplication;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BiFunction;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

// parent task may know nothing about children, so the following may happen (just like in case with `equals` with inheritance):
// parent.tryMergeWith(child) != parent.tryMergeWith(child)
// these tests are to verify that MergingQueue does not do unexpected merges
@TestApplication
public class MergingTaskQueueHierarchyMergeTest {
  private static class ParentTask extends LoggingTask {
    private static final BiFunction<LoggingTask, LoggingTask, LoggingTask> DEFAULT_TRY_MERGE =
      (thiz, that) -> (that instanceof ParentTask) ? thiz : null;

    ParentTask(int taskId, List<Integer> executeLog) {
      super(taskId, executeLog, null, DEFAULT_TRY_MERGE);
    }

    ParentTask(int taskId, @Nullable List<Integer> performLog, @Nullable List<Integer> disposeLog,
               BiFunction<LoggingTask, LoggingTask, LoggingTask> tryMergeWithFn) {
      super(taskId, performLog, disposeLog, tryMergeWithFn);
    }
  }

  private static class ChildTask extends ParentTask {
    private static final BiFunction<LoggingTask, LoggingTask, LoggingTask> DEFAULT_TRY_MERGE =
      (thiz, that) -> (that instanceof ChildTask) ? thiz : null;

    ChildTask(int taskId, List<Integer> executeLog) {
      super(taskId, executeLog, null, DEFAULT_TRY_MERGE);
    }
  }

  private final MergingTaskQueue<LoggingTask> myQueue = new MergingTaskQueue<>();

  private void runAllTasks() {
    while (true) {
      try (MergingTaskQueue.QueuedTask<?> nextTask = myQueue.extractNextTask()) {
        if (nextTask == null) return;
        nextTask.executeTask(new RawProgressReporter() {});
      }
    }
  }

  @BeforeEach
  void setUp() {
    ParentTask parent = new ParentTask(1, null);
    ChildTask child = new ChildTask(2, null);

    assertSame(parent, parent.tryMergeWith(child), "Precondition failed");
    assertSame(parent, parent.tryMergeWith(parent), "Precondition failed");
    assertNull(child.tryMergeWith(parent), "Precondition failed");
    assertSame(child, child.tryMergeWith(child), "Precondition failed");
  }

  @Test
  public void testTasksFromTheSameClassHierarchyAlwaysMergedFromChildSide() {
    ///////////////////      try order: parent,child      /////////////////////////
    List<Integer> executedTasks = new ArrayList<>();
    ParentTask parent = new ParentTask(1, executedTasks);
    ChildTask child = new ChildTask(2, executedTasks);
    myQueue.addTask(parent);
    myQueue.addTask(child);
    runAllTasks();
    // Parent should not be merged with child (for safety reasons) because they have different types
    assertThat(executedTasks).containsExactlyInAnyOrder(1, 2);

    ///////////////////  try reverse order: child,parent  /////////////////////////
    executedTasks.clear();
    parent = new ParentTask(1, executedTasks);
    child = new ChildTask(2, executedTasks);
    myQueue.addTask(child);
    myQueue.addTask(parent);
    runAllTasks();
    // Parent should not be merged with child (for safety reasons) because they have different types
    assertThat(executedTasks).containsExactlyInAnyOrder(1, 2);
  }
}
