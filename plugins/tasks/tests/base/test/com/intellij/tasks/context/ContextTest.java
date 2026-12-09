// Copyright 2000-2019 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.

package com.intellij.tasks.context;

import com.intellij.openapi.Disposable;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.project.ex.ProjectEx;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.tasks.impl.TaskManagerImpl;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.TestDisposable;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.util.List;

import static com.intellij.tasks.TaskManagerFixture.taskManagerFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author Dmitry Avdeev
 */
@TestApplication
public class ContextTest {
  private static final TestFixture<Project> projectFixture = projectFixture();

  private final TestFixture<TaskManagerImpl> taskManagerFixture = taskManagerFixture(projectFixture);

  @BeforeEach
  void setUp(@TestDisposable Disposable disposable) {
    WorkingContextManager.getInstance(projectFixture.get()).enableUntil(disposable);
  }

  @Test
  public void testSaveContext() {
    WorkingContextManager manager = getContextManager();

    manager.saveContext("first", "comment");
    manager.clearContext();
    manager.loadContext("first");

    manager.saveContext(taskManagerFixture.get().getActiveTask());
    manager.clearContext();
    manager.restoreContext(taskManagerFixture.get().getActiveTask());
  }

  @Test
  public void testPack() throws Exception {
    ProjectEx project = (ProjectEx)projectFixture.get();
    String name = project.getName();
    WorkingContextManager contextManager = getContextManager();
    try {
      project.setProjectName("pack");
      contextManager.getContextFile().delete();

      for (int i = 0; i < 5; i++) {
        contextManager.saveContext("context" + i, null);
        Thread.sleep(2000);
      }
      List<ContextInfo> history = contextManager.getContextHistory();
      ContextInfo first = history.get(0);
      System.out.println(first.date);
      ContextInfo last = history.get(history.size() - 1);
      System.out.println(last.date);
      contextManager.pack(3, 1);
      history = contextManager.getContextHistory();
      assertEquals(3, history.size());
      System.out.println(history.get(0).date);
      assertEquals("/context2", history.get(0).name);
    }
    finally {
      project.setProjectName(name);
    }
  }

  @Test
  public void testContextFileRepair() throws Exception {
    WorkingContextManager manager = getContextManager();
    manager.saveContext("foo", "bar");
    File file = manager.getContextFile();
    assertTrue(file.length() > 0);
    FileUtil.writeToFile(file, "123");   // corrupt it
    manager.saveContext("foo", "bar");
  }

  @Test
  public void testContextFileName() {
    ProjectEx project = (ProjectEx)projectFixture.get();
    String name = project.getName();
    try {
      project.setProjectName("invalid | name");
      getContextManager().saveContext("foo", "bar");
    }
    finally {
      project.setProjectName(name);
    }
  }

  private WorkingContextManager getContextManager() {
    return WorkingContextManager.getInstance(projectFixture.get());
  }
}
