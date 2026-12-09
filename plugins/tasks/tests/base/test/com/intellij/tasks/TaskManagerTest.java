// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.tasks;

import com.intellij.configurationStore.XmlSerializer;
import com.intellij.notification.Notification;
import com.intellij.notification.Notifications;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.progress.EmptyProgressIndicator;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Ref;
import com.intellij.tasks.actions.TaskSearchSupport;
import com.intellij.tasks.impl.LocalTaskImpl;
import com.intellij.tasks.impl.TaskManagerImpl;
import com.intellij.tasks.impl.TaskProjectConfiguration;
import com.intellij.tasks.youtrack.YouTrackRepository;
import com.intellij.tasks.youtrack.YouTrackRepositoryType;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.TestDisposable;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jdom.Element;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.List;

import static com.intellij.tasks.TaskManagerFixture.taskManagerFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author Dmitry Avdeev
 */
@TestApplication
public class TaskManagerTest {
  private static final TestFixture<Project> projectFixture = projectFixture();

  private final TestFixture<TaskManagerImpl> taskManagerFixture = taskManagerFixture(projectFixture);

  @Test
  public void testTaskSwitch(@TestDisposable Disposable disposable) {
    TaskManagerImpl taskManager = taskManagerFixture.get();
    final Ref<Integer> count = Ref.create(0);
    taskManager.addTaskListener(new TaskListenerAdapter() {
      @Override
      public void taskActivated(@NotNull LocalTask task) {
        count.set(count.get() + 1);
      }
    }, disposable);
    taskManager.activateTask(taskManager.createLocalTask("foo"), false);
    assertEquals(1, count.get().intValue());

    taskManager.activateTask(taskManager.createLocalTask("bar"), false);
    assertEquals(2, count.get().intValue());
  }

  @Test
  public void testNotifications(@TestDisposable Disposable disposable) {
    TaskManagerImpl taskManager = taskManagerFixture.get();
    final Ref<Notification> notificationRef = new Ref<>();
    projectFixture.get().getMessageBus().connect(disposable).subscribe(Notifications.TOPIC, new Notifications() {
      @Override
      public void notify(@NotNull Notification notification) {
        notificationRef.set(notification);
      }
    });

    TestRepository repository = new TestRepository() {
      @Override
      public Task[] getIssues(@Nullable String query, int max, long since) throws Exception {
        throw new Exception();
      }
    };
    taskManager.setRepositories(Collections.singletonList(repository));

    taskManager.updateIssues(null);

    assertNull(notificationRef.get());

    TaskSearchSupport.getRepositoriesTasks(projectFixture.get(), "", 0, 100, true, false, new EmptyProgressIndicator());

    assertNotNull(notificationRef.get());
  }

  @Test
  public void testSharedServers() {
    TaskManagerImpl taskManager = taskManagerFixture.get();
    TaskRepository repository = new YouTrackRepository(new YouTrackRepositoryType());
    repository.setShared(true);
    taskManager.setRepositories(Collections.singletonList(repository));

    TaskProjectConfiguration configuration = projectFixture.get().getService(TaskProjectConfiguration.class);
    TaskProjectConfiguration state = configuration.getState();
    assertNotNull(state);
    assertEquals(1, state.servers.size());
    Element element = XmlSerializer.serialize(state);

    configuration.servers.clear();
    taskManager.setRepositories(Collections.emptyList());

    configuration.loadState(XmlSerializer.deserialize(element, TaskProjectConfiguration.class));
    assertEquals(1, state.servers.size());

    taskManager.callProjectOpened();

    TaskRepository[] repositories = taskManager.getAllRepositories();
    assertEquals(1, repositories.length);
    assertTrue(repositories[0].isShared());
  }

  @Test
  public void testRemoveShared() {
    TaskManagerImpl taskManager = taskManagerFixture.get();
    TaskRepository repository = new YouTrackRepository(new YouTrackRepositoryType());
    repository.setShared(true);
    taskManager.setRepositories(Collections.singletonList(repository));

    taskManager.setRepositories(Collections.emptyList());

    TaskProjectConfiguration configuration = projectFixture.get().getService(TaskProjectConfiguration.class);
    assertEquals(0, configuration.getState().servers.size());
  }

  @Test
  public void testIssuesCacheSurvival() {
    TaskManagerImpl taskManager = taskManagerFixture.get();
    final Ref<Boolean> stopper = new Ref<>(Boolean.FALSE);
    TestRepository repository = new TestRepository(new LocalTaskImpl("foo", "bar")) {
      @Override
      public Task[] getIssues(@Nullable String query, int max, long since) throws Exception {
        if (stopper.get()) throw new Exception();
        return super.getIssues(query, max, since);
      }
    };
    taskManager.setRepositories(Collections.singletonList(repository));

    List<Task> issues = taskManager.getIssues("");
    assertEquals(1, issues.size());

    stopper.set(Boolean.TRUE);
    TaskSearchSupport.getRepositoriesTasks(projectFixture.get(), "", 0, 100, true, false, new EmptyProgressIndicator());
    assertEquals(1, issues.size());
  }

  @Test
  public void testTaskHistoryLength() {
    TaskManagerImpl taskManager = taskManagerFixture.get();
    TestRepository repository = new TestRepository();
    int historyLength = taskManager.getState().taskHistoryLength;
    for (int i = 0; i < historyLength + 100; i++) {
      taskManager.addTask(new TaskTestUtil.TaskBuilder(Integer.toString(i), "", repository).withClosed(true));
    }
    assertEquals(historyLength, taskManager.getLocalTasks().size());
    assertEquals(Integer.toString(historyLength + 100 - 1), taskManager.getLocalTasks().get(historyLength - 1).getId());
  }

  @Test
  public void testBranchNameSuggestion() {
    TaskTestUtil.TaskBuilder task = new TaskTestUtil.TaskBuilder("IDEA-666", "Bad news", null);
    TaskManagerImpl taskManager = taskManagerFixture.get();
    assertEquals("IDEA-666", taskManager.suggestBranchName(task));
    String format = taskManager.getState().branchNameFormat;
    try {
      taskManager.getState().branchNameFormat = "feature/{id}";
      assertEquals("feature/IDEA-666", taskManager.suggestBranchName(task));
      taskManager.getState().branchNameFormat = "{id}_{summary}";
      assertEquals("IDEA-666_Bad-news", taskManager.suggestBranchName(task));
    }
    finally {
      taskManager.getState().branchNameFormat = format;
    }
  }

  @Test
  public void testPreserveTaskUrl() {
    TaskManagerImpl taskManager = taskManagerFixture.get();
    String url = "http://server/foo";
    taskManager.addTask(new TaskTestUtil.TaskBuilder("foo", "summary", null).withIssueUrl(url));
    TaskManagerImpl.Config config = getConfig();
    LocalTaskImpl task = config.tasks.get(1);
    assertEquals(url, task.getIssueUrl());
  }

  private TaskManagerImpl.Config getConfig() {
    Element element = XmlSerializer.serialize(taskManagerFixture.get().getState());
    return XmlSerializer.deserialize(element, TaskManagerImpl.Config.class);
  }

  @Test
  public void testRestoreRepository() {
    TaskManagerImpl taskManager = taskManagerFixture.get();
    TestRepository repository = new TestRepository();
    repository.setUrl("http://server");
    taskManager.setRepositories(Collections.singletonList(repository));

    TaskTestUtil.TaskBuilder issue = new TaskTestUtil.TaskBuilder("foo", "summary", repository).withIssueUrl(repository.getUrl() + "/foo");
    taskManager.activateTask(issue, false);
    TaskManagerImpl.Config config = getConfig();
    taskManager.loadState(config);

    assertEquals(repository, taskManager.getActiveTask().getRepository());
  }

  @Test
  public void testCopyPresentableName() {
    LocalTaskImpl task = new LocalTaskImpl("007", "");
    LocalTaskImpl copy = new LocalTaskImpl(task);
    copy.setSummary("foo");
    assertEquals("foo", copy.getPresentableName());
  }

  @Test
  public void testUpdateToVelocity() {
    TaskManagerImpl taskManager = taskManagerFixture.get();
    TaskManagerImpl.Config config = getConfig();
    config.branchNameFormat = "{id}";
    config.changelistNameFormat = "{id} {summary}";
    taskManager.loadState(config);
    assertEquals("${id}", taskManager.getState().branchNameFormat);
    assertEquals("${id} ${summary}", taskManager.getState().changelistNameFormat);
  }
}
