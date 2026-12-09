// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.tasks.integration;

import com.google.gson.Gson;
import com.intellij.configurationStore.XmlSerializer;
import com.intellij.openapi.project.Project;
import com.intellij.tasks.Task;
import com.intellij.tasks.gitlab.GitlabRepository;
import com.intellij.tasks.gitlab.GitlabRepositoryType;
import com.intellij.tasks.gitlab.GitlabTask;
import com.intellij.tasks.gitlab.model.GitlabIssue;
import com.intellij.tasks.gitlab.model.GitlabProject;
import com.intellij.tasks.impl.LocalTaskImpl;
import com.intellij.tasks.impl.TaskManagerImpl;
import com.intellij.tasks.impl.TaskUtil;
import com.intellij.tasks.impl.gson.TaskGsonUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.containers.ContainerUtil;
import one.util.streamex.StreamEx;
import org.jdom.Element;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import java.util.Collections;
import java.util.List;

import static com.intellij.tasks.TaskManagerFixture.taskManagerFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author Mikhail Golubev
 */
@TestApplication
public class GitlabIntegrationTest {
  private static final TestFixture<Project> projectFixture = projectFixture();

  private final TestFixture<TaskManagerImpl> taskManagerFixture = taskManagerFixture(projectFixture);

  private static final Gson GSON = TaskGsonUtil.createDefaultBuilder().create();
  private static final String SERVER_URL = System.getProperty("tasks.tests.gitlab.server");
  private static final String TOKEN = System.getProperty("tasks.tests.gitlab.password");
  private GitlabRepository myRepository;

  @RegisterExtension
  static final ServerUnavailabilityHandler serverUnavailability = new ServerUnavailabilityHandler("GitLab test server " + SERVER_URL);

  @Test
  public void testCommitMessageFormat() {
    String issueJson = """
      {
          "id": 1,
          "iid": 2,
          "project_id": 3,
          "title": "Sample title",
          "state": "opened",
          "updated_at": "2013-11-14T12:30:39Z",
          "created_at": "2013-11-14T12:30:39Z"
      }""";

    String projectJson = """
      {
         "id": 3,
         "name": "project-1"
      }""";

    GitlabIssue issue = GSON.fromJson(issueJson, GitlabIssue.class);
    GitlabProject project = GSON.fromJson(projectJson, GitlabProject.class);

    myRepository.setProjects(Collections.singletonList(project));
    myRepository.setShouldFormatCommitMessage(true);
    myRepository.setCommitMessageFormat("{project} {number} {id} {summary}");

    LocalTaskImpl localTask = new LocalTaskImpl(new GitlabTask(myRepository, issue));
    String changeListComment = TaskUtil.getChangeListComment(localTask);
    assertEquals("project-1 2 #2 Sample title", changeListComment);

    myRepository.setProjects(Collections.emptyList());
    localTask = new LocalTaskImpl(new GitlabTask(myRepository, issue));
    changeListComment = TaskUtil.getChangeListComment(localTask);
    // Project is unknown, so "" is substituted instead
    assertEquals("2 #2 Sample title", changeListComment);
  }

  @Test
  public void testIssueFilteringByState() throws Exception {
    final GitlabProject project = ContainerUtil.find(myRepository.fetchProjects(), p -> p.getName().equals("Issue Filtering Tests"));
    assertNotNull(project);
    myRepository.setCurrentProject(project);

    final Task[] allIssues = myRepository.getIssues("", 0, 20, true);
    assertThat(allIssues).hasSize(2);
    assertNotNull(ContainerUtil.find(allIssues, task -> task.isClosed() && task.getSummary().equals("Closed Issue #1")));
    assertNotNull(ContainerUtil.find(allIssues, task -> !task.isClosed() && task.getSummary().equals("Opened Issue #1")));

    final Task[] openedIssues = myRepository.getIssues("", 0, 20, false);
    assertThat(openedIssues).hasSize(1);
    assertFalse(openedIssues[0].isClosed());
    assertEquals("Opened Issue #1", openedIssues[0].getSummary());
  }

  // IDEA-136499
  @Test
  public void testPresentableId() throws Exception {
    final GitlabIssue issue = myRepository.fetchIssue(9 /* ID Formatting Tests */, 1);
    assertNotNull(issue);
    assertEquals(4, issue.getId());
    assertEquals(1, issue.getLocalId());
    assertEquals(9, issue.getProjectId());

    final GitlabTask task = new GitlabTask(myRepository, issue);
    assertEquals("#1", task.getPresentableId());
    assertEquals("1", task.getNumber());
    assertEquals("ID Formatting Tests", task.getProject());
    assertEquals("4", task.getId());
    assertEquals("#1: First issue", task.toString());
    myRepository.setShouldFormatCommitMessage(true);
    assertEquals("#1 First issue", myRepository.getTaskComment(task));
  }

  @Test
  public void testUpdatingTimeSpent() throws Exception {
    final int issueID = 3 + (int)(Math.random() * 10);
    final GitlabIssue issue = myRepository.fetchIssue(8 /* Time Tracking Tests */, issueID);
    final int secondsBefore = issue.getTimeSpent();
    assertNotNull(issue);

    final GitlabTask task = new GitlabTask(myRepository, issue);
    myRepository.updateTimeSpent(new LocalTaskImpl(task), "1s", "");

    final GitlabIssue issue_updated = myRepository.fetchIssue(8 /* Time Tracking Tests */, issueID);
    assertNotNull(issue_updated);
    assertTrue(issue_updated.getTimeSpent() > secondsBefore);
  }

  // IDEA-198199
  @Test
  public void testUnspecifiedProjectIdSerialized() {
    myRepository.setCurrentProject(GitlabRepository.UNSPECIFIED_PROJECT);
    final List<Element> options = XmlSerializer.serialize(myRepository).getChildren("option");
    final String serializedId = StreamEx.of(options)
      .findFirst(elem -> "currentProject".equals(elem.getAttributeValue("name")))
      .map(elem -> elem.getChild("GitlabProject"))
      .map(elem -> elem.getAttributeValue("id"))
      .orElse(null);
    assertEquals("-1", serializedId);
  }

  @BeforeEach
  void setUp() throws Exception {
    myRepository = (GitlabRepository)new GitlabRepositoryType().createRepository();
    myRepository.setUrl(SERVER_URL);
    myRepository.setPassword(TOKEN);
  }
}
