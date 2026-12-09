// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.execution.test.runner.events;

import com.intellij.execution.testframework.JavaTestLocator;
import com.intellij.execution.testframework.sm.ServiceMessageBuilder;
import com.intellij.openapi.externalSystem.model.task.event.TestAssertionFailure;
import com.intellij.openapi.externalSystem.model.task.event.TestFailure;
import com.intellij.openapi.util.NlsSafe;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.util.io.URLUtil;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Prints the suites and the tests of a Gradle run as {@code ##teamcity} service messages.
 * <p>
 * The messages are id-based. Each message has the {@code nodeId} of its node, and a start message has the {@code parentNodeId}
 * of the parent, or {@code 0} at the top level. The suite of a method, such as a parameterized test, has the location of the
 * method. A failed test gets one {@code testFailed} message per failure.
 */
@ApiStatus.Internal
public final class GradleServiceMessageTestListener implements GradleTestListener {
  private static final String TOP_LEVEL_PARENT_ID = "0";
  private static final String ROOT_NAME = "[root]";
  private static final String SUITE_LOCATION_PREFIX = JavaTestLocator.SUITE_PROTOCOL + URLUtil.SCHEME_SEPARATOR;

  private final @NotNull Consumer<? super String> myOutput;
  private final @NotNull Map<GradleTestNode, String> myNodeIds = new HashMap<>();
  private final @NotNull Set<GradleTestNode> myOpenSuites = new HashSet<>();

  /**
   * @param output gets one service message per call, without a line end.
   */
  public GradleServiceMessageTestListener(@NotNull Consumer<? super String> output) {
    myOutput = output;
  }

  @Override
  public void suiteStarted(@NotNull GradleTestNode suite) {
    started(suite);
  }

  @Override
  public void testStarted(@NotNull GradleTestNode test) {
    started(test);
  }

  @Override
  public void testFailed(@NotNull GradleTestNode test, @NotNull List<TestFailure> failures) {
    var nodeId = started(test);
    for (var failure : failures) {
      var message = ServiceMessageBuilder.testFailed(test.getName())
        .addAttribute("nodeId", nodeId)
        .addAttribute("message", StringUtil.notNullize(failure.getMessage()))
        .addAttribute("details", StringUtil.notNullize(failure.getStackTrace()));
      if (failure.isTestError()) {
        message.addAttribute("error", "true");
      }
      if (failure instanceof TestAssertionFailure assertionFailure) {
        message.addAttribute("type", "comparisonFailure")
          .addAttribute("expected", assertionFailure.getExpectedText())
          .addAttribute("actual", assertionFailure.getActualText());
        var expectedFile = assertionFailure.getExpectedFile();
        if (expectedFile != null) {
          message.addAttribute("expectedFile", expectedFile);
        }
        var actualFile = assertionFailure.getActualFile();
        if (actualFile != null) {
          message.addAttribute("actualFile", actualFile);
        }
      }
      myOutput.accept(message.toString());
    }
  }

  @Override
  public void testIgnored(@NotNull GradleTestNode test) {
    var message = ServiceMessageBuilder.testIgnored(test.getName());
    myOutput.accept(message.addAttribute("nodeId", started(test)).addAttribute("message", "").toString());
  }

  @Override
  public void testFinished(@NotNull GradleTestNode test, long duration) {
    var message = ServiceMessageBuilder.testFinished(test.getName());
    myOutput.accept(message.addAttribute("nodeId", started(test)).addAttribute("duration", Long.toString(duration)).toString());
  }

  @Override
  public void suiteFinished(@NotNull GradleTestNode suite, @NotNull TestEventResult result, long duration) {
    if (!myOpenSuites.remove(suite)) return;
    myOutput.accept(ServiceMessageBuilder.testSuiteFinished(suite.getName()).addAttribute("nodeId", myNodeIds.get(suite)).toString());
  }

  @Override
  public void testOutput(@Nullable GradleTestNode node, @NotNull @NlsSafe String text, boolean isStdOut) {
    var name = node == null ? ROOT_NAME : node.getName();
    var message = isStdOut ? ServiceMessageBuilder.testStdOut(name) : ServiceMessageBuilder.testStdErr(name);
    if (node != null) {
      message.addAttribute("nodeId", started(node));
    }
    myOutput.accept(message.addAttribute("out", text).toString());
  }

  /**
   * Returns the id of {@code node}. A node without a start message, or a suite that finished, starts first, after its parent.
   * A suite has no start message when it prints before its first test.
   */
  private @NotNull String started(@NotNull GradleTestNode node) {
    var knownId = myNodeIds.get(node);
    if (knownId != null && (!node.isSuite() || myOpenSuites.contains(node))) return knownId;
    var parent = node.getParent();
    var parentId = parent == null ? TOP_LEVEL_PARENT_ID : started(parent);
    var id = knownId != null ? knownId : Integer.toString(myNodeIds.size() + 1);
    myNodeIds.put(node, id);
    var name = node.getName();
    var message = node.isSuite() ? ServiceMessageBuilder.testSuiteStarted(name) : ServiceMessageBuilder.testStarted(name);
    if (node.isSuite()) {
      myOpenSuites.add(node);
    }
    message.addAttribute("nodeId", id).addAttribute("parentNodeId", parentId).addAttribute("locationHint", locationOf(node));
    myOutput.accept(message.toString());
    return id;
  }

  /**
   * The location of {@code node}. The suite of a method gets the test location of the method, as a test framework runner reports it.
   */
  private static @NotNull String locationOf(@NotNull GradleTestNode node) {
    var location = node.getLocationUrl();
    if (!location.startsWith(SUITE_LOCATION_PREFIX)) return location;
    var path = location.substring(SUITE_LOCATION_PREFIX.length());
    if (path.indexOf('/') <= 0) return location;
    return JavaTestLocator.TEST_PROTOCOL + URLUtil.SCHEME_SEPARATOR + path;
  }
}
