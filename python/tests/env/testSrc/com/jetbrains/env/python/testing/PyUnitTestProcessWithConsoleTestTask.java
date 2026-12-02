// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.env.python.testing;

import com.intellij.execution.testframework.sm.runner.GeneralIdBasedToSMTRunnerEventsConvertor;
import com.jetbrains.env.ut.PyUnitTestProcessRunner;
import org.jetbrains.annotations.NotNull;

import java.util.Collection;
import java.util.List;

/**
 * Runs a unittest script with {@link PyUnitTestProcessRunner} and enables the debug log of the test events converter.
 */
abstract class PyUnitTestProcessWithConsoleTestTask extends PyUnitTestLikeProcessWithConsoleTestTask<PyUnitTestProcessRunner> {
  PyUnitTestProcessWithConsoleTestTask(@NotNull String relativePathToTestData,
                                       @NotNull String scriptName) {
    super(relativePathToTestData, scriptName, PyUnitTestProcessWithConsoleTestTask::createTestRunner);
  }

  PyUnitTestProcessWithConsoleTestTask(@NotNull String relativePathToTestData,
                                       @NotNull String scriptName,
                                       int rerunFailedTests) {
    super(relativePathToTestData, scriptName, PyUnitTestProcessWithConsoleTestTask::createTestRunner, false, rerunFailedTests);
  }

  PyUnitTestProcessWithConsoleTestTask(@NotNull String relativePathToTestData,
                                       @NotNull String scriptName,
                                       boolean isToFullPath,
                                       int rerunFailedTests) {
    super(relativePathToTestData, scriptName, PyUnitTestProcessWithConsoleTestTask::createTestRunner, isToFullPath, rerunFailedTests);
  }

  PyUnitTestProcessWithConsoleTestTask(@NotNull String relativePathToTestData,
                                       @NotNull String scriptName,
                                       boolean isToFullPath) {
    super(relativePathToTestData, scriptName, PyUnitTestProcessWithConsoleTestTask::createTestRunner, isToFullPath);
  }

  static @NotNull PyUnitTestProcessRunner createTestRunner(@NotNull TestRunnerConfig config) {
    return new PyUnitTestProcessRunner(config.getScriptName(), config.getRerunFailedTests());
  }

  @Override
  public @NotNull Collection<Class<?>> getClassesToEnableDebug() {
    return List.of(GeneralIdBasedToSMTRunnerEventsConvertor.class);
  }
}
