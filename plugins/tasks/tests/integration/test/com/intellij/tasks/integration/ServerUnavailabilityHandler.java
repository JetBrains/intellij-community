// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.tasks.integration;

import com.intellij.platform.testFramework.io.ExternalResourcesChecker;
import com.intellij.util.ExceptionUtil;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.extension.TestExecutionExceptionHandler;

import java.io.IOException;

/**
 * Skips a test when the test method fails because of an {@link IOException}.
 * The handler then reports the test server as unavailable with {@link ExternalResourcesChecker}.
 * It does not handle a failure in a lifecycle method.
 */
final class ServerUnavailabilityHandler implements TestExecutionExceptionHandler {
  private final String myServerName;

  ServerUnavailabilityHandler(@NotNull String serverName) {
    myServerName = serverName;
  }

  @Override
  public void handleTestExecutionException(ExtensionContext context, Throwable throwable) throws Throwable {
    if (ExceptionUtil.causedBy(throwable, IOException.class)) {
      ExternalResourcesChecker.reportUnavailability(myServerName, throwable);
    }
    throw throwable;
  }
}
