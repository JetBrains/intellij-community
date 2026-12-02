// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.env.python;

import com.intellij.python.community.helpersLocator.PythonHelpersLocator;
import com.intellij.python.junit5Tests.framework.env.RequiresPyEnvConfiguration;
import com.intellij.python.junit5Tests.framework.env.RunOnEnvironments;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.env.PyProcessWithConsoleTestTask;
import com.jetbrains.env.PyTaskRunner;
import com.jetbrains.env.ut.PyUnitTestProcessRunner;
import com.jetbrains.python.tools.sdkTools.SdkCreationType;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import static com.intellij.python.test.env.common.PredefinedPyEnvironments.VANILLA_2_7;
import static com.intellij.python.test.env.common.PredefinedPyEnvironments.VENV_3_10;
import static com.intellij.python.test.env.common.PredefinedPyEnvironments.VENV_3_11;
import static com.intellij.python.test.env.common.PredefinedPyEnvironments.VENV_3_12_DJANGO;
import static com.intellij.python.test.env.common.PredefinedPyEnvironments.VENV_3_13;
import static com.intellij.python.test.env.common.PredefinedPyEnvironments.VENV_3_14;
import static com.intellij.python.test.env.common.PredefinedPyEnvironments.VENV_3_8_FULL;
import static com.intellij.python.test.env.common.PredefinedPyEnvironments.VENV_3_9;
import static com.jetbrains.env.PyTaskRunnerFixtureKt.pyTaskRunnerFixture;

@RequiresPyEnvConfiguration
@RunOnEnvironments(envs = {VANILLA_2_7, VENV_3_8_FULL, VENV_3_9, VENV_3_10, VENV_3_11, VENV_3_12_DJANGO, VENV_3_13, VENV_3_14})
public class PythonGeneratorTest {
  private final TestFixture<PyTaskRunner> runner = pyTaskRunnerFixture();

  @Test
  public void testGenerator() {
    runner.get().run(new PyProcessWithConsoleTestTask<PyUnitTestProcessRunner>("/helpers", SdkCreationType.EMPTY_SDK) {
      @NotNull
      @Override
      protected PyUnitTestProcessRunner createProcessRunner() {
        return new PyUnitTestProcessRunner("test_generator.py", 0);
      }

      @Override
      protected void checkTestResults(@NotNull final PyUnitTestProcessRunner runner,
                                      @NotNull final String stdout,
                                      @NotNull final String stderr,
                                      @NotNull final String all, int exitCode) {
        runner.assertAllTestsPassed();
      }

      @NotNull
      @Override
      protected String getTestDataPath() {
        return PythonHelpersLocator.getPythonCommunityPath().toString();
      }
    });
  }
}
