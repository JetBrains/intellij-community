// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.execution.test.runner;

import com.intellij.execution.process.ProcessOutputTypes;
import com.intellij.execution.testframework.sm.runner.SMTestProxy;
import com.intellij.execution.testframework.sm.runner.events.TestOutputEvent;
import com.intellij.openapi.externalSystem.model.task.event.TestAssertionFailure;
import com.intellij.openapi.externalSystem.model.task.event.TestFailure;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.plugins.gradle.execution.test.runner.events.GradleTestListener;
import org.jetbrains.plugins.gradle.execution.test.runner.events.GradleTestNode;
import org.jetbrains.plugins.gradle.execution.test.runner.events.TestEventResult;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Shows the suites and the tests of a Gradle run in a console. It keeps one test proxy per node, and tells each change of
 * a proxy to the results form of the console and to the test listeners of the project.
 */
final class GradleConsoleTestListener implements GradleTestListener {
  private final @NotNull GradleTestsExecutionConsole myConsole;
  private final @NotNull Map<GradleTestNode, GradleSMTestProxy> myProxies = new HashMap<>();

  GradleConsoleTestListener(@NotNull GradleTestsExecutionConsole console) {
    myConsole = console;
  }

  @Override
  public void suiteStarted(@NotNull GradleTestNode suite) {
    var proxy = started(suite);
    myConsole.getResultsViewer().onSuiteStarted(proxy);
    myConsole.getEventPublisher().onSuiteStarted(proxy);
  }

  @Override
  public void testStarted(@NotNull GradleTestNode test) {
    var proxy = started(test);
    myConsole.getResultsViewer().onTestStarted(proxy);
    myConsole.getEventPublisher().onTestStarted(proxy);
  }

  @Override
  public void testFailed(@NotNull GradleTestNode test, @NotNull List<TestFailure> failures) {
    var proxy = proxyOf(test);
    for (var failure : failures) {
      if (failure instanceof TestAssertionFailure assertionFailure) {
        proxy.setTestComparisonFailed(
          assertionFailure.getMessage(),
          assertionFailure.getStackTrace(),
          assertionFailure.getActualText(),
          assertionFailure.getExpectedText(),
          assertionFailure.getActualFile(),
          assertionFailure.getExpectedFile(),
          true
        );
      }
      else {
        proxy.setTestFailed(failure.getMessage(), failure.getStackTrace(), failure.isTestError());
      }
    }
    myConsole.getResultsViewer().onTestFailed(proxy);
    myConsole.getEventPublisher().onTestFailed(proxy);
  }

  @Override
  public void testIgnored(@NotNull GradleTestNode test) {
    var proxy = proxyOf(test);
    proxy.setTestIgnored(null, null);
    myConsole.getResultsViewer().onTestIgnored(proxy);
    myConsole.getEventPublisher().onTestIgnored(proxy);
  }

  @Override
  public void testFinished(@NotNull GradleTestNode test, long duration) {
    var proxy = proxyOf(test);
    proxy.setDuration(duration);
    // This changes only a test that did not fail and that Gradle did not ignore.
    proxy.setFinished();
    myConsole.getResultsViewer().onTestFinished(proxy);
    myConsole.getEventPublisher().onTestFinished(proxy);
  }

  @Override
  public void suiteFinished(@NotNull GradleTestNode suite, @NotNull TestEventResult result, long duration) {
    var proxy = proxyOf(suite);
    if (duration > 0) {
      proxy.setDuration(duration);
    }
    switch (result) {
      case SUCCESS -> proxy.setFinished();
      case FAILURE -> proxy.setTestFailed("", null, false);
      case SKIPPED -> proxy.setTestIgnored(null, null);
      case UNKNOWN_RESULT -> {
      }
    }
    myConsole.getResultsViewer().onSuiteFinished(proxy);
    myConsole.getEventPublisher().onSuiteFinished(proxy);
  }

  @Override
  public void testOutput(@Nullable GradleTestNode node, @NotNull String text, boolean isStdOut) {
    SMTestProxy proxy = node == null ? myConsole.getResultsViewer().getTestsRootNode() : proxyOf(node);
    proxy.addOutput(text, isStdOut ? ProcessOutputTypes.STDOUT : ProcessOutputTypes.STDERR);
    myConsole.getEventPublisher().onTestOutput(proxy, new TestOutputEvent(proxy.getName(), text, isStdOut));
  }

  void clear() {
    myProxies.clear();
  }

  /**
   * Puts the proxy of the node in the tree, when it is not there, and starts it.
   */
  private @NotNull GradleSMTestProxy started(@NotNull GradleTestNode node) {
    var proxy = proxyOf(node);
    if (proxy.getParent() == null) {
      var parent = node.getParent();
      SMTestProxy parentProxy = parent == null ? myConsole.getResultsViewer().getTestsRootNode() : proxyOf(parent);
      parentProxy.addChild(proxy);
    }
    proxy.setStarted();
    return proxy;
  }

  /**
   * The proxy of the node. A suite that prints before its first test has a proxy that is not in the tree yet.
   */
  private @NotNull GradleSMTestProxy proxyOf(@NotNull GradleTestNode node) {
    return myProxies.computeIfAbsent(node, key -> {
      var proxy = new GradleSMTestProxy(key.getName(), key.isSuite(), key.getLocationUrl());
      proxy.setLocator(myConsole.getUrlProvider());
      return proxy;
    });
  }
}
