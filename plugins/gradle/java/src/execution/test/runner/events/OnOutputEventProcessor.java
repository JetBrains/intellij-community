// Copyright 2000-2018 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package org.jetbrains.plugins.gradle.execution.test.runner.events;

import com.intellij.openapi.externalSystem.model.task.event.ExternalSystemMessageEvent;
import com.intellij.openapi.externalSystem.model.task.event.ExternalSystemProgressEvent;
import com.intellij.openapi.externalSystem.model.task.event.TestOperationDescriptor;
import com.intellij.openapi.util.text.StringUtil;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * @author Vladislav.Soroka
 */
public class OnOutputEventProcessor extends AbstractTestEventProcessor {

  public OnOutputEventProcessor(GradleTestTree testTree) {
    super(testTree);
  }

  @Override
  public void process(@NotNull TestEventXmlView eventXml) throws TestEventXmlView.XmlParserException {
    var testId = eventXml.getTestId();
    var output = GradleXmlTestEventConverter.decode(eventXml.getTestEventTest());
    var isStdOut = "StdOut".equals(eventXml.getTestEventTestDescription());

    doProcess(testId, output, isStdOut);
  }

  @Override
  public void process(@NotNull ExternalSystemProgressEvent<? extends TestOperationDescriptor> testEvent) {
    var messageEvent = (ExternalSystemMessageEvent<? extends TestOperationDescriptor>)testEvent;
    var parentTestId = messageEvent.getParentEventId();
    var isStdOut = messageEvent.isStdOut();
    var message = StringUtil.notNullize(messageEvent.getMessage());

    doProcess(parentTestId, message, isStdOut);
  }

  private void doProcess(@Nullable String parentTestId, @NotNull String message, boolean isStdOut) {
    getListener().testOutput(findNode(parentTestId), message, isStdOut);
  }
}
