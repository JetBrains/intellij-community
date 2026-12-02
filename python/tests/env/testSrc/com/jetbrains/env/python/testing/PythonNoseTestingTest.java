/*
 * Copyright 2000-2017 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
 */
package com.jetbrains.env.python.testing;

import com.intellij.execution.configurations.RuntimeConfigurationWarning;
import com.intellij.python.junit5Tests.framework.env.RequiresPyEnvConfiguration;
import com.intellij.python.junit5Tests.framework.env.RunOnEnvironments;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.env.PyProcessWithConsoleTestTask;
import com.jetbrains.env.PyTaskRunner;
import com.jetbrains.env.python.testing.CreateConfigurationTestTask.PyConfigurationValidationTask;
import com.jetbrains.env.ut.PyNoseTestProcessRunner;
import com.jetbrains.python.testing.PyNoseTestConfiguration;
import com.jetbrains.python.testing.PyNoseTestFactory;
import com.jetbrains.python.testing.PythonTestConfigurationType;
import com.jetbrains.python.tools.sdkTools.SdkCreationType;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.io.IOException;

import static com.intellij.python.test.env.common.PredefinedPyEnvironments.VENV_3_8_FULL;
import static com.jetbrains.env.PyTaskRunnerFixtureKt.pyTaskRunnerFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * User : catherine
 */
@RequiresPyEnvConfiguration
@RunOnEnvironments(envs = VENV_3_8_FULL)
public final class PythonNoseTestingTest {
  private final TestFixture<PyTaskRunner> runner = pyTaskRunnerFixture();

  @Test
  public void testNoseGenerators() {
    runner.get().run(new PyProcessWithConsoleTestTask<PyNoseTestProcessRunner>("/testRunner/env/nose/generators", SdkCreationType.EMPTY_SDK) {
      @NotNull
      @Override
      protected PyNoseTestProcessRunner createProcessRunner() {
        return new PyNoseTestProcessRunner(toFullPath("test_nose_generator.py"), 1);
      }

      @Override
      protected void checkTestResults(@NotNull final PyNoseTestProcessRunner runner,
                                      @NotNull final String stdout,
                                      @NotNull final String stderr,
                                      @NotNull final String all, int exitCode) {
        assertEquals("""
          Test tree:
          [root](-)
          .test_nose_generator(-)
          ..test_evens(-)
          ...(0, 0)(+)
          ...(1, 3)(-)
          ...(2, 6)(+)
          ...(3, 9)(-)
          ...(4, 12)(+)
          """, runner.getFormattedTestTree(), "Nose genenerator produced bad tree");
      }
    });
  }

  // Ensures setup/teardown does not break anything
  @Test
  public void testSetupTearDown() {
    runner.get().run(new SetupTearDownTestTask<PyNoseTestProcessRunner>() {
      @NotNull
      @Override
      protected PyNoseTestProcessRunner createProcessRunner() {
        return new PyNoseTestProcessRunner("test_test.py", 1);
      }
    });
  }

  /**
   * Ensures that python target pointing to module works correctly
   */
  @Test
  public void testRunModuleAsFile() {
    runner.get().run(new RunModuleAsFileTask<PyNoseTestProcessRunner>() {
      @NotNull
      @Override
      protected PyNoseTestProcessRunner createProcessRunner() {
        return new PyNoseTestProcessRunner(TARGET, 0);
      }
    });
  }

  @Test
  public void testRerunSubfolder() {
    runner.get().run(new RerunSubfolderTask<PyNoseTestProcessRunner>(2) {
      @NotNull
      @Override
      protected PyNoseTestProcessRunner createProcessRunner() {
        return new PyNoseTestProcessRunner(".", 1);
      }
    });
  }

  // Ensure slow test is not run when --attr="!slow"  is provided
  @Test
  public void testMarkerWithSlow() {
    runner.get().run(new SlowRunnerTask("--attr=\"!slow\" -vvv"));
  }

  @Test
  public void testMarkerWithSlowSingleQuotes() {
    runner.get().run(new SlowRunnerTask("--attr='!slow' -vvv"));
  }

  @Test
  public void testMarkerWithSlowRegexp() {
    runner.get().run(new SlowRunnerTask("--attr='!slow' -vvv -m \"(?:^|[\\b_\\./-])[Tt]est\""));
  }

  @Test
  public void testMultipleCases() {
    runner.get().run(
      new CreateConfigurationMultipleCasesTask<>(new PyNoseTestFactory(PythonTestConfigurationType.getInstance()).getId(),
                                                 PyNoseTestConfiguration.class));
  }

  /**
   * Checks tests are resolved when launched from subfolder
   */
  @Test
  public void testTestsInSubFolderResolvable() {
    runner.get().run(
      new PyTestsInSubFolderRunner<PyNoseTestProcessRunner>("test_metheggs", "test_funeggs",
                                                            "test_first") {
        @NotNull
        @Override
        protected PyNoseTestProcessRunner createProcessRunner() {
          return new PyNoseTestProcessRunner(toFullPath("tests"), 0) {
            @Override
            protected void configurationCreatedAndWillLaunch(@NotNull PyNoseTestConfiguration configuration) throws IOException {
              super.configurationCreatedAndWillLaunch(configuration);
              configuration.setWorkingDirectory(getWorkingFolderForScript());
            }
          };
        }
      });
  }

  /**
   * Ensures test output works
   */
  @Test
  public void testOutput() {
    runner.get().run(
      new PyTestsOutputRunner<PyNoseTestProcessRunner>("test_metheggs", "test_funeggs", "test_first") {
        @NotNull
        @Override
        protected PyNoseTestProcessRunner createProcessRunner() {
          return new PyNoseTestProcessRunner(toFullPath("tests"), 0) {
            @Override
            protected void configurationCreatedAndWillLaunch(@NotNull PyNoseTestConfiguration configuration) throws IOException {
              super.configurationCreatedAndWillLaunch(configuration);
              configuration.setWorkingDirectory(getWorkingFolderForScript());
            }
          };
        }
      });
  }


  @Test
  public void testValidation() {
    assertThrows(RuntimeConfigurationWarning.class, () -> runner.get().runWithException(
      new PyConfigurationValidationTask<PyNoseTestConfiguration>() {
        @NotNull
        @Override
        protected PyNoseTestFactory createFactory() {
          return new PyNoseTestFactory(PythonTestConfigurationType.getInstance());
        }
      }));
  }

  @Test
  public void testConfigurationProducer() {
    runner.get().run(
      new CreateConfigurationByFileTask<>(getFrameworkId(), PyNoseTestConfiguration.class));
  }

  @Test
  public void testConfigurationProducerOnDirectory() {
    runner.get().run(
      new CreateConfigurationByFileTask.CreateConfigurationTestAndRenameFolderTask<>(getFrameworkId(),
                                                                                     PyNoseTestConfiguration.class));
  }

  @Test
  public void testRenameClass() {
    runner.get().run(
      new CreateConfigurationByFileTask.CreateConfigurationTestAndRenameClassTask<>(
        getFrameworkId(),
        PyNoseTestConfiguration.class));
  }

  @Test
  public void testNoseRunner() {

    runner.get().run(new PyProcessWithConsoleTestTask<PyNoseTestProcessRunner>("/testRunner/env/nose", SdkCreationType.EMPTY_SDK) {

      @NotNull
      @Override
      protected PyNoseTestProcessRunner createProcessRunner() {
        return new PyNoseTestProcessRunner("test1.py", 0);
      }

      @Override
      protected void checkTestResults(@NotNull final PyNoseTestProcessRunner runner,
                                      @NotNull final String stdout,
                                      @NotNull final String stderr,
                                      @NotNull final String all, int exitCode) {
        assertEquals(4, runner.getAllTestsCount());
        assertEquals(3, runner.getPassedTestsCount());
      }
    });
  }

  @Test
  public void testNoseRunner2() {
    runner.get().run(new PyProcessWithConsoleTestTask<PyNoseTestProcessRunner>("/testRunner/env/nose", SdkCreationType.EMPTY_SDK) {
      @NotNull
      @Override
      protected PyNoseTestProcessRunner createProcessRunner() {
        return new PyNoseTestProcessRunner("test2.py", 0);
      }

      @Override
      protected void checkTestResults(@NotNull final PyNoseTestProcessRunner runner,
                                      @NotNull final String stdout,
                                      @NotNull final String stderr,
                                      @NotNull final String all, int exitCode) {
        assertEquals(8, runner.getAllTestsCount());
        assertEquals(5, runner.getPassedTestsCount());
        assertEquals(3, runner.getFailedTestsCount());
      }
    });
  }


  @Test
  public void testExceptionAndLog() {
    runner.get().run(new PyProcessWithConsoleTestTask<PyNoseTestProcessRunner>("/testRunner/env/nose", SdkCreationType.EMPTY_SDK) {
      @NotNull
      @Override
      protected PyNoseTestProcessRunner createProcessRunner() {
        return new PyNoseTestProcessRunner("exception_and_log.py", 1);
      }

      @Override
      protected void checkTestResults(@NotNull final PyNoseTestProcessRunner runner,
                                      @NotNull final String stdout,
                                      @NotNull final String stderr,
                                      @NotNull final String all, int exitCode) {
        assertEquals(1, runner.getAllTestsCount());
        assertEquals(0, runner.getPassedTestsCount());
        assertEquals(1, runner.getFailedTestsCount());
      }
    });
  }

  private static class SlowRunnerTask extends PyProcessWithConsoleTestTask<PyNoseTestProcessRunner> {
    @NotNull
    private final String myArguments;

    SlowRunnerTask(@NotNull final String arguments) {
      super("/testRunner/env/nose/test_with_slow", SdkCreationType.EMPTY_SDK);
      myArguments = arguments;
    }

    @NotNull
    @Override
    protected PyNoseTestProcessRunner createProcessRunner() {
      return new PyNoseTestProcessRunner("test_with_slow.py", 0) {
        @Override
        protected void configurationCreatedAndWillLaunch(@NotNull PyNoseTestConfiguration configuration) throws IOException {
          super.configurationCreatedAndWillLaunch(configuration);
          configuration.setAdditionalArguments(myArguments);
        }
      };
    }


    @Override
    protected void checkTestResults(@NotNull PyNoseTestProcessRunner runner,
                                    @NotNull String stdout,
                                    @NotNull String stderr,
                                    @NotNull String all, int exitCode) {
      assertEquals("""
                     Test tree:
                     [root](+)
                     .test_with_slow(+)
                     ..test_fast(+)
                     """,
                   runner.getFormattedTestTree(), "--slow runner broken on arguments" + myArguments);
    }
  }

  @NotNull
  private static String getFrameworkId() {
    return PyNoseTestFactory.id;
  }
}
