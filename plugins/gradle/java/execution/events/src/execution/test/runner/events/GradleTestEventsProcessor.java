// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.execution.test.runner.events;

import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.externalSystem.model.task.event.ExternalSystemFinishEvent;
import com.intellij.openapi.externalSystem.model.task.event.ExternalSystemMessageEvent;
import com.intellij.openapi.externalSystem.model.task.event.ExternalSystemProgressEvent;
import com.intellij.openapi.externalSystem.model.task.event.ExternalSystemStartEvent;
import com.intellij.openapi.externalSystem.model.task.event.TestOperationDescriptor;
import com.intellij.openapi.util.text.StringUtil;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

public final class GradleTestEventsProcessor {

  private static final Logger LOG = Logger.getInstance("com.intellij.openapi.externalSystem.event-processing");

  public static void onStatusChange(
    @NotNull GradleTestTree testTree,
    @NotNull ExternalSystemProgressEvent<? extends TestOperationDescriptor> event
  ) {
    var eventProcessor = createEventProcessor(testTree, event);
    if (eventProcessor != null) {
      eventProcessor.process(event);
    }
  }

  private static @Nullable TestEventProcessor createEventProcessor(
    @NotNull GradleTestTree testTree,
    @NotNull ExternalSystemProgressEvent<? extends TestOperationDescriptor> event
  ) {
    var descriptor = event.getDescriptor();
    if (event instanceof ExternalSystemStartEvent) {
      if (StringUtil.isEmpty(descriptor.getMethodName()) || isNewParametrizedTest(descriptor)) {
        return new BeforeSuiteEventProcessor(testTree);
      }
      return new BeforeTestEventProcessor(testTree);
    }
    if (event instanceof ExternalSystemFinishEvent) {
      if (StringUtil.isEmpty(descriptor.getMethodName()) || isNewParametrizedTest(descriptor)) {
        return new AfterSuiteEventProcessor(testTree);
      }
      return new AfterTestEventProcessor(testTree);
    }
    if (event instanceof ExternalSystemMessageEvent) {
      return new OnOutputEventProcessor(testTree);
    }
    LOG.warn("Undefined progress event " + event.getClass().getSimpleName() + " " + event);
    return null;
  }

  private static boolean isNewParametrizedTest(@NotNull TestOperationDescriptor descriptor) {
    String className = descriptor.getClassName();
    String suiteName = descriptor.getSuiteName();
    String methodName = descriptor.getMethodName();
    return className != null && suiteName != null && suiteName.equals(methodName);
  }
}
