// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.env.debug.tests;

import com.intellij.python.junit5Tests.framework.env.PyEnvTestCase;
import com.intellij.python.junit5Tests.framework.env.RequiresPyEnvConfiguration;
import com.intellij.python.junit5Tests.framework.env.TestOnEnvironments;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.env.PyTaskRunner;
import com.jetbrains.env.debug.tasks.PyTestDebuggingTask;
import com.jetbrains.env.debug.tasks.PyUnitTestDebuggingTask;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.condition.DisabledIfEnvironmentVariable;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

import static com.intellij.python.test.env.common.PredefinedPyEnvironments.VANILLA_2_7;
import static com.intellij.python.test.env.common.PredefinedPyEnvironments.VENV_3_10;
import static com.intellij.python.test.env.common.PredefinedPyEnvironments.VENV_3_11;
import static com.intellij.python.test.env.common.PredefinedPyEnvironments.VENV_3_12;
import static com.intellij.python.test.env.common.PredefinedPyEnvironments.VENV_3_12_DJANGO;
import static com.intellij.python.test.env.common.PredefinedPyEnvironments.VENV_3_13;
import static com.intellij.python.test.env.common.PredefinedPyEnvironments.VENV_3_14;
import static com.intellij.python.test.env.common.PredefinedPyEnvironments.VENV_3_8_FULL;
import static com.intellij.python.test.env.common.PredefinedPyEnvironments.VENV_3_9;
import static com.jetbrains.env.PyTaskRunnerFixtureKt.pyTaskRunnerFixture;
import static org.junit.jupiter.api.Assertions.assertTrue;

@RequiresPyEnvConfiguration
// Don't run on TeamCity because of PY-45432.
@DisabledIfEnvironmentVariable(named = "TEAMCITY_VERSION", matches = ".*", disabledReason = "PY-45432")
@PyEnvTestCase
public class PythonUnitTestsDebuggingTest {
  private static final String NO_PYTEST_PYTHON_2_ENVIRONMENT =
    "No test environment has both pytest and Python 2.7, so the JUnit 4 test ran on no environment";

  private final TestFixture<PyTaskRunner> runner = pyTaskRunnerFixture();

  /**
   * Runs a test on the environments with {@code pytest}, one environment for each Python version.
   */
  @TestOnEnvironments(envs = {VENV_3_8_FULL, VENV_3_9, VENV_3_12_DJANGO})
  @Retention(RetentionPolicy.RUNTIME)
  @Target(ElementType.METHOD)
  private @interface OnPytestEnvironments {
  }

  /**
   * Runs a test on the environments with {@code pytest} and Python 3, one environment for each Python version.
   */
  @TestOnEnvironments(envs = {VENV_3_8_FULL, VENV_3_9, VENV_3_12})
  @Retention(RetentionPolicy.RUNTIME)
  @Target(ElementType.METHOD)
  private @interface OnPytestPython3Environments {
  }

  /**
   * Runs a test on all environments, one environment for each Python version.
   */
  @TestOnEnvironments(envs = {VANILLA_2_7, VENV_3_8_FULL, VENV_3_9, VENV_3_10, VENV_3_11, VENV_3_12_DJANGO, VENV_3_13, VENV_3_14})
  @Retention(RetentionPolicy.RUNTIME)
  @Target(ElementType.METHOD)
  private @interface OnAllEnvironments {
  }

  @OnPytestPython3Environments
  public void testUnitTestSubTest() {
    runner.get().run(new PyUnitTestDebuggingTask("test_case_1.py", "MyTestCase") {
      @Override
      public void testing() throws Exception {
        waitForPauseOnTestFailure("AssertionError", "1 != 0");
        resume();
        waitForPauseOnTestFailure("AssertionError", "1 != 0");
        resume();
        waitForPauseOnTestFailure("AssertionError", "1 != 0");
      }
    });
  }

  @OnAllEnvironments
  public void testUnitTestFalseIsNotTrue() {
    runner.get().run(new PyUnitTestDebuggingTask("test_case_2.py", "MyTestCase") {
      @Override
      public void testing() throws Exception {
        waitForPauseOnTestFailure("AssertionError", "False is not true");
      }
    });
  }

  @OnPytestEnvironments
  public void testPyTestFalseIsNotTrue() {
    runner.get().run(new PyTestDebuggingTask("test_case_2.py", "MyTestCase") {
      @Override
      public void testing() throws Exception {
        waitForPauseOnTestFailure("AssertionError", "False is not true");
      }
    });
  }

  @OnPytestEnvironments
  public void testPyTestTwoPlusTwoIsFive() {
    runner.get().run(new PyTestDebuggingTask("test_case_3.py") {
      @Override
      public void testing() throws Exception {
        waitForPauseOnTestFailure("AssertionError", "assert 4 == 5");
      }
    });
  }

  @OnPytestPython3Environments
  public void testExceptionInFixtureDecoratorPython3() {
    runner.get().run(new PyTestDebuggingTask("test_case_4.py") {
      @Override
      public void testing() throws Exception {
        waitForPauseOnTestFailure("ZeroDivisionError", "division by zero");
      }
    });
  }

  @TestOnEnvironments(envs = VANILLA_2_7)
  @Disabled(NO_PYTEST_PYTHON_2_ENVIRONMENT)
  public void testExceptionInFixtureDecoratorPython2() {
    runner.get().run(new PyTestDebuggingTask("test_case_4.py") {
      @Override
      public void testing() throws Exception {
        waitForPauseOnTestFailure("ZeroDivisionError", "integer division or modulo by zero");
      }
    });
  }

  @OnPytestEnvironments
  public void testDontStopOnMissingFixture() {
    runner.get().run(new PyTestDebuggingTask("test_case_5.py") {
      @Override
      public void testing() throws Exception {
        waitForTerminate();
      }
    });
  }

  @SuppressWarnings("SpellCheckingInspection")
  @OnPytestEnvironments
  public void testExceptionInFixtureFromConftest() {
    runner.get().run(new PyTestDebuggingTask("test_case_6.py") {
      @Override
      public void testing() throws Exception {
        waitForPauseOnTestFailure("RuntimeError", "Boom!");
      }
    });
  }

  @OnPytestEnvironments
  public void testPyTestExceptionInTearDown() {
    runner.get().run(new PyTestDebuggingTask("test_case_7.py") {
      @Override
      public void testing() throws Exception {
        waitForPauseOnTestFailure("RuntimeError", "Uh-oh...");
      }
    });
  }

  @OnPytestEnvironments
  public void testPyTestDontStopOnIgnoredException() {
    runner.get().run(new PyTestDebuggingTask("test_case_8.py") {
      @Override
      public void testing() throws Exception {
        waitForTerminate();
      }
    });
  }

  @OnPytestEnvironments
  public void testPyTestDontStopOnFailuresMarkedWithSkipAndXfail() {
    runner.get().run(new PyTestDebuggingTask("test_case_9.py") {
      @Override
      public void testing() throws Exception {
        waitForTerminate();
      }
    });
  }

  @TestOnEnvironments(envs = {VENV_3_8_FULL, VENV_3_9})
  public void testPyTestXdist() {
    runner.get().run(new PyTestDebuggingTask("test_case_10.py") {
      @Override
      public void testing() throws Exception {
        waitForPauseOnTestFailure("AssertionError", "assert False");
      }
    });
  }

  @OnPytestEnvironments
  public void testErrorInUserCodeCalledFromFixture() {
    runner.get().run(new PyTestDebuggingTask("test_case_11.py") {
      @Override
      public void testing() throws Exception {
        waitForPauseOnTestFailure("IndexError", "list index out of range");
      }
    });
  }

  @OnAllEnvironments
  public void testErrorInUserCodeCalledFromSetUp() {
    runner.get().run(new PyUnitTestDebuggingTask("test_case_12.py", "MyTestCase") {
      @Override
      public void testing() throws Exception {
        waitForPauseOnTestFailure("RuntimeError", "Boom!");
      }
    });
  }

  @OnPytestPython3Environments
  public void testUnitTestDontStopOnExpectedError() {
    runner.get().run(new PyUnitTestDebuggingTask("test_case_13.py", "ExpectedFailureTestCase") {
      @Override
      public void testing() throws Exception {
        waitForTerminate();
      }
    });
  }

  @OnAllEnvironments
  public void testTestWithImportError() {
    runner.get().run(new PyUnitTestDebuggingTask("test_case_14.py", "MyTestCase") {
      @Override
      public void testing() throws Exception {
        waitForPauseOnTestFailure("ModuleNotFoundError", "No module named 'foo'");
      }
    });
  }

  @OnPytestPython3Environments
  public void testDidntRaiseExpectedExceptionPython3() {
    runner.get().run(new PyTestDebuggingTask("test_case_15.py") {
      @Override
      public void testing() throws Exception {
        waitForPause();
        assertTrue(eval("__exception__").getValue().startsWith(
          "(<class 'Failed'>, DID NOT RAISE <class 'Exception'>"));
      }
    });
  }

  @TestOnEnvironments(envs = VANILLA_2_7)
  @Disabled(NO_PYTEST_PYTHON_2_ENVIRONMENT)
  public void testDidntRaiseExpectedExceptionPython2() {
    runner.get().run(new PyTestDebuggingTask("test_case_15.py") {
      @Override
      public void testing() throws Exception {
        waitForPause();
        assertTrue(eval("__exception__").getValue().startsWith(
          "(<class 'builtins.Failed'>, DID NOT RAISE <type 'exceptions.Exception'>"));
      }
    });
  }

  @TestOnEnvironments(envs = {VENV_3_8_FULL, VENV_3_9, VENV_3_11, VENV_3_12, VENV_3_14})
  public void testUnitTestUnexpectedExceptionInTestPython3() {
    runner.get().run(new PyUnitTestDebuggingTask("test_case_16.py", "TestCase") {
      @Override
      public void testing() throws Exception {
        waitForPauseOnTestFailure("ZeroDivisionError", "division by zero");
      }
    });
  }

  @TestOnEnvironments(envs = VANILLA_2_7)
  public void testUnitTestUnexpectedExceptionInTestPython2() {
    runner.get().run(new PyUnitTestDebuggingTask("test_case_16.py", "TestCase") {
      @Override
      public void testing() throws Exception {
        waitForPauseOnTestFailure("ZeroDivisionError", "integer division or modulo by zero");
      }
    });
  }

  @OnPytestEnvironments
  public void testStopOnExceptionNotListedInXfailDecorator() {
    runner.get().run(new PyTestDebuggingTask("test_case_17.py") {
      @Override
      public void testing() throws Exception {
        waitForPauseOnTestFailure("ValueError", "invalid literal for int() with base 10: 'Hello, World'");
      }
    });
  }
}
