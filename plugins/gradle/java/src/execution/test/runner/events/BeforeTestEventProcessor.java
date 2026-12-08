// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.execution.test.runner.events;

import com.intellij.openapi.externalSystem.model.task.event.ExternalSystemProgressEvent;
import com.intellij.openapi.externalSystem.model.task.event.TestOperationDescriptor;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * @author Vladislav.Soroka
 */
public class BeforeTestEventProcessor extends AbstractBeforeTestEventProcessor {

  public BeforeTestEventProcessor(GradleTestTree testTree) {
    super(testTree);
  }

  @Override
  public void process(final @NotNull TestEventXmlView eventXml) throws TestEventXmlView.XmlParserException {
    var testId = eventXml.getTestId();
    var parentTestId = eventXml.getTestParentId();
    var suiteName = eventXml.getTestClassName();
    var fqClassName = eventXml.getTestClassName();
    var methodName = eventXml.getTestName();
    var displayName = eventXml.getTestDisplayName();

    doProcess(testId, parentTestId, suiteName, fqClassName, methodName, displayName);
  }

  @Override
  public void process(@NotNull ExternalSystemProgressEvent<? extends TestOperationDescriptor> testEvent) {
    super.process(testEvent);
  }

  @Override
  protected void doProcess(
    @NotNull String testId,
    @Nullable String parentTestId,
    @NotNull String suiteName,
    @NotNull String fqClassName,
    @Nullable String methodName,
    @NotNull String displayName
  ) {
    var node = createNode(parentTestId, suiteName, fqClassName, methodName, displayName);
    registerNode(testId, node);
    // BeforeTestSuiteProcessor doesn't initialize suites (start and register in tree),
    // because Gradle generates empty events for suites with filtered tests.
    // But we can identify it only when we won't get any test events.
    // So we register and start test suites in tree only here.
    startIfNeeded(node);
  }

  /**
   * Starts the suites of {@code node} that are not in progress, from the top, and then {@code node}.
   */
  private void startIfNeeded(@NotNull GradleTestNode node) {
    var parent = node.getParent();
    if (parent != null) {
      startIfNeeded(parent);
    }
    if (node.isInProgress) {
      return;
    }
    node.wasStarted = true;
    node.isInProgress = true;
    if (node.isSuite()) {
      getListener().suiteStarted(node);
    }
    else {
      getListener().testStarted(node);
    }
  }
}
