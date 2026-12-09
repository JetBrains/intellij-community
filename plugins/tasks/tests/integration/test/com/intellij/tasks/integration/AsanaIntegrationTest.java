// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.tasks.integration;

import com.intellij.openapi.project.Project;
import com.intellij.tasks.Task;
import com.intellij.tasks.generic.GenericRepository;
import com.intellij.tasks.generic.GenericRepositoryType;
import com.intellij.tasks.generic.GenericTask;
import com.intellij.tasks.impl.TaskManagerImpl;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static com.intellij.tasks.TaskManagerFixture.taskManagerFixture;
import static com.intellij.tasks.TaskTestUtil.TaskBuilder;
import static com.intellij.tasks.TaskTestUtil.assertTasksEqual;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * @author Mikhail Golubev
 */
@TestApplication
public class AsanaIntegrationTest {
  private static final TestFixture<Project> projectFixture = projectFixture();

  private final TestFixture<TaskManagerImpl> taskManagerFixture = taskManagerFixture(projectFixture);

  private GenericRepository myRepository;

  private static final String TASK_LIST_RESPONSE = """
    {
      "data": [
        {
          "id": 5479650606120,
          "name": "Task #1"
        },
        {
          "id": 5202014833559,
          "name": "Task #2"
        }
      ]
    }""";

  private static final String SINGLE_TASK_RESPONSE = """
    {
      "data": {
        "id": 7119324862208,
        "created_at": "2013-08-02T12:13:20.372Z",
        "modified_at": "2013-08-21T16:36:36.290Z",
        "name": "Task #2",
        "notes": "This is task #2 description",
        "assignee": {
          "id": 5202009297038,
          "name": "someuser"
        },
        "completed": true,
        "assignee_status": "inbox",
        "completed_at": "2013-08-21T16:36:35.574Z",
        "due_on": null,
        "projects": [
          {
            "id": 7119324862204,
            "name": "someproject"
          }
        ],
        "tags": [],
        "workspace": {
          "id": 5202014679955,
          "name": "someworkspace"
        },
        "parent": null,
        "followers": [
          {
            "id": 5202009297038,
            "name": "someuser"
          }
        ]
      }
    }""";

  @BeforeEach
  void setUp() {
    final GenericRepositoryType genericType = new GenericRepositoryType();
    myRepository = (GenericRepository)genericType.new AsanaRepository().createRepository();
  }

  @Test
  public void testParsingTaskList() throws Exception {
    // Don't forget to extract summary here, even though it doesn't happen when myRepository#getIssues is called
    myRepository.setDownloadTasksInSeparateRequests(false);
    Task[] tasks = myRepository.getActiveResponseHandler().parseIssues(TASK_LIST_RESPONSE, 50);
    List<Task> expected = List.of(new GenericTask("5479650606120", "Task #1", myRepository),
                                  new GenericTask("5202014833559", "Task #2", myRepository));
    assertTasksEqual(expected, Arrays.asList(tasks));
  }

  @Test
  public void testParsingSingleTask() throws Exception {
    Task task = myRepository.getActiveResponseHandler().parseIssue(SINGLE_TASK_RESPONSE);
    assertNotNull(task);
    assertTasksEqual(
      new TaskBuilder("7119324862208", "Task #2", myRepository)
        .withDescription("This is task #2 description")
        .withClosed(true)
        .withCreated("2013-08-02T12:13:20.372Z")
        .withUpdated("2013-08-21T16:36:36.290Z"),
      task);
  }
}
