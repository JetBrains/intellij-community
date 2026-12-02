// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.env.python.testing;

import com.intellij.execution.testframework.sm.runner.ui.MockPrinter;
import com.intellij.python.junit5Tests.framework.env.RequiresPyEnvConfiguration;
import com.intellij.python.junit5Tests.framework.env.RunOnEnvironments;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.env.PyTaskRunner;
import com.jetbrains.env.ut.PyUnitTestProcessRunner;
import com.jetbrains.python.testing.PyUnitTestConfiguration;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.io.IOException;

import static com.intellij.python.test.env.common.PredefinedPyEnvironments.VENV_3_11;
import static com.intellij.python.test.env.common.PredefinedPyEnvironments.VENV_3_12;
import static com.intellij.python.test.env.common.PredefinedPyEnvironments.VENV_3_14;
import static com.intellij.python.test.env.common.PredefinedPyEnvironments.VENV_3_8_FULL;
import static com.intellij.python.test.env.common.PredefinedPyEnvironments.VENV_3_9;
import static com.intellij.testFramework.assertions.Assertions.assertThat;
import static com.jetbrains.env.PyTaskRunnerFixtureKt.pyTaskRunnerFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The unittest tests that need Python 3, for example for subtests. They run on the environments with the {@code python3} tag.
 * The other unittest tests are in {@link PythonUnitTestingTest}.
 */
@RequiresPyEnvConfiguration
@RunOnEnvironments(envs = {VENV_3_8_FULL, VENV_3_9, VENV_3_11, VENV_3_12, VENV_3_14})
public final class PythonUnitTestingPython3Test {
  private final TestFixture<PyTaskRunner> runner = pyTaskRunnerFixture();

  // Ensure failed and error subtests work
  @Test
  public void testSubTestError() {
    runner.get().run(new PyUnitTestProcessWithConsoleTestTask("testRunner/env/unit/subtestError", "test_test.py", true, 1) {

      @Override
      protected void checkTestResults(@NotNull final PyUnitTestProcessRunner runner,
                                      @NotNull final String stdout,
                                      @NotNull final String stderr,
                                      @NotNull final String all, int exitCode) {
        final String formattedTestTree = runner.getFormattedTestTree();
        assertEquals("""
          Test tree:
          [root](-)
          .test_test(-)
          ..TestThis(-)
          ...test_this(-)
          ....[test](-)
          """, formattedTestTree, "Bad tree:" + formattedTestTree);
      }
    });
  }

  // Ensure failed and error subtests work
  @Test
  public void testSubTestAssertEqualsError() {
    runner.get().run(new PyUnitTestProcessWithConsoleTestTask("testRunner/env/unit/subtestError", "test_assert_test.py", true) {

      @Override
      protected void checkTestResults(@NotNull final PyUnitTestProcessRunner runner,
                                      @NotNull final String stdout,
                                      @NotNull final String stderr,
                                      @NotNull final String all, int exitCode) {
        var printer = MockPrinter.fillPrinter(runner.findTestByName("[test]"));
        assertThat(printer.getStdErr())
          .describedAs("Subtest assertEquals broken")
          .contains("AssertionError: 'D' != 'a'");
      }
    });
  }

  /**
   * subtest may have names
   */
  @Test
  public void testWithNamedSubTests() {
    runner.get().run(new PyUnitTestProcessWithConsoleTestTask("testRunner/env/unit/withNamedSubtests", "test_test.py", true, 1) {

      @Override
      protected void checkTestResults(@NotNull final PyUnitTestProcessRunner runner,
                                      @NotNull final String stdout,
                                      @NotNull final String stderr,
                                      @NotNull final String all, int exitCode) {
        assertEquals(3, runner.getFailedTestsCount());
        assertEquals(6, runner.getAllTestsCount());
        assertEquals("""
                       Test tree:
                       [root](-)
                       .test_test(-)
                       ..NumbersTest(-)
                       ...test_even (Test that numbers between 0 and 5 are all even_)(-)
                       ....(i=0)(+)
                       ....(i=1)(-)
                       ....(i=2)(+)
                       ....(i=3)(-)
                       ....(i=4)(+)
                       ....(i=5)(-)
                       """, runner.getFormattedTestTree());
      }
    });
  }

  /**
   * subtest names may have dots and shall not break test tree
   */
  @Test
  public void testDotsInSubtest() {
    runner.get().run(new PyUnitTestProcessWithConsoleTestTask("testRunner/env/unit/subtestDots", "test_test.py", true, 1) {

      @Override
      protected void checkTestResults(@NotNull final PyUnitTestProcessRunner runner,
                                      @NotNull final String stdout,
                                      @NotNull final String stderr,
                                      @NotNull final String all, int exitCode) {
        assertEquals("""
          Test tree:
          [root](-)
          .test_test(-)
          ..SampleTest(-)
          ...test_sample(-)
          ....(i='0_0')(-)
          ....(i='1_1')(-)
          ....(i='2_2')(+)
          ....(i='3_3')(+)
          ....(i='4_4')(+)
          ....(i='5_5')(+)
          ....(i='6_6')(+)
          ....(i='7_7')(+)
          ....(i='8_8')(+)
          ....(i='9_9')(+)
          """, runner.getFormattedTestTree(), "dots in subtest names broke output");
      }
    });
  }

  /**
   * Make sure test rerun works when pattern is enabled (PY-23416)
   */
  @Test
  public void testScriptWithHyphen() {
    runner.get().run(new PyUnitTestProcessWithConsoleTestTask("testRunner/env/unit/withHyphen", "test-foobar.py", true, 1) {

      @Override
      protected void checkTestResults(@NotNull final PyUnitTestProcessRunner runner,
                                      @NotNull final String stdout,
                                      @NotNull final String stderr,
                                      @NotNull final String all, int exitCode) {
        if (runner.getCurrentRerunStep() == 0) {
          assertEquals(2, runner.getAllTestsCount(), runner.getFormattedTestTree());
          assertEquals(1, runner.getPassedTestsCount(), runner.getFormattedTestTree());
          assertEquals(1, runner.getFailedTestsCount(), runner.getFormattedTestTree());
        }
        else {
          assertEquals(1, runner.getAllTestsCount(), runner.getFormattedTestTree());
          assertEquals(0, runner.getPassedTestsCount(), runner.getFormattedTestTree());
          assertEquals(1, runner.getFailedTestsCount(), runner.getFormattedTestTree());
        }
      }
    });
  }

  // Rerun for this scenario does not work for unitttest and py2
  //https://github.com/JetBrains/teamcity-messages/issues/129
  @Test
  public void testPackageInsideFolder() {
    runner.get().run(new PyUnitTestProcessWithConsoleTestTask("testRunner/env/unit/package_in_folder", "tests") {

      @NotNull
      @Override
      protected PyUnitTestProcessRunner createProcessRunner() {
        // Full pass is required because it is folder
        return new PyUnitTestProcessRunner(toFullPath(getMyScriptName()), 2) {
          @Override
          protected void configurationCreatedAndWillLaunch(@NotNull PyUnitTestConfiguration configuration) throws IOException {
            super.configurationCreatedAndWillLaunch(configuration);
            configuration.setWorkingDirectory(null); //Unset working dir: should be set to tests automatically
          }
        };
      }

      @Override
      protected void checkTestResults(@NotNull PyUnitTestProcessRunner runner,
                                      @NotNull String stdout,
                                      @NotNull String stderr,
                                      @NotNull String all, int exitCode) {
        if (runner.getCurrentRerunStep() == 0) {
          assertEquals(2, runner.getAllTestsCount(), runner.getFormattedTestTree());
        }
        else {
          assertEquals(1, runner.getAllTestsCount(), runner.getFormattedTestTree());
        }
      }
    });
  }

  // No subtest in py2
  @Test
  public void testSubtest() {
    runner.get().run(new PyUnitTestProcessWithConsoleTestTask("testRunner/env/unit/", "test_subtest.py", 1) {
      @Override
      protected void checkTestResults(@NotNull PyUnitTestProcessRunner runner,
                                      @NotNull String stdout,
                                      @NotNull String stderr,
                                      @NotNull String all, int exitCode) {
        final String expectedResult = """
          Test tree:
          [root](-)
          .test_subtest(-)
          ..SpamTest(-)
          ...test_test(-)
          ....(i=0)(-)
          ....(i=1)(+)
          ....(i=2)(-)
          ....(i=3)(+)
          ....(i=4)(-)
          ....(i=5)(+)
          ....(i=6)(-)
          ....(i=7)(+)
          ....(i=8)(-)
          ....(i=9)(+)
          """;
        final String tree = runner.getFormattedTestTree();
        assertEquals(expectedResult, tree, "Bad tree:" + tree + ". \nStdout:" + stdout + "\n. Stderr: " + stderr);
      }
    });
  }

  // No subtest in py2
  @Test
  public void testSubtestSkipped() {
    runner.get().run(new PyUnitTestProcessWithConsoleTestTask("testRunner/env/unit/", "test_skipped_subtest.py", 1) {
      @Override
      protected void checkTestResults(@NotNull PyUnitTestProcessRunner runner,
                                      @NotNull String stdout,
                                      @NotNull String stderr,
                                      @NotNull String all, int exitCode) {
        assertEquals(8, runner.getPassedTestsCount(), runner.getFormattedTestTree());
        assertEquals(2, runner.getIgnoredTestsCount(), runner.getFormattedTestTree());
      }
    });
  }
}
