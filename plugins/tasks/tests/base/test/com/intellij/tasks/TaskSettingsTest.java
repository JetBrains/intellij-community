// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.tasks;

import com.intellij.configurationStore.XmlSerializer;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.JDOMUtil;
import com.intellij.tasks.generic.GenericRepositoryType;
import com.intellij.tasks.impl.TaskManagerImpl;
import com.intellij.tasks.youtrack.YouTrackRepository;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jdom.Element;
import org.junit.jupiter.api.Test;

import java.util.Collections;

import static com.intellij.tasks.TaskManagerFixture.taskManagerFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;

@TestApplication
public class TaskSettingsTest {
  private static final TestFixture<Project> projectFixture = projectFixture();

  private final TestFixture<TaskManagerImpl> taskManagerFixture = taskManagerFixture(projectFixture);

  @Test
  public void testCarriageReturnInFormat() throws Exception {
    TaskManagerImpl taskManager = taskManagerFixture.get();
    TaskRepository repository = new YouTrackRepository();
    String format = "foo \n bar";
    repository.setCommitMessageFormat(format);
    taskManager.setRepositories(Collections.singletonList(repository));
    TaskManagerImpl.Config config = taskManager.getState();
    Element element = XmlSerializer.serialize(config);
    Element element1 = JDOMUtil.load(JDOMUtil.writeElement(element));
    TaskManagerImpl.Config deserialize = XmlSerializer.deserialize(element1, TaskManagerImpl.Config.class);
    taskManager.loadState(deserialize);

    TaskRepository[] repositories = taskManager.getAllRepositories();
    assertEquals(format, repositories[0].getCommitMessageFormat());
  }

  @Test
  public void testEmptyState() {
    TaskManagerImpl taskManager = taskManagerFixture.get();
    taskManager.loadState(new TaskManagerImpl.Config());
  }

  @Test
  public void testGenericTestSerialization() {
    TaskManagerImpl taskManager = taskManagerFixture.get();
    GenericRepositoryType type = new GenericRepositoryType();
    TaskRepository repository = type.new AsanaRepository().createRepository();
    taskManager.setRepositories(Collections.singletonList(repository));
    taskManager.getState();
  }
}
