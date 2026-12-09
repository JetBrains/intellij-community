/*
 * Copyright 2000-2013 JetBrains s.r.o.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.intellij.tasks.integration;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Couple;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.platform.testFramework.io.ExternalResourcesChecker;
import com.intellij.tasks.CustomTaskState;
import com.intellij.tasks.Task;
import com.intellij.tasks.TaskBundle;
import com.intellij.tasks.TaskState;
import com.intellij.tasks.config.TaskSettings;
import com.intellij.tasks.impl.LocalTaskImpl;
import com.intellij.tasks.impl.TaskManagerImpl;
import com.intellij.tasks.impl.TaskUtil;
import com.intellij.tasks.jira.JiraRepository;
import com.intellij.tasks.jira.JiraRepositoryType;
import com.intellij.tasks.jira.JiraVersion;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.apache.commons.httpclient.HttpClient;
import org.apache.commons.httpclient.methods.GetMethod;
import org.apache.commons.httpclient.methods.PostMethod;
import org.apache.commons.httpclient.methods.StringRequestEntity;
import org.apache.xmlrpc.CommonsXmlRpcTransport;
import org.apache.xmlrpc.XmlRpcClient;
import org.apache.xmlrpc.XmlRpcRequest;
import org.intellij.lang.annotations.Language;
import org.jetbrains.annotations.NonNls;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.URL;
import java.util.Arrays;
import java.util.Date;
import java.util.Hashtable;
import java.util.Map;
import java.util.Vector;

import static com.intellij.tasks.TaskManagerFixture.SHORT_TIMESTAMP_FORMAT;
import static com.intellij.tasks.TaskManagerFixture.generateWorkItemDuration;
import static com.intellij.tasks.TaskManagerFixture.taskManagerFixture;
import static com.intellij.tasks.jira.JiraRemoteApi.ApiType.REST_2_0;
import static com.intellij.tasks.jira.JiraRemoteApi.ApiType.REST_2_0_ALPHA;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.fail;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * @author Dmitry Avdeev
 */
@TestApplication
public class JiraIntegrationTest {
  private static final TestFixture<Project> projectFixture = projectFixture();

  private final TestFixture<TaskManagerImpl> taskManagerFixture = taskManagerFixture(projectFixture);

  /**
   * JIRA 4.4.5, REST API 2.0.alpha1
   */
  @NonNls private static final String JIRA_4_TEST_SERVER_URL = "http://idea-qa-task-2.labs.intellij.net:8014";

  /**
   * JIRA 5.0.6, REST API 2.0
   */
  @NonNls private static final String JIRA_5_TEST_SERVER_URL = "http://trackers-tests.labs.intellij.net:8015";

  private static final Logger LOG = Logger.getInstance(JiraIntegrationTest.class);

  private JiraRepository myRepository;

  @Test
  public void testGerman() throws Exception {
    assumeServerAccessible(JIRA_5_TEST_SERVER_URL);

    myRepository.setUsername("german");
    myRepository.setPassword("german");
    final Task[] issues = myRepository.getIssues(null, 50, 0);
    assertEquals(3, issues.length);
    assertEquals(TaskState.OPEN, issues[0].getState());
    assertFalse(issues[0].isClosed());
  }

  @Test
  public void testLogin() {
    assumeServerAccessible(JIRA_5_TEST_SERVER_URL);

    myRepository.setUsername("german");
    myRepository.setUsername("wrong password");
    //noinspection ConstantConditions
    final Exception exception = myRepository.createCancellableConnection().call();
    assertNotNull(exception);
    assertEquals(TaskBundle.message("failure.login"), exception.getMessage());
  }

  @Test
  public void testVersionDiscovery() throws Exception {
    assumeServerAccessible(JIRA_5_TEST_SERVER_URL);
    assumeServerAccessible(JIRA_4_TEST_SERVER_URL);

    myRepository.setUrl(JIRA_5_TEST_SERVER_URL);
    assertEquals(REST_2_0, myRepository.discoverApiVersion().getType());
    myRepository.setUrl(JIRA_4_TEST_SERVER_URL);
    assertEquals(REST_2_0_ALPHA, myRepository.discoverApiVersion().getType());
  }

  @Test
  public void testJqlQuery() throws Exception {
    assumeServerAccessible(JIRA_5_TEST_SERVER_URL);

    myRepository.setSearchQuery("assignee = currentUser() AND (summary ~ 'foo' or resolution = Fixed)");
    assertEquals(2, myRepository.getIssues("", 50, 0).length);

    // test that user part of query is prepended to existing one
    myRepository.setSearchQuery("assignee = currentUser() order by updated");
    assertEquals(1, myRepository.getIssues("foo", 50, 0).length);
  }

  /**
   * Should return null, not throw exceptions by contact.
   */
  @Test
  public void testIssueNotExists() throws Exception {
    assumeServerAccessible(JIRA_5_TEST_SERVER_URL);

    assertNull(myRepository.findTask("FOO-42"));
  }

  /**
   * If query string looks like task ID, separate request will be made to download issue.
   */
  @Test
  public void testFindSingleIssue() throws Exception {
    assumeServerAccessible(JIRA_5_TEST_SERVER_URL);

    final Task[] found = myRepository.getIssues("UT-6", 0, 1, true);
    assertEquals(1, found.length);
    assertEquals("Summary contains 'bar'", found[0].getSummary());
  }

  /**
   * Holds only for JIRA > 5.x.x
   */
  @Test
  public void testExtractedErrorMessage() {
    assumeServerAccessible(JIRA_5_TEST_SERVER_URL);

    myRepository.setSearchQuery("foo < bar");
    try {
      myRepository.getIssues("", 50, 0);
      fail();
    }
    catch (Exception e) {
      assertEquals("Request failed. Reason: \"Field 'foo' does not exist or you do not have permission to view it.\"", e.getMessage());
    }
  }

  // Our test servers poorly handles frequent state updates of single dedicated issue. As a workaround
  // we create new issue for every test run (via XML-RPC API in JIRA 4.x and REST API in JIRA 5+)

  @Test
  public void testSetTaskStateInJira5() throws Exception {
    assumeServerAccessible(JIRA_5_TEST_SERVER_URL);

    myRepository.setUrl(JIRA_5_TEST_SERVER_URL);
    final String id = createIssueViaRestApi("BTSU", "Test issue for state updates (" + SHORT_TIMESTAMP_FORMAT.format(new Date()) + ")");
    changeTaskStateAndCheck(id);
  }

  // We can use XML-RPC in JIRA 5+ too, but nonetheless it's useful to have REST-based implementation as well
  private String createIssueViaRestApi(@NotNull String project, @NotNull String summary) throws Exception {
    final HttpClient client = myRepository.getHttpClient();
    final PostMethod method = new PostMethod(myRepository.getUrl() + "/rest/api/latest/issue");
    try {
      // For simplicity assume that project, summary and username don't contain illegal characters
      @Language("JSON")
      final String json = "{\"fields\": {\n" +
                          "  \"project\": {\n" +
                          "    \"key\": \"" + project + "\"\n" +
                          "  },\n" +
                          "  \"issuetype\": {\n" +
                          "    \"name\": \"Bug\"\n" +
                          "  },\n" +
                          "  \"assignee\": {\n" +
                          "    \"name\": \"" + myRepository.getUsername() + "\"\n" +
                          "  },\n" +
                          "  \"summary\": \"" + summary + "\"\n" +
                          "}}";
      method.setRequestEntity(new StringRequestEntity(json, "application/json", "utf-8"));
      client.executeMethod(method);
      return new Gson().fromJson(method.getResponseBodyAsString(), JsonObject.class).get("id").getAsString();
    }
    finally {
      method.releaseConnection();
    }
  }

  @Test
  public void testSetTaskStateInJira4() throws Exception {
    assumeServerAccessible(JIRA_4_TEST_SERVER_URL);

    myRepository.setUrl(JIRA_4_TEST_SERVER_URL);
    final String id = createIssueViaXmlRpc("BTSU", "Test issue for state updates (" + SHORT_TIMESTAMP_FORMAT.format(new Date()) + ")");
    changeTaskStateAndCheck(id);
  }

  @SuppressWarnings("UseOfObsoleteCollectionType")
  @NotNull
  private String createIssueViaXmlRpc(@NotNull String project, @NotNull String summary) throws Exception {
    final URL url = new URL(myRepository.getUrl() + "/rpc/xmlrpc");
    final XmlRpcClient xmlRpcClient = new XmlRpcClient(url);
    final Map<String, Object> issue = new Hashtable<>();
    issue.put("summary", summary);
    issue.put("project", project);
    issue.put("assignee", myRepository.getUsername());
    issue.put("type", 1); // Bug
    issue.put("state", 1); // Open

    final Vector<Object> params = new Vector<>(Arrays.asList("", issue)); // empty token because of HTTP basic auth
    final Hashtable result = (Hashtable)xmlRpcClient.execute(new XmlRpcRequest("jira1.createIssue", params),
                                                             new CommonsXmlRpcTransport(url, myRepository.getHttpClient()));
    return (String)result.get("key");
  }

  private void changeTaskStateAndCheck(@NotNull String issueKey) throws Exception {
    final Task original = myRepository.findTask(issueKey);
    assertNotNull(original);
    myRepository.setTaskState(original, new CustomTaskState("4", "In Progress"));
    final Task updated = myRepository.findTask(issueKey);
    assertNotNull(updated);
    assertEquals(TaskState.IN_PROGRESS, updated.getState());
  }

  @Test
  public void testSetTimeSpend() throws Exception {
    assumeServerAccessible(JIRA_5_TEST_SERVER_URL);

    // only REST API 2.0 supports this feature
    myRepository.setUrl(JIRA_5_TEST_SERVER_URL);
    final String issueId = createIssueViaRestApi("BTTTU", "Test issue for time tracking updates (" + SHORT_TIMESTAMP_FORMAT.format(new Date()) + ")");
    final Task task = myRepository.findTask(issueId);
    assertNotNull(task, "Test task not found");

    // timestamp as comment
    final String comment = "Timestamp: " + TaskUtil.formatDate(new Date());
    final Couple<Integer> duration = generateWorkItemDuration();

    final int hours = duration.getFirst(), minutes = duration.getSecond();
    myRepository.updateTimeSpent(new LocalTaskImpl(task), String.format("%dh %dm", hours, minutes), comment);

    final GetMethod request = new GetMethod(myRepository.getRestUrl("issue", task.getId(), "worklog"));
    final String response = myRepository.executeMethod(request);
    final JsonObject object = new Gson().fromJson(response, JsonObject.class);
    final JsonArray worklogs = object.get("worklogs").getAsJsonArray();
    final JsonObject last = worklogs.get(worklogs.size() - 1).getAsJsonObject();

    assertEquals(comment, last.get("comment").getAsString());
    // don't depend on concrete response format: zero hours stripping, zero padding and so on
    assertEquals((hours * 60 + minutes) * 60, last.get("timeSpentSeconds").getAsInt());
  }

  @Test
  public void testParseVersionNumbers() {
    assertEquals("6.1.9", new JiraVersion("6.1-OD-09-WN").toString());
    assertEquals("5.0.6", new JiraVersion("5.0.6").toString());
    assertEquals("4.4.5", new JiraVersion("4.4.5").toString());
  }

  @BeforeEach
  void setUp() throws Exception {
    TaskSettings.getInstance().CONNECTION_TIMEOUT = 20000;
    myRepository = new JiraRepository(new JiraRepositoryType());
    myRepository.setUrl(JIRA_5_TEST_SERVER_URL);
    myRepository.setUsername("buildtest");
    myRepository.setPassword("buildtest");
  }

  private void assumeServerAccessible(@NotNull String baseUrl) {
    GetMethod method = new GetMethod(baseUrl + "/rest/api/latest/serverInfo");
    boolean accessible = false;
    try {
      accessible = myRepository.getHttpClient().executeMethod(method) == 200;
      assumeTrue(accessible, "Server '" + myRepository.getUrl() + "' is inaccessible");
    }
    catch (IOException e) {
      ExternalResourcesChecker.reportUnavailability(baseUrl, e);
    }
    finally {
      if (!accessible) {
        try {
          LOG.warn(
            "Response from " + method.getURI() + ":\n" +
            method.getStatusCode() + " " + method.getStatusText() + "\n" +
            StringUtil.join(Arrays.asList(method.getResponseHeaders()), "") + "\n" +
            method.getResponseBodyAsString()
          );
        }
        catch (Exception e) {
          LOG.warn("Failed to log response", e);
        }
      }
    }
  }
}
