// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.tasks.integration;

import com.intellij.openapi.diagnostic.LogLevel;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.editor.DefaultLanguageHighlighterColors;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.TextRange;
import com.intellij.tasks.CustomTaskState;
import com.intellij.tasks.Task;
import com.intellij.tasks.TaskState;
import com.intellij.tasks.TaskType;
import com.intellij.tasks.impl.LocalTaskImpl;
import com.intellij.tasks.impl.RequestFailedException;
import com.intellij.tasks.impl.TaskManagerImpl;
import com.intellij.tasks.impl.httpclient.TaskResponseUtil;
import com.intellij.tasks.youtrack.YouTrackIntellisense.CompletionItem;
import com.intellij.tasks.youtrack.YouTrackIntellisense.HighlightRange;
import com.intellij.tasks.youtrack.YouTrackIntellisense;
import com.intellij.tasks.youtrack.YouTrackRepository;
import com.intellij.tasks.youtrack.YouTrackRepositoryType;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.containers.ContainerUtil;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Calendar;
import java.util.GregorianCalendar;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TimeZone;

import static com.intellij.tasks.TaskManagerFixture.taskManagerFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

@TestApplication
public class YouTrackIntegrationTest {
  private static final TestFixture<Project> projectFixture = projectFixture();

  private final TestFixture<TaskManagerImpl> taskManagerFixture = taskManagerFixture(projectFixture);

  private static final String APPLICATION_PASSWORD = System.getProperty("tasks.tests.youtrack.application.password");
  private static final String SERVER_URL = "https://yt-ij-integration-tests.myjetbrains.com/youtrack";

  private static final class Issues {
    static final String ASSIGNED_OPEN_BUG = "TEST-1";
    static final String ASSIGNED_CLOSED_BUG = "TEST-2";
    static final String UNASSIGNED_OPEN_BUG = "TEST-3";
    static final String ASSIGNED_OPEN_TASK = "TEST-5";
    static final String FOR_STATE_UPDATING = "TEST-4";
    static final String FOR_TIME_TRACKING = "TEST-6";
  }

  private YouTrackRepository myRepository;

  @RegisterExtension
  static final ServerUnavailabilityHandler serverUnavailability = new ServerUnavailabilityHandler(SERVER_URL);

  @BeforeEach
  void setUp() throws Exception {
    myRepository = new YouTrackRepository(new YouTrackRepositoryType());
    myRepository.setUrl(SERVER_URL);
    myRepository.setUsername("root");
    myRepository.setPassword(APPLICATION_PASSWORD);

    Logger.getInstance(TaskResponseUtil.class).setLevel(LogLevel.DEBUG);
    Logger.getInstance("org.apache.http").setLevel(LogLevel.DEBUG);
  }

  @Test
  public void testDefaultQueryResults() throws Exception {
    Task[] results = myRepository.getIssues("", 0, 10, false);
    Task assignedOpenBug = ContainerUtil.find(results, task -> task.getId().equals(Issues.ASSIGNED_OPEN_BUG));
    assertNotNull(assignedOpenBug);

    Task assignedOpenTask = ContainerUtil.find(results, task -> task.getId().equals(Issues.ASSIGNED_OPEN_TASK));
    assertNotNull(assignedOpenTask);

    Task assignedClosed = ContainerUtil.find(results, task -> task.getId().equals(Issues.ASSIGNED_CLOSED_BUG));
    assertNull(assignedClosed);

    Task unassignedOpen = ContainerUtil.find(results, task -> task.getId().equals(Issues.UNASSIGNED_OPEN_BUG));
    assertNull(unassignedOpen);
  }

  @Test
  public void testCustomQueryResults() throws Exception {
    Task[] results = myRepository.getIssues("#Task", 0, 10, false);
    Task assignedOpenBug = ContainerUtil.find(results, task -> task.getId().equals(Issues.ASSIGNED_OPEN_BUG));
    assertNull(assignedOpenBug);

    Task assignedOpenTask = ContainerUtil.find(results, task -> task.getId().equals(Issues.ASSIGNED_OPEN_TASK));
    assertNotNull(assignedOpenTask);

    Task assignedClosed = ContainerUtil.find(results, task -> task.getId().equals(Issues.ASSIGNED_CLOSED_BUG));
    assertNull(assignedClosed);

    Task unassignedOpen = ContainerUtil.find(results, task -> task.getId().equals(Issues.UNASSIGNED_OPEN_BUG));
    assertNull(unassignedOpen);
  }

  @Test
  public void testInvalidQueryDoNotCauseRequestFailedExceptions() throws Exception {
    try {
      Task[] results = myRepository.getIssues("#Tas", 0, 10, false);
      assertThat(results).isEmpty();
    }
    catch (RequestFailedException e) {
      fail("Invalid query errors should be suppressed, but '" + e.getMessage() + "' was thrown");
    }
  }

  @Test
  public void testDirectIssueIdQuery() throws Exception {
    Task[] results = myRepository.getIssues("#" + Issues.ASSIGNED_OPEN_BUG, 0, 10, false);
    assertThat(results).hasSize(1);
    Task onlyTask = results[0];
    assertEquals(Issues.ASSIGNED_OPEN_BUG, onlyTask.getId());
  }

  @Test
  public void testFetchingSingleOpenIssue() throws Exception {
    Task task = myRepository.findTask(Issues.ASSIGNED_OPEN_BUG);
    assertEquals(Issues.ASSIGNED_OPEN_BUG, task.getId());
    assertEquals(myRepository, task.getRepository());

    assertEquals(TaskType.BUG, task.getType());
    assertEquals(TaskState.OPEN, task.getState());

    assertEquals("Assigned to root, open", task.getSummary());
    assertEquals("Description: Assigned to root, open.", task.getDescription());
    assertEquals(SERVER_URL + "/issue/" + Issues.ASSIGNED_OPEN_BUG, task.getIssueUrl());

    GregorianCalendar calendar = new GregorianCalendar(TimeZone.getTimeZone("Europe/Moscow"), Locale.ENGLISH);
    calendar.setTime(task.getCreated());
    assertEquals(2020, calendar.get(Calendar.YEAR));
    assertEquals(Calendar.OCTOBER, calendar.get(Calendar.MONTH));
    assertEquals(28, calendar.get(Calendar.DATE));
    assertEquals(13, calendar.get(Calendar.HOUR_OF_DAY));

    assertTrue(task.getCreated().compareTo(task.getUpdated()) < 0);

    assertTrue(task.isIssue());
    assertFalse(task.isClosed());
  }

  @Test
  public void testFetchingSingleClosedIssue() throws Exception {
    Task task = myRepository.findTask(Issues.ASSIGNED_CLOSED_BUG);
    assertEquals(Issues.ASSIGNED_CLOSED_BUG, task.getId());
    assertEquals(myRepository, task.getRepository());

    assertEquals(TaskType.BUG, task.getType());
    assertEquals(TaskState.RESOLVED, task.getState());

    assertEquals("Assigned to root, closed", task.getSummary());
    assertEquals("Description: Assigned to root, closed.", task.getDescription());
    assertEquals(SERVER_URL + "/issue/" + Issues.ASSIGNED_CLOSED_BUG, task.getIssueUrl());

    GregorianCalendar calendar = new GregorianCalendar(TimeZone.getTimeZone("Europe/Moscow"), Locale.ENGLISH);
    calendar.setTime(task.getCreated());
    assertEquals(2020, calendar.get(Calendar.YEAR));
    assertEquals(Calendar.OCTOBER, calendar.get(Calendar.MONTH));
    assertEquals(28, calendar.get(Calendar.DATE));
    assertEquals(13, calendar.get(Calendar.HOUR_OF_DAY));

    assertTrue(task.getCreated().compareTo(task.getUpdated()) < 0);

    assertEquals(TaskType.BUG, task.getType());
    assertTrue(task.isIssue());
    assertTrue(task.isClosed());
  }

  @Test
  public void testUpdatingIssueState() throws Exception {
    Task task = myRepository.findTask(Issues.FOR_STATE_UPDATING);
    try {
      assertEquals(TaskState.OPEN, task.getState());

      Set<CustomTaskState> states = myRepository.getAvailableTaskStates(task);
      CustomTaskState fixedState = ContainerUtil.find(states, s -> s.getPresentableName().equals("Fixed"));
      assertNotNull(fixedState);

      myRepository.setTaskState(task, fixedState);

      task = myRepository.findTask(Issues.FOR_STATE_UPDATING);
      assertEquals(TaskState.RESOLVED, task.getState());
    }
    finally {
      setIssueStateViaRestApi(Issues.FOR_STATE_UPDATING, "Open");
    }
  }

  @Test
  public void testUpdatingTimeSpent() throws Exception {
    Task task = myRepository.findTask(Issues.FOR_TIME_TRACKING);
    assertNotNull(task);

    LocalTaskImpl localTask = new LocalTaskImpl(task);
    myRepository.updateTimeSpent(localTask, "0h 10m", "From unit tests");
  }

  @Test
  public void testWrappingErrors() throws Exception {
    Task task = myRepository.findTask(Issues.FOR_STATE_UPDATING);
    try {
      assertEquals(TaskState.OPEN, task.getState());

      Set<CustomTaskState> states = myRepository.getAvailableTaskStates(task);
      CustomTaskState fixedState = ContainerUtil.find(states, s -> s.getPresentableName().equals("Duplicate"));
      assertNotNull(fixedState);

      myRepository.setTaskState(task, fixedState);
      fail("Setting 'Duplicate' state without an issue ID should fail");
    }
    catch (RequestFailedException e) {
      assertEquals(e.getMessage(), "duplicates is required, details: Add link to duplicate issue.");
    }
  }

  @Test
  public void testPagination() throws Exception {
    myRepository.setDefaultSearch("project: PGN sort by: created asc");

    Task[] firstPage = myRepository.getIssues(null, 0, 5, false);
    assertThat(firstPage).hasSize(5);
    assertThat(ContainerUtil.map(firstPage, Task::getId)).containsSubsequence("PGN-1", "PGN-2", "PGN-3", "PGN-4", "PGN-5");

    Task[] secondPage = myRepository.getIssues(null, 5, 5, false);
    assertThat(secondPage).hasSize(5);
    assertThat(ContainerUtil.map(secondPage, Task::getId)).containsSubsequence("PGN-6", "PGN-7", "PGN-8", "PGN-9", "PGN-10");

    Task[] thirdPage = myRepository.getIssues(null, 10, 5, false);
    assertThat(thirdPage).hasSize(2);
    assertThat(ContainerUtil.map(thirdPage, Task::getId)).containsSubsequence("PGN-11", "PGN-12");
  }

  @Test
  public void testSearchQueryHighlighting() throws Exception {
    YouTrackIntellisense intellisense = new YouTrackIntellisense(myRepository);
    List<HighlightRange> ranges = intellisense.fetchHighlighting("for: me #Unresolved", 5);
    assertThat(ranges).hasSize(3);

    assertEquals(TextRange.create(0, 3), ranges.get(0).getTextRange());
    assertEquals("field-name", ranges.get(0).getStyleClass());
    assertEquals(DefaultLanguageHighlighterColors.KEYWORD.getDefaultAttributes(), ranges.get(0).getTextAttributes());

    assertEquals(TextRange.create(5, 7), ranges.get(1).getTextRange());
    assertEquals("field-value", ranges.get(1).getStyleClass());
    assertEquals(DefaultLanguageHighlighterColors.CONSTANT.getDefaultAttributes(), ranges.get(1).getTextAttributes());

    assertEquals(TextRange.create(9, 19), ranges.get(2).getTextRange());
    assertEquals("field-value", ranges.get(2).getStyleClass());
    assertEquals(DefaultLanguageHighlighterColors.CONSTANT.getDefaultAttributes(), ranges.get(2).getTextAttributes());
  }

  @Test
  public void testSearchQueryCompletion() throws Exception {
    YouTrackIntellisense intellisense = new YouTrackIntellisense(myRepository);
    List<CompletionItem> completionItems = intellisense.fetchCompletion("type: ", 6);
    List<String> variants = ContainerUtil.map(completionItems, item -> item.getOption());
    assertThat(variants).contains("Bug", "Task", "Feature");
    CompletionItem bugState = ContainerUtil.find(completionItems, item -> item.getOption().equals("Bug"));
    assertTrue(bugState.getDescription().contains("Type in"));
  }

  @SuppressWarnings("SameParameterValue")
  private static void setIssueStateViaRestApi(@NotNull String issueId, @NotNull String stateName) throws Exception {
    // Don't use Authenticator.getPasswordAuthentication() because it doesn't allow to send credentials
    // preemptively without incoming "WWW-Authenticate" header (YouTrack doesn't send that).
    String encodedCredentials = Base64.getEncoder().encodeToString(("root:" + APPLICATION_PASSWORD).getBytes(StandardCharsets.UTF_8));
    HttpRequest request = HttpRequest.newBuilder(URI.create(SERVER_URL + "/api/commands"))
      .header("Content-Type", "application/json")
      .header("Authorization", "Basic " + encodedCredentials)
      // language=json
      .POST(HttpRequest.BodyPublishers.ofString("{\n" +
                                                "  \"query\": \"state " + stateName + "\",\n" +
                                                "  \"issues\": [\n" +
                                                "    {\n" +
                                                "      \"idReadable\": \"" + issueId + "\"\n" +
                                                "    }\n" +
                                                "  ]\n" +
                                                "}"))
      .build();
    HttpResponse<String> response = HttpClient.newHttpClient()
      .send(request, HttpResponse.BodyHandlers.ofString());
    if (response.statusCode() != 200) {
      throw new RuntimeException("Setting " + issueId + " state to " + stateName + " failed with response:" + response.body());
    }
  }
}
