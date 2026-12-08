// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.execution.test.runner.events;

import com.intellij.openapi.externalSystem.model.task.event.ExternalSystemFinishEvent;
import com.intellij.openapi.externalSystem.model.task.event.ExternalSystemProgressEvent;
import com.intellij.openapi.externalSystem.model.task.event.TestOperationDescriptor;
import org.jetbrains.annotations.NotNull;

/**
 * @author Vladislav.Soroka
 */
public class AfterSuiteEventProcessor extends AbstractTestEventProcessor {

  public AfterSuiteEventProcessor(GradleTestTree testTree) {
    super(testTree);
  }

  @Override
  protected boolean isSuite() {
    return true;
  }

  @Override
  public void process(@NotNull ExternalSystemProgressEvent<? extends TestOperationDescriptor> testEvent) {
    var finishEvent = (ExternalSystemFinishEvent<? extends TestOperationDescriptor>)testEvent;
    var testId = testEvent.getEventId();
    var operationResult = finishEvent.getOperationResult();
    var result = TestEventResult.fromOperationResult(operationResult);

    long duration = operationResult.getEndTime() - operationResult.getStartTime();
    doProcess(testId, duration, result);
  }

  @Override
  public void process(@NotNull TestEventXmlView eventXml) throws TestEventXmlView.XmlParserException {
    final String testId = eventXml.getTestId();
    TestEventResult result = TestEventResult.fromValue(eventXml.getTestEventResultType());

    var operationResult = GradleXmlTestEventConverter.convertOperationResult(eventXml);
    long duration = operationResult.getEndTime() - operationResult.getStartTime();
    doProcess(testId, duration, result);
  }

  private void doProcess(String testId, long duration, TestEventResult result) {
    var node = findNode(testId);
    if (node == null) return;

    if (node.lastResult == TestEventResult.FAILURE) {
      result = TestEventResult.FAILURE;
    }
    node.lastResult = result;
    // A suite without tests did not start.
    if (!node.wasStarted) return;
    if (result != TestEventResult.UNKNOWN_RESULT) {
      node.isInProgress = false;
    }
    getListener().suiteFinished(node, result, duration);
  }
}
