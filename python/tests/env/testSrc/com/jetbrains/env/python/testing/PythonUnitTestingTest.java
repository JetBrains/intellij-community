// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.env.python.testing;

import com.intellij.execution.ExecutionException;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.python.sdk.backend.PythonInterpreter;
import com.intellij.python.sdk.backend.PythonInterpreterTestSupportKt;
import com.intellij.execution.configurations.RuntimeConfigurationError;
import com.intellij.execution.configurations.RuntimeConfigurationWarning;
import com.intellij.execution.testframework.sm.ServiceMessageBuilder;
import com.intellij.execution.testframework.sm.runner.ui.MockPrinter;
import com.intellij.execution.ui.ConsoleViewContentType;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.projectRoots.Sdk;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiElement;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.python.junit5Tests.framework.env.RunOnEnvironments;
import com.jetbrains.env.PyExecutionFixtureTestTask;
import com.jetbrains.env.ut.PyUnitTestProcessRunner;
import com.jetbrains.python.PyBundle;
import com.jetbrains.python.PythonHelper;
import com.jetbrains.python.console.PythonConsoleView;
import com.jetbrains.python.psi.LanguageLevel;
import com.jetbrains.python.psi.PyFunction;
import com.jetbrains.python.run.targetBasedConfiguration.PyRunTargetVariant;
import com.jetbrains.python.sdk.InvalidSdkException;
import com.jetbrains.python.testing.ConfigurationTarget;
import com.jetbrains.python.testing.PyUnitTestConfiguration;
import com.jetbrains.python.testing.PyUnitTestFactory;
import com.jetbrains.python.testing.PythonTestConfigurationType;
import com.jetbrains.python.tools.sdkTools.SdkCreationType;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.Arrays;
import java.util.List;

import static com.intellij.python.test.env.common.PredefinedPyEnvironments.VANILLA_2_7;
import static com.intellij.python.test.env.common.PredefinedPyEnvironments.VENV_3_10;
import static com.intellij.python.test.env.common.PredefinedPyEnvironments.VENV_3_11;
import static com.intellij.python.test.env.common.PredefinedPyEnvironments.VENV_3_12_DJANGO;
import static com.intellij.python.test.env.common.PredefinedPyEnvironments.VENV_3_13;
import static com.intellij.python.test.env.common.PredefinedPyEnvironments.VENV_3_14;
import static com.intellij.python.test.env.common.PredefinedPyEnvironments.VENV_3_8_FULL;
import static com.intellij.python.test.env.common.PredefinedPyEnvironments.VENV_3_9;
import static com.intellij.testFramework.assertions.Assertions.assertThat;
import static com.jetbrains.env.ut.PyScriptTestProcessRunner.TEST_TARGET_PREFIX;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The unittest tests that run on all Python versions. The tests that need Python 3 are in {@link PythonUnitTestingPython3Test}.
 */
@RunOnEnvironments(envs = {VANILLA_2_7, VENV_3_8_FULL, VENV_3_9, VENV_3_10, VENV_3_11, VENV_3_12_DJANGO, VENV_3_13, VENV_3_14})
public final class PythonUnitTestingTest extends PythonUnitTestingLikeTest<PyUnitTestProcessRunner> {

  @Test
  public void testEmptyValidation() {
    assertThrows(RuntimeConfigurationWarning.class, () -> new ConfigurationTarget("", PyRunTargetVariant.PATH).checkValid());
  }

  @Test
  public void testPythonValidation() {
    assertThrows(RuntimeConfigurationError.class, () -> new ConfigurationTarget("c:/bad/", PyRunTargetVariant.PYTHON).checkValid());
  }

  @Test
  public void testValidationOk() {
    new ConfigurationTarget("foo.bar", PyRunTargetVariant.PYTHON).checkValid();
  }

  ///PY-31827
  @Test
  public void testNameChanged() {
    runner.get().run(new PyUnitTestProcessWithConsoleTestTask("testRunner/env/unit/nameChanged", "test_name_changed.py") {
      @NotNull
      @Override
      protected PyUnitTestProcessRunner createProcessRunner() throws Exception {
        PyUnitTestProcessRunner runner = super.createProcessRunner();
        runner.setSkipExitCodeAssertion(true); //old runner is used
        return runner;
      }

      @Override
      protected void checkTestResults(@NotNull final PyUnitTestProcessRunner runner,
                                      @NotNull final String stdout,
                                      @NotNull final String stderr,
                                      @NotNull final String all,
                                      final int exitCode) {
        assertEquals(0, exitCode, "Test should not lead to errors, but:" + stderr);
      }
    });
  }

  /**
   * Run tests, delete file and click "rerun" should throw exception and display error since test ids do not point to correct PSI
   * from that moment
   */
  @Test
  public void testCantRerun() {
    runner.get().run(
      new PyUnitTestLikeProcessWithConsoleTestTask<>("/testRunner/env/unit", "test_with_skips_and_errors.py",
                                                     config -> {
                                                       // Second rerun should lead to exception
                                                       return createTestRunner(config.increaseRerunCount(2));
                                                     }) {
        @Override
        protected void exceptionThrown(@NotNull Throwable e, @NotNull PyUnitTestProcessRunner runner) {
          assertEquals(e.getClass(), ExecutionException.class, "Wrong type of exception");
          assertTrue(runner.getCurrentRerunStep() > 0, "Exception should be thrown on the first or second rerun");
          assertEquals(e.getMessage(), PyBundle.message("runcfg.tests.cant_rerun"));
        }

        @Override
        protected void checkTestResults(@NotNull final PyUnitTestProcessRunner runner,
                                        @NotNull final String stdout,
                                        @NotNull final String stderr,
                                        @NotNull final String all, int exitCode) {
          assert runner.getFailedTestsCount() > 0 : "We need failed tests to test broken rerun";
          assertEquals(0, runner.getCurrentRerunStep(), "No exception thrown or rerun, but it should");
          EdtTestUtil.runInEdtAndWait(() -> {
            // Delete files, so next rerun should lead to exception
            deleteAllTestFiles(myFixture);
          });
        }
      });
  }

  @Test
  public void testTcMessageEscaped() {
    final String[] messages = {
      "Hello\n",
      ServiceMessageBuilder.testStarted("myTest").toString(),
      ServiceMessageBuilder.testStdOut("myTest").addAttribute("out", "I am\n").toString(),
      ServiceMessageBuilder.testFinished("myTest").toString(),
      "PyCharm"
    };

    runner.get().run(new PyExecutionFixtureTestTask(null) {
      @Override
      public void runTestOn(@NotNull final String sdkHome, @Nullable PythonInterpreter envInterpreter) throws Exception {
        final Project project = myFixture.getProject();
        final Sdk sdk = createTempSdk(sdkHome, SdkCreationType.EMPTY_SDK);
        final PythonInterpreter interpreter = PythonInterpreterTestSupportKt.buildInterpreterOrThrowForTests(sdk, project);
        EdtTestUtil.runInEdtAndWait(() -> {
          final PythonConsoleView console = new PythonConsoleView(project, "test", interpreter, true);

          console.getComponent(); //To init editor

          Arrays.stream(messages).forEach((s) -> console.print(s, ConsoleViewContentType.NORMAL_OUTPUT));
          console.flushDeferredText();
          try {
            assertEquals("Hello\nI am\nPyCharm", console.getText(), "TC messages filtered in wrong way");
          }
          finally {
            Disposer.dispose(console);
          }
        });
      }
    });
  }

  @Test
  public void testSysPathOrder() {
    runner.get().run(new PyUnitTestProcessWithConsoleTestTask("testRunner/env/unit/sysPath", "test.py") {

      @NotNull
      @Override
      protected PyUnitTestProcessRunner createProcessRunner() throws Exception {
        return new PyUnitTestProcessRunner("", 0) {
          @Override
          protected void configurationCreatedAndWillLaunch(@NotNull final PyUnitTestConfiguration configuration) throws IOException {
            super.configurationCreatedAndWillLaunch(configuration);
            configuration.getTarget().setTargetType(PyRunTargetVariant.PYTHON);
            configuration.getTarget().setTarget("test.DemoTest");
            final VirtualFile subfolder = myFixture.getTempDirFixture().getFile("subfolder");
            assert subfolder != null;
            configuration.setWorkingDirectory(subfolder.getPath());
          }
        };
      }

      @Override
      protected void checkTestResults(@NotNull final PyUnitTestProcessRunner runner,
                                      @NotNull final String stdout,
                                      @NotNull final String stderr,
                                      @NotNull final String all, int exitCode) {
        assertEquals(1, runner.getPassedTestsCount(), "test failed: " + runner.getAllConsoleText());
      }
    });
  }

  @Test
  public void testDiff() {
    runner.get().run(new PyUnitTestProcessWithConsoleTestTask("testRunner/env/unit/testDiff", "test_test.py") {

      @Override
      protected void checkTestResults(@NotNull final PyUnitTestProcessRunner runner,
                                      @NotNull final String stdout,
                                      @NotNull final String stderr,
                                      @NotNull final String all, int exitCode) {
        assertThat(stdout).describedAs("No expected").contains("expected='1'");
        assertThat(stdout).describedAs("No actual").contains("actual='2'");
        var consoleError = MockPrinter.fillPrinter(runner.getTestProxy()).getStdErr();
        assertThat(consoleError).describedAs("No stacktrace").contains("test_test.py\", line 4,");
        assertThat(consoleError).describedAs("Garbage in stack trace").doesNotContain("diff_tools.py");
      }
    });
  }

  @Override
  PyUnitTestProcessRunner createTestRunner(@NotNull final TestRunnerConfig config) {
    return PyUnitTestProcessWithConsoleTestTask.createTestRunner(config);
  }

  @Test
  public void testSetupPyRunner() {
    // We need to make sure setup.py is called using different runner
    runner.get().run(new PyUnitTestProcessWithConsoleTestTask("testRunner/env/unit/failFast", "setup.py") {

      @NotNull
      @Override
      protected PyUnitTestProcessRunner createProcessRunner() throws Exception {
        PyUnitTestProcessRunner runner = super.createProcessRunner();
        runner.setSkipExitCodeAssertion(true); //setup.py doesn't support exit codes now
        return runner;
      }

      @Override
      protected void checkTestResults(@NotNull final PyUnitTestProcessRunner runner,
                                      @NotNull final String stdout,
                                      @NotNull final String stderr,
                                      @NotNull final String all, int exitCode) {
        assertThat(FileUtil.toSystemIndependentName(all))
          .describedAs("Wrong runner used")
          .contains(FileUtil.toSystemIndependentName(PythonHelper.SETUPPY.asParamString()));
      }
    });
  }

  @Test
  public void testRenameClass() {
    runner.get().run(
      new CreateConfigurationByFileTask.CreateConfigurationTestAndRenameClassTask<>(
        PythonTestConfigurationType.getInstance().getUnitTestFactory().getName(),
        PyUnitTestConfiguration.class));
  }

  @Test
  public void testValidation() {

    assertThrows(RuntimeConfigurationWarning.class, () -> runner.get().runWithException(
      new CreateConfigurationTestTask.PyConfigurationValidationTask<PyUnitTestConfiguration>() {
        @NotNull
        @Override
        protected PyUnitTestFactory createFactory() {
          return PythonTestConfigurationType.getInstance().getUnitTestFactory();
        }

        @Override
        protected void validateConfiguration() {
          final PyUnitTestConfiguration configuration = getConfiguration();
          configuration.setPattern("foo");
          configuration.getTarget().setTargetType(PyRunTargetVariant.PATH);
          configuration.getTarget().setTarget("foo.py");
          configuration.checkConfiguration();
        }
      }));
  }

  /**
   * tests failfast as example of argument
   */
  @Test
  public void testFailFast() {

    runner.get().run(new PyUnitTestProcessWithConsoleTestTask("testRunner/env/unit/failFast", "test_test.py") {

      @NotNull
      @Override
      protected PyUnitTestProcessRunner createProcessRunner() {
        return new PyUnitTestProcessRunner(toFullPath(getMyScriptName()), 1) {
          @Override
          protected void configurationCreatedAndWillLaunch(@NotNull final PyUnitTestConfiguration configuration) throws IOException {
            super.configurationCreatedAndWillLaunch(configuration);
            configuration.setAdditionalArguments("-f"); //FailFast
          }
        };
      }

      @Override
      protected void checkTestResults(@NotNull final PyUnitTestProcessRunner runner,
                                      @NotNull final String stdout,
                                      @NotNull final String stderr,
                                      @NotNull final String all, int exitCode) {
        assertEquals(1, runner.getAllTestsCount(), "Runner did not stop after first fail");
        assertEquals("""
          Test tree:
          [root](-)
          .test_test(-)
          ..SomeTestCase(-)
          ...test_1_test(-)
          """, runner.getFormattedTestTree(), "Bad tree produced for failfast");
      }
    });
  }

  /**
   * test should be launched from __init__.py
   */
  @Test
  public void testTestInInit() {

    runner.get().run(new PyUnitTestProcessWithConsoleTestTask("testRunner/env/unit/testInInit", "") {

      @NotNull
      @Override
      protected PyUnitTestProcessRunner createProcessRunner() {
        return new PyUnitTestProcessRunner("", 0) {
          @Override
          protected void configurationCreatedAndWillLaunch(@NotNull final PyUnitTestConfiguration configuration) throws IOException {
            super.configurationCreatedAndWillLaunch(configuration);
            configuration.getTarget().setTargetType(PyRunTargetVariant.PYTHON);
            configuration.getTarget().setTarget("mymodule.ExampleModuleTestCase");
          }
        };
      }

      @Override
      protected void checkTestResults(@NotNull final PyUnitTestProcessRunner runner,
                                      @NotNull final String stdout,
                                      @NotNull final String stderr,
                                      @NotNull final String all, int exitCode) {
        assertEquals("""
          Test tree:
          [root](+)
          .mymodule(+)
          ..ExampleModuleTestCase(+)
          ...test1(+)
          ...test2(+)
          """, runner.getFormattedTestTree(), "wrong test launched");
        assertEquals(0, exitCode, "wrong exit code");
      }
    });
  }


  /**
   * check non-ascii (127+) chars are supported in skip messaged
   */
  @Test
  public void testNonAsciiMessage() {

    runner.get().run(new PyUnitTestProcessWithConsoleTestTask("testRunner/env/unit/nonAscii", "test_test.py") {


      @Override
      protected void checkTestResults(@NotNull final PyUnitTestProcessRunner runner,
                                      @NotNull final String stdout,
                                      @NotNull final String stderr,
                                      @NotNull final String all, int exitCode) {

        runner.getFormattedTestTree();
        assertEquals("""
                       Test tree:
                       [root](~)
                       .test_test(~)
                       ..TestCase(~)
                       ...test(~)
                       """, runner.getFormattedTestTree(), "Skipped test with non-ascii message broke tree");
        assertThat(stdout)
          .describedAs("non-ascii char broken in output")
          .contains("ошибка");
      }
    });
  }


  /**
   * Raising SkipTest on class setup should not lead to KeyError
   */
  @Test
  public void testSkipInSetup() {
    runner.get().run(new PyUnitTestProcessWithConsoleTestTask("testRunner/env/unit/skipInSetup", "test_test.py") {


      @Override
      protected void checkTestResults(@NotNull final PyUnitTestProcessRunner runner,
                                      @NotNull final String stdout,
                                      @NotNull final String stderr,
                                      @NotNull final String all, int exitCode) {
        assertEquals("""
                       Test tree:
                       [root](~)
                       .test_test(~)
                       ..TestSimple(~)
                       ...setUpClass(~)
                       ..TestSubSimple(~)
                       ...setUpClass(~)
                       """,
                     runner.getFormattedTestTree(), "Output tree broken for skipped exception thrown in setup method");
      }
    });
  }


  /**
   * Make sure test rerun works when pattern is enabled (PY-23416)
   */
  @Test
  public void testPatternRerun() {
    runner.get().run(new PyUnitTestProcessWithConsoleTestTask("testRunner/env/unit/patternRerun", ".") {

      @NotNull
      @Override
      protected PyUnitTestProcessRunner createProcessRunner() {
        // Full pass is required because it is folder
        return new PyUnitTestProcessRunner(toFullPath(getMyScriptName()), 2) {
          @Override
          protected void configurationCreatedAndWillLaunch(@NotNull final PyUnitTestConfiguration configuration)
            throws IOException {
            super.configurationCreatedAndWillLaunch(configuration);
            configuration.setPattern("test*");
          }
        };
      }

      @Override
      protected void checkTestResults(@NotNull final PyUnitTestProcessRunner runner,
                                      @NotNull final String stdout,
                                      @NotNull final String stderr,
                                      @NotNull final String all, int exitCode) {
        if (runner.getCurrentRerunStep() == 0) {
          assertEquals(2, runner.getAllTestsCount(), stderr);
        }
        else {
          assertEquals(1, runner.getAllTestsCount(), stderr);
        }
      }
    });
  }

  @Test
  public void testRerunSubfolder() {
    runner.get().run(new RerunSubfolderTask<PyUnitTestProcessRunner>(1) {
      @NotNull
      @Override
      protected PyUnitTestProcessRunner createProcessRunner() {
        return new PyUnitTestProcessRunner(".", 1) {
          @Override
          protected void configurationCreatedAndWillLaunch(@NotNull PyUnitTestConfiguration configuration) throws IOException {
            super.configurationCreatedAndWillLaunch(configuration);
            // Unittest can't find tests in folders with out of init.py, even in py2k, so we set working dir explicitly
            configuration.setWorkingDirectory(toFullPath("tests"));
          }
        };
      }
    });
  }


  // PY-24407
  @Test
  public void testWorkingDirectoryIsModuleRootWithRelativeImport() {
    runner.get().run(new CreateConfigurationTestTask<>(PythonTestConfigurationType.getInstance().getUnitTestFactory().getName(),
                                                    PyUnitTestConfiguration.class) {
      @NotNull
      @Override
      protected List<PsiElement> getPsiElementsToRightClickOn() {
        myFixture.configureByFile("testRelativeImport/src/tests/test_no_relative.py");
        final PyFunction noRelativeImportFun = myFixture.findElementByText("test_no_relative", PyFunction.class);
        assert noRelativeImportFun != null;

        myFixture.configureByFile("testRelativeImport/src/tests/test_relative.py");
        final PyFunction relativeImportFun = myFixture.findElementByText("test_relative", PyFunction.class);
        assert relativeImportFun != null;


        return Arrays.asList(relativeImportFun, noRelativeImportFun);
      }

      @Override
      protected void checkConfiguration(@NotNull PyUnitTestConfiguration configuration, @NotNull PsiElement elementToRightClickOn) {
        super.checkConfiguration(configuration, elementToRightClickOn);
        final String moduleRoot = FileUtil.toSystemIndependentName(myFixture.getTempDirPath());
        final PyFunction function = (PyFunction)elementToRightClickOn;
        if (function.getName().equals("test_relative")) {
          assertThat(configuration.getWorkingDirectory())
            .describedAs("Wrong dir  for relative import")
            .isEqualTo(moduleRoot);
          assertEquals("testRelativeImport.src.tests.test_relative.ModuleTest.test_relative", configuration.getTarget().getTarget(), "Bad target");
        }
        else if (function.getName().equals("test_no_relative")) {
          assertThat(configuration.getWorkingDirectory())
            .describedAs("Wrong dir for non relative import")
            .isEqualTo(moduleRoot);
          assertEquals("testRelativeImport.src.tests.test_no_relative.ModuleTest.test_no_relative", configuration.getTarget().getTarget(), "Bad target");
        }
        else {
          throw new AssertionError("Unexpected function " + function.getName());
        }
      }
    });
  }

  /**
   * Checks tests are resolved when launched from subfolder
   */
  @Test
  public void testTestsInSubFolderResolvable() {
    runner.get().run(
      new PyTestsInSubFolderRunner<PyUnitTestProcessRunner>("test_metheggs", "test_first") {
        @NotNull
        @Override
        protected PyUnitTestProcessRunner createProcessRunner() {
          return new PyUnitTestProcessRunner(toFullPath("tests"), 0) {
            @Override
            protected void configurationCreatedAndWillLaunch(@NotNull PyUnitTestConfiguration configuration) throws IOException {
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
      new PyTestsOutputRunner<PyUnitTestProcessRunner>("test_metheggs", "test_first") {
        @NotNull
        @Override
        protected PyUnitTestProcessRunner createProcessRunner() {
          return new PyUnitTestProcessRunner(toFullPath("tests"), 0) {
            @Override
            protected void configurationCreatedAndWillLaunch(@NotNull PyUnitTestConfiguration configuration) throws IOException {
              super.configurationCreatedAndWillLaunch(configuration);
              configuration.setWorkingDirectory(getWorkingFolderForScript());
            }
          };
        }
      });
  }


  /**
   * Checks <a href="https://docs.python.org/2/library/unittest.html#load-tests-protocol">Load test protocol</a>
   */
  @Test
  public void testLoadProtocol() {
    runner.get().run(new PyUnitTestProcessWithConsoleTestTask("/testRunner/env/unit", "test_load_protocol.py") {
      @Override
      public boolean isLanguageLevelSupported(@NotNull final LanguageLevel level) {
        // "load_protocol" does not exist before 2.7
        return level.compareTo(LanguageLevel.PYTHON26) > 0;
      }

      @Override
      protected void checkTestResults(@NotNull final PyUnitTestProcessRunner runner,
                                      @NotNull final String stdout,
                                      @NotNull final String stderr,
                                      @NotNull final String all, int exitCode) {
        assertEquals(3, runner.getPassedTestsCount(), "bad num of passed tests: unittest load protocol failed to find tests?");
        runner.assertAllTestsPassed();
      }
    });
  }

  /**
   * Ensures pattern is supported
   */
  @Test
  public void testUTRunnerByPattern() {
    runner.get().run(
      new PyUnitTestProcessWithConsoleTestTask("/testRunner/env/unit", PyUnitTestProcessRunner.TEST_PATTERN_PREFIX + "*pattern.py") {


        @Override
        protected void checkTestResults(@NotNull final PyUnitTestProcessRunner runner,
                                        @NotNull final String stdout,
                                        @NotNull final String stderr,
                                        @NotNull final String all, int exitCode) {
          assertEquals(4, runner.getAllTestsCount(), runner.getFormattedTestTree());
          assertEquals(2, runner.getPassedTestsCount(), runner.getFormattedTestTree());
          assertEquals(2, runner.getFailedTestsCount(), runner.getFormattedTestTree());
        }
      });
  }

  @Test
  public void testMethod() {
    runner.get().run(new PyUnitTestProcessWithConsoleTestTask("/testRunner/env/unit",
                                                           TEST_TARGET_PREFIX +
                                                           "test_file.GoodTest.test_passes") {

      @Override
      protected void checkTestResults(@NotNull final PyUnitTestProcessRunner runner,
                                      @NotNull final String stdout,
                                      @NotNull final String stderr,
                                      @NotNull final String all, int exitCode) {
        assertEquals(1, runner.getAllTestsCount());
        assertEquals(1, runner.getPassedTestsCount());
      }
    });
  }

  @Test
  public void testRelativeImports() {
    runner.get().run(new PyUnitTestProcessWithConsoleTestTask("/testRunner/env/unit/relativeImports",
                                                           PyUnitTestProcessRunner.TEST_PATTERN_PREFIX + "test_imps.py") {
      @Override
      protected void checkTestResults(@NotNull final PyUnitTestProcessRunner runner,
                                      @NotNull final String stdout,
                                      @NotNull final String stderr,
                                      @NotNull final String all, int exitCode) {
        assertEquals(1, runner.getAllTestsCount(), runner.getFormattedTestTree());
        assertEquals(1, runner.getPassedTestsCount(), runner.getFormattedTestTree());
      }
    });
  }


  @Test
  public void testConfigurationProducerOnDirectory() {
    runner.get().run(
      new CreateConfigurationByFileTask.CreateConfigurationTestAndRenameFolderTask<>(
        PythonTestConfigurationType.getInstance().getUnitTestFactory().getName(),
        PyUnitTestConfiguration.class));
  }


  @Test
  public void testConfigurationProducer() {
    runner.get().run(
      new CreateConfigurationByFileTask<>(new PyUnitTestFactory(PythonTestConfigurationType.getInstance()).getName(), PyUnitTestConfiguration.class));
  }

  /**
   * Ensures newly created configuration inherits working dir from default if set
   */
  @Test
  public void testConfigurationProducerObeysDefaultDir() {
    runner.get().run(
      new CreateConfigurationByFileTask<>(new PyUnitTestFactory(PythonTestConfigurationType.getInstance()).getName(),
                                          PyUnitTestConfiguration.class) {
        private static final String SOME_RANDOM_DIR = "//some/random/ddir";

        @Override
        public void runTestOn(@NotNull final String sdkHome, @Nullable PythonInterpreter interpreter) throws InvalidSdkException {
          // Set default working directory to some random location before actual exection
          final PyUnitTestConfiguration templateConfiguration = getTemplateConfiguration(new PyUnitTestFactory(PythonTestConfigurationType.getInstance()));
          templateConfiguration.setWorkingDirectory(SOME_RANDOM_DIR);
          super.runTestOn(sdkHome, interpreter);
          templateConfiguration.setWorkingDirectory("");
        }

        @Override
        protected void checkConfiguration(@NotNull final PyUnitTestConfiguration configuration,
                                          @NotNull final PsiElement elementToRightClickOn) {
          super.checkConfiguration(configuration, elementToRightClickOn);
          assertEquals(SOME_RANDOM_DIR, configuration.getWorkingDirectorySafe(),
                       "UnitTest does not obey default working directory");
        }
      }
    );
  }


  /**
   * Deletes all files in temp. folder
   */
  private static void deleteAllTestFiles(@NotNull final CodeInsightTestFixture fixture) {
    ApplicationManager.getApplication().runWriteAction(() -> {
      final VirtualFile testRoot = fixture.getTempDirFixture().getFile(".");
      assert testRoot != null : "No temp path?";
      try {
        for (final VirtualFile child : testRoot.getChildren()) {
          child.delete(null);
        }
      }
      catch (final IOException e) {
        throw new AssertionError(String.format("Failed to delete files in  %s : %s", testRoot, e));
      }
    });
  }
}
