/*
 * Copyright 2000-2014 JetBrains s.r.o.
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
package org.jetbrains.plugins.gradle.execution.test.runner.events;

import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.externalSystem.model.task.event.ExternalSystemFinishEvent;
import com.intellij.openapi.externalSystem.model.task.event.ExternalSystemProgressEvent;
import com.intellij.openapi.externalSystem.model.task.event.Failure;
import com.intellij.openapi.externalSystem.model.task.event.FailureResult;
import com.intellij.openapi.externalSystem.model.task.event.SkippedResult;
import com.intellij.openapi.externalSystem.model.task.event.SuccessResult;
import com.intellij.openapi.externalSystem.model.task.event.TestFailure;
import com.intellij.openapi.externalSystem.model.task.event.TestOperationDescriptor;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;

public class AfterTestEventProcessor extends AbstractTestEventProcessor {

  private static final Logger LOG = Logger.getInstance("com.intellij.openapi.externalSystem.event-processing");

  public AfterTestEventProcessor(GradleTestTree testTree) {
    super(testTree);
  }

  @Override
  public void process(@NotNull ExternalSystemProgressEvent<? extends TestOperationDescriptor> testEvent) {
    var event = (ExternalSystemFinishEvent<? extends TestOperationDescriptor>)testEvent;
    process(event);
  }

  @Override
  public void process(@NotNull TestEventXmlView eventXml) throws TestEventXmlView.XmlParserException, NumberFormatException {
    var testId = eventXml.getTestId();
    var testParentId = eventXml.getTestParentId();
    var eventTime = Long.parseLong(eventXml.getEventTestResultEndTime());
    var testDescriptor = GradleXmlTestEventConverter.convertTestDescriptor(eventTime, eventXml);
    var testResult = GradleXmlTestEventConverter.convertOperationResult(eventXml);
    var event = new ExternalSystemFinishEvent<>(testId, testParentId, testDescriptor, testResult);
    process(event);
  }

  private void process(@NotNull ExternalSystemFinishEvent<? extends TestOperationDescriptor> event) {
    var testId = event.getEventId();
    var testResult = event.getOperationResult();
    var startTime = testResult.getStartTime();
    var endTime = testResult.getEndTime();

    var node = findNode(testId);
    if (node == null) {
      LOG.error("Cannot find test proxy for: " + testId);
      return;
    }

    if (testResult instanceof SkippedResult) {
      getListener().testIgnored(node);
    }
    else if (testResult instanceof FailureResult failureResult) {
      var failures = new ArrayList<TestFailure>();
      for (var failure : failureResult.getFailures()) {
        collectFailures(failures, failure);
      }
      getListener().testFailed(node, failures);
    }
    else if (!(testResult instanceof SuccessResult)) {
      LOG.warn("Undefined test result: " + testResult.getClass().getName());
    }
    getListener().testFinished(node, endTime - startTime);
  }

  private static void collectFailures(@NotNull List<TestFailure> result, @NotNull Failure failure) {
    if (failure instanceof TestFailure testFailure) {
      result.add(GradleAssertionTestEventConverter.convertTestFailure(testFailure));
    }
    else {
      LOG.warn("Undefined test failure type: " + failure.getClass().getName());
      var description = failure.getDescription();
      result.add(new TestFailure(null, failure.getMessage(), description, description, failure.getCauses(), true));
    }
    for (var cause : failure.getCauses()) {
      collectFailures(result, cause);
    }
  }
}
