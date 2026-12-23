package com.jetbrains.env.python.testing;

import com.intellij.openapi.util.io.FileUtil;
import com.intellij.python.sdk.backend.PythonInterpreter;
import java.util.Objects;
import com.jetbrains.python.packaging.PyPackage;
import com.intellij.python.sdk.backend.PythonInterpreterTestSupportKt;
import com.jetbrains.env.PyEnvTestPackages;
import com.intellij.execution.ExecutionException;
import com.intellij.execution.RunManager;
import com.intellij.execution.testframework.AbstractTestProxy;
import com.intellij.execution.testframework.TestConsoleProperties;
import com.intellij.execution.testframework.sm.runner.states.TestStateInfo;
import com.intellij.execution.testframework.sm.runner.ui.SMTRunnerConsoleView;
import com.intellij.execution.ui.RunContentDescriptor;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.LogicalPosition;
import com.intellij.openapi.options.ConfigurationException;
import com.intellij.openapi.projectRoots.Sdk;
import com.intellij.openapi.roots.ModifiableRootModel;
import com.intellij.openapi.roots.ModuleRootManager;
import com.intellij.openapi.ui.TextFieldWithBrowseButton;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.testFramework.EditorTestUtil;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.PathUtil;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.python.junit5Tests.framework.env.PyEnvTestCase;
import com.intellij.python.junit5Tests.framework.env.TestOnEnvironments;
import com.jetbrains.env.PyExecutionFixtureTestTask;
import com.jetbrains.env.PyProcessWithConsoleTestTask;
import com.jetbrains.env.PyTaskRunner;
import com.jetbrains.env.python.testing.CreateConfigurationTestTask.PyConfigurationValidationTask;
import com.jetbrains.env.ut.PyTestTestProcessRunner;
import com.jetbrains.python.PyBundle;
import com.intellij.python.requirements.parser.PyRequirementParser;
import com.jetbrains.python.psi.PyFile;
import com.jetbrains.python.psi.PyFunction;
import com.jetbrains.python.run.targetBasedConfiguration.PyRunTargetVariant;
import com.jetbrains.python.sdk.InvalidSdkException;
import com.jetbrains.python.testing.ConfigurationTarget;
import com.jetbrains.python.testing.PyAbstractTestConfiguration;
import com.jetbrains.python.testing.PyAbstractTestFactory;
import com.jetbrains.python.testing.PyTestConfiguration;
import com.jetbrains.python.testing.PyTestFactory;
import com.jetbrains.python.testing.PyTestFixtureAndParametrizedTestUtil;
import com.jetbrains.python.testing.PyTestTargetChooserFragment;
import com.jetbrains.python.testing.PythonTestConfigurationType;
import com.jetbrains.python.testing.TestRunnerService;
import com.jetbrains.python.testing.autoDetectTests.PyAutoDetectTestConfiguration;
import com.jetbrains.python.tools.sdkTools.SdkCreationType;
import org.assertj.core.api.Assertions;
import org.jdom.Element;
import org.jdom.JDOMException;
import org.jdom.input.SAXBuilder;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Disabled;

import java.awt.Rectangle;
import java.io.IOException;
import java.io.StringReader;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.Charset;
import java.util.Collections;
import java.util.List;
import java.util.function.Predicate;

import static com.intellij.execution.testframework.sm.runner.ui.MockPrinter.fillPrinter;
import static com.intellij.python.test.env.common.PredefinedPyEnvironments.VENV_3_12;
import static com.intellij.python.test.env.common.PredefinedPyEnvironments.VENV_3_12_DJANGO;
import static com.intellij.python.test.env.common.PredefinedPyEnvironments.VENV_3_8_FULL;
import static com.intellij.python.test.env.common.PredefinedPyEnvironments.VENV_3_9;
import static com.jetbrains.env.PyTaskRunnerFixtureKt.pyTaskRunnerFixture;
import static com.jetbrains.env.ut.PyScriptTestProcessRunner.TEST_TARGET_PREFIX;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * User : catherine
 */
@PyEnvTestCase
public final class PythonPyTestingTest {
  /**
   * PyCharm hides the output of a passed test by default.
   */
  private static final String SHOW_PASSED_OUTPUT = "-o skippassedoutput=false";
  private static final String SCROLL_FAILURE_MESSAGE = "terminal should show this failure at bottom";

  private final TestFixture<PyTaskRunner> runner = pyTaskRunnerFixture();

  /**
   * Runs a test on the environments with {@code pytest}, one environment for each Python version.
   */
  @TestOnEnvironments(envs = {VENV_3_8_FULL, VENV_3_9, VENV_3_12_DJANGO})
  @Retention(RetentionPolicy.RUNTIME)
  @Target(ElementType.METHOD)
  private @interface OnPytestEnvironments {
  }

  // Ensures setup/teardown does not break anything
  @OnPytestEnvironments
  public void testSetupTearDown() {
    runner.get().run(new SetupTearDownTestTask<PyTestTestProcessRunner>() {
      @NotNull
      @Override
      protected PyTestTestProcessRunner createProcessRunner() {
        return new PyTestTestProcessRunner("test_test.py", 1);
      }
    });
  }

  /**
   * assertEquals from TestCase launched by pytest
   */
  @OnPytestEnvironments
  public void testDiffUnit() {
    runner.get().run(new PyProcessWithConsoleTestTask<PyTestTestProcessRunner>("/testRunner/env/pytest/diff_unit", SdkCreationType.EMPTY_SDK) {

      @NotNull
      @Override
      protected PyTestTestProcessRunner createProcessRunner() {
        return new PyTestTestProcessRunner("test_diff.py", 1);
      }

      @Override
      protected void checkTestResults(@NotNull final PyTestTestProcessRunner runner,
                                      @NotNull final String stdout,
                                      @NotNull final String stderr,
                                      @NotNull final String all,
                                      int exitCode) {

        var consoleText = runner.getAllConsoleText();
        assertThat(consoleText).describedAs("No diff").contains("Expected :'A'", "Actual   :'B'", "<Click to see difference>");
        assertThat(consoleText).describedAs("Wrong line").contains("test_diff.py:7:");
      }
    });
  }


  @OnPytestEnvironments
  public void testExit() {
    runner.get().run(new PyProcessWithConsoleTestTask<PyTestTestProcessRunner>("/testRunner/env/pytest/exit", SdkCreationType.EMPTY_SDK) {

      @NotNull
      @Override
      protected PyTestTestProcessRunner createProcessRunner() {
        var runner = new PyTestTestProcessRunner("test_test.py", 0);
        runner.setSkipExitCodeAssertion(true);
        return runner;
      }

      @Override
      protected void checkTestResults(@NotNull final PyTestTestProcessRunner runner,
                                      @NotNull final String stdout,
                                      @NotNull final String stderr,
                                      @NotNull final String all,
                                      int exitCode) {

        assertEquals("""
          Test tree:
          [root](~)
          .test_test(~)
          ..test_(~)
          """, runner.getFormattedTestTree(), "Test must be skipped");
      }
    });
  }

  @OnPytestEnvironments
  public void testDiff() {
    runner.get().run(new PyProcessWithConsoleTestTask<PyTestTestProcessRunner>("/testRunner/env/pytest/diff", SdkCreationType.EMPTY_SDK) {

      @NotNull
      @Override
      protected PyTestTestProcessRunner createProcessRunner() {
        return new PyTestTestProcessRunner("test_diff.py", 1);
      }

      @Override
      protected void checkTestResults(@NotNull final PyTestTestProcessRunner runner,
                                      @NotNull final String stdout,
                                      @NotNull final String stderr,
                                      @NotNull final String all,
                                      int exitCode) {

        final String expectedConsoleText = """
          Expected :'expected'
          Actual   :'actual'
          <Click to see difference>""";
        assertThat(runner.getAllConsoleText()).describedAs("No diff").contains(expectedConsoleText);
      }
    });
  }

  /**
   * Provides existing .xml and checks that configuration is able to parse it
   */
  @OnPytestEnvironments
  public void testDeserialization() {
    runner.get().run(new PyExecutionFixtureTestTask("testRunner/env/pytest/config/") {
      @Override
      public void runTestOn(@NotNull String sdkHome, @Nullable PythonInterpreter interpreter) throws Exception {
        final PyTestConfiguration configuration = configureByFile("MyConfig.xml");
        assertEquals(new ConfigurationTarget("foo.py", PyRunTargetVariant.PATH), configuration.getTarget(), "Wrong target type");
        assertEquals("keywords", configuration.getKeywords(), "Wrong keywords");
        assertEquals("--additional-args", configuration.getAdditionalArguments(), "Wrong arguments");


        final PyTestConfiguration configurationWithCustom = configureByFile("MyConfigWithCustom.xml");
        assertEquals(new ConfigurationTarget("spam", PyRunTargetVariant.CUSTOM), configurationWithCustom.getTarget(), "Wrong target type");
        assertEquals("keywords", configurationWithCustom.getKeywords(), "Wrong keywords");
        assertEquals("--additional-args", configurationWithCustom.getAdditionalArguments(), "Wrong arguments");
      }

      @NotNull
      private PyTestConfiguration configureByFile(@NotNull final String path) throws IOException, JDOMException {
        final VirtualFile file = myFixture.getTempDirFixture().getFile(path);
        assert file != null : "No config found";

        final SAXBuilder builder = new SAXBuilder();
        final CharBuffer data = Charset.defaultCharset().decode(ByteBuffer.wrap(file.contentsToByteArray()));
        final Element element = builder.build(new StringReader(data.toString())).getRootElement();

        final PyTestConfiguration configuration =
          new PyTestConfiguration(myFixture.getProject(), new PyTestFactory(PythonTestConfigurationType.getInstance()));
        configuration.readExternal(element);
        return configuration;
      }
    });
  }

  /**
   * Ensures that python target pointing to module works correctly
   */
  @OnPytestEnvironments
  public void testRunModuleAsFile() {
    runner.get().run(new RunModuleAsFileTask<PyTestTestProcessRunner>() {
      @NotNull
      @Override
      protected PyTestTestProcessRunner createProcessRunner() {
        return new PyTestTestProcessRunner(TARGET, 0);
      }
    });
  }


  @OnPytestEnvironments
  public void testRerunSubfolder() {
    runner.get().run(new RerunSubfolderTask<PyTestTestProcessRunner>(2) {
      @NotNull
      @Override
      protected PyTestTestProcessRunner createProcessRunner() {
        return new PyTestTestProcessRunner(".", 1);
      }
    });
  }

  @OnPytestEnvironments //messages registered 2 times when launched with testdir plugin, should be fixed separately
  public void testTestDirFixture() {
    runner.get().run(new PyProcessWithConsoleTestTask<PyTestTestProcessRunner>("/testRunner/env/pytest/testdir", SdkCreationType.EMPTY_SDK) {

      @NotNull
      @Override
      protected PyTestTestProcessRunner createProcessRunner() {
        return new PyTestTestProcessRunner("test_foo.py", 0);
      }

      @Override
      protected void checkTestResults(@NotNull final PyTestTestProcessRunner runner,
                                      @NotNull final String stdout,
                                      @NotNull final String stderr,
                                      @NotNull final String all,
                                      int exitCode) {

        assertEquals(1, runner.getAllTestsCount(), stderr);
        assertEquals(1, runner.getPassedTestsCount(), stderr);
      }
    });
  }

  /**
   * Test name must be reported as meta info to be used as parameter for for parametrized tests
   */
  @OnPytestEnvironments
  public void testMetaInfoForMethod() {
    runner.get().run(new PyProcessWithConsoleTestTask<PyTestTestProcessRunner>("/testRunner/env/pytest/", SdkCreationType.EMPTY_SDK) {

      @NotNull
      @Override
      protected PyTestTestProcessRunner createProcessRunner() {
        return new PyTestTestProcessRunner("test_with_method.py", 0);
      }

      @Override
      protected void checkTestResults(@NotNull final PyTestTestProcessRunner runner,
                                      @NotNull final String stdout,
                                      @NotNull final String stderr,
                                      @NotNull final String all,
                                      int exitCode) {

        final String testName = "test_method";
        final AbstractTestProxy method = runner.findTestByName(testName);
        assert method != null : "Method not reported";
        assertEquals(testName, method.getMetainfo(), "Meta info must be test name");
      }
    });
  }


  @OnPytestEnvironments
  public void testParametrized() {
    runner.get().run(
      new PyProcessWithConsoleTestTask<PyTestTestProcessRunner>("/testRunner/env/pytest/parametrized", SdkCreationType.EMPTY_SDK) {

        @NotNull
        @Override
        protected PyTestTestProcessRunner createProcessRunner() {
          return new PyTestTestProcessRunner("test_pytest_parametrized.py", 1);
        }

        @Override
        protected void checkTestResults(@NotNull final PyTestTestProcessRunner runner,
                                        @NotNull final String stdout,
                                        @NotNull final String stderr,
                                        @NotNull final String all,
                                        int exitCode) {
          assertEquals("Test tree:\n" +
                       "[root](-)\n" +
                       ".test_pytest_parametrized(-)\n" +
                       "..test_eval(-)\n" +
                       "...(three_plus file-8)(-)\n" +
                       ((runner.getCurrentRerunStep() == 0) ? "...((2)+(4)-6)(+)\n" : "") +
                       "...( six times nine_-42)(-)\n", runner.getFormattedTestTree(), "Parametrized test produced bad tree");
        }
      });
  }

  /**
   * Ensure that testName[param] is only launched for parametrized test if param provided
   */
  @OnPytestEnvironments
  public void testParametrizedRunByParameter() {
    runner.get().run(
      new PyProcessWithConsoleTestTask<PyTestTestProcessRunner>("/testRunner/env/pytest/parametrized", SdkCreationType.EMPTY_SDK) {

        @NotNull
        @Override
        protected PyTestTestProcessRunner createProcessRunner() {
          return new PyTestTestProcessRunner("test_pytest_parametrized.py", 1) {
            @Override
            protected void configurationCreatedAndWillLaunch(@NotNull PyTestConfiguration configuration) throws IOException {
              super.configurationCreatedAndWillLaunch(configuration);
              configuration.getTarget().setTarget("test_pytest_parametrized.test_eval");
              configuration.getTarget().setTargetType(PyRunTargetVariant.PYTHON);
              if (isPyTestVersionAtLeast(configuration, "7.0.0")) {
                // Since 7.0.0 we need to provide argument for debug
                configuration.setAdditionalArguments("--debug log.txt");
              }
              else {
                configuration.setAdditionalArguments("--debug");
              }
              configuration.setMetaInfo("test_eval[three.plus file-8]");
            }
          };
        }

        @Override
        protected void checkTestResults(@NotNull final PyTestTestProcessRunner runner,
                                        @NotNull final String stdout,
                                        @NotNull final String stderr,
                                        @NotNull final String all,
                                        int exitCode) {
          assertEquals("""
            Test tree:
            [root](-)
            .test_pytest_parametrized(-)
            ..test_eval(-)
            ...(three_plus file-8)(-)
            """, runner.getFormattedTestTree(), "Only one test should be launched");
        }
      });
  }

  private static boolean isPyTestVersionAtLeast(@NotNull PyTestConfiguration configuration, @NotNull String version) {
    var interpreter = Objects.requireNonNull(configuration.getPythonInterpreter());
    var pytest = PyEnvTestPackages.reloadInstalledPackages(configuration.getProject(), interpreter).stream()
      .filter(pkg -> pkg.getName().equalsIgnoreCase("pytest"))
      .findFirst()
      .orElseThrow();
    return new PyPackage(pytest.getName(), pytest.getVersion()).matches(PyRequirementParser.fromLine("pytest>=" + version));
  }


  /**
   * See https://github.com/JetBrains/teamcity-messages/issues/131
   */
  @OnPytestEnvironments
  public void testTestNameBeforeTestStarted() {
    runner.get().run(new PyProcessWithConsoleTestTask<PyTestTestProcessRunner>("/testRunner/env/pytest/testNameBeforeTestStarted",
                                                                            SdkCreationType.EMPTY_SDK) {

      @NotNull
      @Override
      protected PyTestTestProcessRunner createProcessRunner() {
        return new PyTestTestProcessRunner("test_test.py", 0);
      }

      @Override
      protected void checkTestResults(@NotNull final PyTestTestProcessRunner runner,
                                      @NotNull final String stdout,
                                      @NotNull final String stderr,
                                      @NotNull final String all,
                                      int exitCode) {
        assertEquals("""
          Test tree:
          [root](+)
          .test_test(+)
          ..SampleTest1(+)
          ...test_sample_1(+)
          ...test_sample_2(+)
          ...test_sample_3(+)
          ...test_sample_4(+)
          ..SampleTest2(+)
          ...test_sample_5(+)
          ...test_sample_6(+)
          ...test_sample_7(+)
          ...test_sample_8(+)
          """, runner.getFormattedTestTree(), "Test name before message broke output");
      }
    });
  }


  /**
   * Each node must contain "raise Exception" only once and no "Assertion Failed" message
   */
  @TestOnEnvironments(envs = {VENV_3_8_FULL, VENV_3_9, VENV_3_12})
  public void testAssertionFailedNotDuplicated() {
    runner.get().run(
      new PyProcessWithConsoleTestTask<PyTestTestProcessRunner>("/testRunner/env/pytest/fail_tree/", SdkCreationType.EMPTY_SDK) {

        @NotNull
        @Override
        protected PyTestTestProcessRunner createProcessRunner() {
          return new PyTestTestProcessRunner(TEST_TARGET_PREFIX + "test_test", 0);
        }

        @Override
        protected void checkTestResults(@NotNull final PyTestTestProcessRunner runner,
                                        @NotNull final String stdout,
                                        @NotNull final String stderr,
                                        @NotNull final String all,
                                        final int exitCode) {
          var assertionFailedMessage = TestStateInfo.Magnitude.FAILED_INDEX.getTitle();
          var errorMessage = "raise Exception";

          var tests = new AbstractTestProxy[]{runner.getTestProxy(), runner.findTestByName("TestTest"), runner.findTestByName("test_test")};
          for (var testText : ContainerUtil.map(tests, o -> fillPrinter(o).getAllOut())) {
            assertThat(testText).describedAs("Redundant error message").doesNotContain(assertionFailedMessage);
            assertThat(testText).describedAs("No required error message").contains(errorMessage);
            assertEquals(2, testText.split(errorMessage).length, "Wrong number of real error messages");
          }
        }
      });
  }

  @OnPytestEnvironments
  public void testKeywords() {
    runner.get().run(new PyProcessWithConsoleTestTask<PyTestTestProcessRunner>("/testRunner/env/pytest/keywords", SdkCreationType.EMPTY_SDK) {

      @NotNull
      @Override
      protected PyTestTestProcessRunner createProcessRunner() {
        return new PyTestTestProcessRunner("test_test.py", 0) {
          @Override
          protected void configurationCreatedAndWillLaunch(@NotNull final PyTestConfiguration configuration) throws IOException {
            super.configurationCreatedAndWillLaunch(configuration);
            configuration.setKeywords("not spam");
          }
        };
      }

      @Override
      protected void checkTestResults(@NotNull final PyTestTestProcessRunner runner,
                                      @NotNull final String stdout,
                                      @NotNull final String stderr,
                                      @NotNull final String all,
                                      final int exitCode) {
        assertEquals("""
                       Test tree:
                       [root](+)
                       .test_test(+)
                       ..test_eggs(+)
                       """, runner.getFormattedTestTree());
        assertEquals(0, exitCode);
      }
    });
  }

  @OnPytestEnvironments
  public void testKeywordsIgnoredInCustom() {
    runTestWithJunkKeywords(true);
  }

  @OnPytestEnvironments
  public void testTestEmptySuite() {
    runTestWithJunkKeywords(false);
  }

  private void runTestWithJunkKeywords(boolean useCustomMode) {
    runner.get().run(new PyProcessWithConsoleTestTask<PyTestTestProcessRunner>("/testRunner/env/pytest/testNameBeforeTestStarted",
                                                                            SdkCreationType.EMPTY_SDK) {

      @NotNull
      @Override
      protected PyTestTestProcessRunner createProcessRunner() {
        return new PyTestTestProcessRunner("test_test.py", 0) {
          @Override
          protected void configurationCreatedAndWillLaunch(@NotNull final PyTestConfiguration configuration) throws IOException {
            super.configurationCreatedAndWillLaunch(configuration);
            configuration.setKeywords("asdasdasd");
            if (useCustomMode) {
              configuration.getTarget().setTargetType(PyRunTargetVariant.CUSTOM);
            }
          }
        };
      }

      @Override
      protected void checkTestResults(@NotNull final PyTestTestProcessRunner runner,
                                      @NotNull final String stdout,
                                      @NotNull final String stderr,
                                      @NotNull final String all,
                                      final int exitCode) {
        if (useCustomMode) {
          assertEquals("""
            Test tree:
            [root](+)
            .test_test(+)
            ..SampleTest1(+)
            ...test_sample_1(+)
            ...test_sample_2(+)
            ...test_sample_3(+)
            ...test_sample_4(+)
            ..SampleTest2(+)
            ...test_sample_5(+)
            ...test_sample_6(+)
            ...test_sample_7(+)
            ...test_sample_8(+)
            """, runner.getFormattedTestTree(), "Wrong test launched");
          runner.getFormattedTestTree();
        }
        else {
          assertEquals(PyBundle.message("runcfg.tests.empty_suite"),
                       runner.getTestProxy().getPresentation(), "Wrong message for empty suite");
          assertEquals("""
            Test tree:
            [root](-)
            """, runner.getFormattedTestTree(), "Wrong empty suite tree");
        }
      }
    });
  }


  @TestOnEnvironments(envs = {VENV_3_8_FULL, VENV_3_9})
  public void testParallelWithSetup() {
    runner.get().run(new PyProcessWithConsoleTestTask<PyTestTestProcessRunner>("/testRunner/env/pytest/parallel", SdkCreationType.EMPTY_SDK) {

      @NotNull
      @Override
      protected PyTestTestProcessRunner createProcessRunner() {
        return new PyTestTestProcessRunner("test_parallel.py", 0) {
          @Override
          protected void configurationCreatedAndWillLaunch(@NotNull PyTestConfiguration configuration) throws IOException {
            super.configurationCreatedAndWillLaunch(configuration);
            configuration.setAdditionalArguments("-n 4");
          }
        };
      }

      @Override
      protected void checkTestResults(@NotNull PyTestTestProcessRunner runner,
                                      @NotNull String stdout,
                                      @NotNull String stderr,
                                      @NotNull String all,
                                      int exitCode) {
        assertThat(all).describedAs("xdist not launched?").containsPattern("gw\\d");
        assertEquals("""
                       Test tree:
                       [root](+)
                       .test_parallel(+)
                       ..ExampleTestCase(+)
                       ...test_example(+)
                       """,
                     runner.getFormattedTestTree());
      }
    });
  }

  // Ensure test survives patched strftime
  @OnPytestEnvironments
  public void testMonkeyPatch() {
    runner.get().run(
      new PyProcessWithConsoleTestTask<PyTestTestProcessRunner>("/testRunner/env/pytest/monkeyPatch", SdkCreationType.EMPTY_SDK) {

        @NotNull
        @Override
        protected PyTestTestProcessRunner createProcessRunner() {
          return new PyTestTestProcessRunner("test_test.py", 0);
        }

        @Override
        protected void checkTestResults(@NotNull PyTestTestProcessRunner runner,
                                        @NotNull String stdout,
                                        @NotNull String stderr,
                                        @NotNull String all,
                                        int exitCode) {
          assertEquals(1, runner.getPassedTestsCount(), "Monkeypatch broke the test: " + stderr);
        }
      });
  }

  // Ensure slow test is not run when -m "not slow" is provided
  @OnPytestEnvironments
  public void testMarkerWithSpaces() {
    runner.get().run(
      new PyProcessWithConsoleTestTask<PyTestTestProcessRunner>("/testRunner/env/pytest/test_with_markers", SdkCreationType.EMPTY_SDK) {

        @NotNull
        @Override
        protected PyTestTestProcessRunner createProcessRunner() {
          return new PyTestTestProcessRunner("test_with_markers.py", 0) {
            @Override
            protected void configurationCreatedAndWillLaunch(@NotNull PyTestConfiguration configuration) throws IOException {
              super.configurationCreatedAndWillLaunch(configuration);
              configuration.setAdditionalArguments("-m 'not slow'");
            }
          };
        }


        @Override
        protected void checkTestResults(@NotNull PyTestTestProcessRunner runner,
                                        @NotNull String stdout,
                                        @NotNull String stderr,
                                        @NotNull String all,
                                        int exitCode) {
          assertEquals("""
                         Test tree:
                         [root](+)
                         .test_with_markers(+)
                         ..test_fast(+)
                         """,
                       runner.getFormattedTestTree(), "Marker support broken");
        }
      });
  }


  /**
   * New configuration should have the explicit test root set as its working dir
   */
  @OnPytestEnvironments
  public void testTestRootIsWorkDirOnNewConfig() {
    runner.get().run(new CreateConfigurationTestTask<>(getFrameworkId(), PyTestConfiguration.class) {
      @Override
      public void runTestOn(@NotNull String sdkHome, @Nullable PythonInterpreter interpreter) throws InvalidSdkException {
        markFolderAsTestRoot("test_with_src/foo/src");
        super.runTestOn(sdkHome, interpreter);
      }

      @NotNull
      @Override
      protected List<PsiElement> getPsiElementsToRightClickOn() {
        myFixture.configureByFile("test_with_src/foo/src/test_test.py");
        final PyFunction test = myFixture.findElementByText("test_test", PyFunction.class);
        assert test != null;
        return Collections.singletonList(test);
      }

      @Override
      protected void checkConfiguration(@NotNull PyTestConfiguration configuration, @NotNull PsiElement elementToRightClickOn) {
        super.checkConfiguration(configuration, elementToRightClickOn);
        assertThat(configuration.getWorkingDirectory()).describedAs("Wrong configuration directory set on new config").endsWith("src");
      }
    });
  }

  /**
   * New configuration should have the module root as the working directory in the absence of an explicit test root
   */
  @OnPytestEnvironments
  public void testWorkDirIsModuleRoot() {
    runner.get().run(new CreateConfigurationTestTask<>(getFrameworkId(), PyTestConfiguration.class) {
      @NotNull
      @Override
      protected List<PsiElement> getPsiElementsToRightClickOn() {
        myFixture.configureByFile("conftest_in_parent_dir/tests/subdir/test_test.py");
        final PyFunction test = myFixture.findElementByText("test_myfixture", PyFunction.class);
        assert test != null;
        return Collections.singletonList(test);
      }

      @Override
      protected void checkConfiguration(@NotNull PyTestConfiguration configuration, @NotNull PsiElement elementToRightClickOn) {
        super.checkConfiguration(configuration, elementToRightClickOn);
        final String moduleRoot = FileUtil.toSystemIndependentName(myFixture.getTempDirPath());
        assertEquals(moduleRoot, configuration.getWorkingDirectory(), "Wrong configuration directory set on new config");
      }
    });
  }

  /**
   * In case when workdir is not set we should use closest src
   */
  @OnPytestEnvironments
  public void testClosestSrcIsWorkDirDynamically() {
    runner.get().run(
      new PyProcessWithConsoleTestTask<PyTestTestProcessRunner>("/testRunner/env/createConfigurationTest/", SdkCreationType.EMPTY_SDK) {
        @NotNull
        @Override
        protected PyTestTestProcessRunner createProcessRunner() {
          return new PyTestTestProcessRunner(TEST_TARGET_PREFIX + "test_test.test_test", 0) {
            @Override
            protected void configurationCreatedAndWillLaunch(@NotNull PyTestConfiguration configuration) throws IOException {
              super.configurationCreatedAndWillLaunch(configuration);
              // Reset dir to check it is calculated correctly
              configuration.setWorkingDirectory(null);
              configureSrcFolder(myFixture);
              assertThat(configuration.getWorkingDirectorySafe()).describedAs("Wrong configuration directory calculated").endsWith("src");
            }
          };
        }


        @Override
        protected void checkTestResults(@NotNull final PyTestTestProcessRunner runner,
                                        @NotNull final String stdout,
                                        @NotNull final String stderr,
                                        @NotNull final String all,
                                        int exitCode) {
          assertEquals(1, runner.getPassedTestsCount(), "Failed to run test" + stderr);
        }
      });
  }

  //TODO: DOC
  private static void configureSrcFolder(@NotNull final CodeInsightTestFixture fixture) {
    final ModuleRootManager manager = ModuleRootManager.getInstance(fixture.getModule());
    final ModifiableRootModel model = manager.getModifiableModel();
    final VirtualFile srcToMark = fixture.getTempDirFixture().getFile("test_with_src/foo/src");
    assert srcToMark != null;
    model.addContentEntry(srcToMark);
    model.commit();
  }

  @OnPytestEnvironments
  public void testConfigurationProducer() {
    runner.get().run(new CreateConfigurationByFileTask<>(getFrameworkId(), PyTestConfiguration.class));
  }

  @TestOnEnvironments(envs = {VENV_3_8_FULL, VENV_3_9, VENV_3_12})
  public void testResolveQName() {
    runner.get().run(new CreateConfigurationTestTask.PyConfigurationCreationTask() {
      @NotNull
      @Override
      protected PyAbstractTestFactory<PyTestConfiguration> createFactory() {
        return new PyTestFactory(PythonTestConfigurationType.getInstance());
      }

      @Override
      public void runTestOn(@NotNull String sdkHome, @Nullable PythonInterpreter interpreter) {
        super.runTestOn(sdkHome, interpreter);
        myFixture.copyDirectoryToProject("testRunner/env/createConfigurationTest/configurationByContext/foo", "");
        final PyAbstractTestConfiguration configuration = getConfiguration();
        configuration.getTarget().setTargetType(PyRunTargetVariant.PYTHON);
        configuration.getTarget().setTarget("test_foo");
        configuration.setWorkingDirectory(myFixture.getTempDirPath());

        ReadAction.run(() -> assertThat(configuration.getTarget().asPsiElement(configuration))
          .describedAs("Failed to resolve qname")
          .isInstanceOf(PyFile.class));
      }
    });
  }

  @OnPytestEnvironments
  public void testMultipleCases() {
    runner.get().run(new CreateConfigurationMultipleCasesTask<>(getFrameworkId(), PyTestConfiguration.class) {
      @Override
      protected boolean configurationShouldBeProducedForElement(@NotNull final PsiElement element) {
        // The name of test-foo.py does not match the pytest file pattern
        final PsiFile file = element.getContainingFile();
        return file == null || !file.getName().equals("test-foo.py");
      }
    });
  }

  @OnPytestEnvironments
  public void testFileStartsWithDirName() {
    runner.get().run(new CreateConfigurationTestTask<>(getFrameworkId(), PyTestConfiguration.class) {
      private static final String FOLDER_NAME = "test";

      @Override
      public void runTestOn(@NotNull String sdkHome, @Nullable PythonInterpreter interpreter) throws InvalidSdkException {
        markFolderAsTestRoot(FOLDER_NAME);
        super.runTestOn(sdkHome, interpreter);
      }

      @Override
      protected void checkConfiguration(@NotNull final PyTestConfiguration configuration, @NotNull final PsiElement elementToRightClickOn) {
        assertEquals("test_test.TestFoo", configuration.getTarget().getTarget(), "Wrong target created");
      }

      @NotNull
      @Override
      protected List<PsiElement> getPsiElementsToRightClickOn() {
        var file = (PyFile)myFixture.configureByFile(FOLDER_NAME + "/test_test.py");
        var clazz = file.findTopLevelClass("TestFoo");
        assert clazz != null : "No test found";
        return Collections.singletonList(clazz);
      }
    });
  }

  /**
   * PY-49932
   */
  @OnPytestEnvironments
  public void testFilesSameName() {
    runner.get().run(new CreateConfigurationTestTask<>(getFrameworkId(), PyTestConfiguration.class) {
      private static final String FOLDER_NAME = "same_names";

      @Override
      public void runTestOn(@NotNull String sdkHome, @Nullable PythonInterpreter interpreter) throws InvalidSdkException {
        markFolderAsTestRoot(FOLDER_NAME);
        super.runTestOn(sdkHome, interpreter);
      }

      @Override
      protected void checkConfiguration(@NotNull final PyTestConfiguration configuration, @NotNull final PsiElement elementToRightClickOn) {
        assertEquals("true.test_something.test_test", configuration.getTarget().getTarget(), "Wrong target fore newly created element");
      }

      @NotNull
      @Override
      protected List<PsiElement> getPsiElementsToRightClickOn() {
        var file = (PyFile)myFixture.configureByFile(FOLDER_NAME + "/true/test_something.py");
        PyFunction test = file.findTopLevelFunction("test_test");
        assert test != null : "No test_test found";
        return Collections.singletonList(test);
      }
    });
  }

  /**
   * Create configuration by right click and check that same configuration is chosen when clicked on same element.
   * New one created in other case.
   */
  @OnPytestEnvironments
  public void testConfigurationByContext() {
    runner.get().run(new CreateConfigurationTestTask<>(getFrameworkId(), PyTestConfiguration.class) {
      @Override
      public void runTestOn(@NotNull String sdkHome, @Nullable PythonInterpreter interpreter) throws InvalidSdkException {
        markFolderAsTestRoot("configurationByContext/bar");
        markFolderAsTestRoot("configurationByContext/foo");
        super.runTestOn(sdkHome, interpreter);
      }

      @NotNull
      private PyFunction getFunction(@NotNull final String folder) {
        final PyFile file = (PyFile)myFixture.configureByFile(String.format("configurationByContext/%s/test_foo.py", folder));
        assert file != null;
        final PyFunction function = file.findTopLevelFunction("test_test");
        assert function != null;
        return function;
      }

      @Override
      protected void checkConfiguration(@NotNull final PyTestConfiguration configuration, @NotNull final PsiElement elementToRightClickOn) {


        PyFunction bar = getFunction("bar");
        final PyTestConfiguration sameConfig = createConfigurationByElement(bar, PyTestConfiguration.class);
        assertEquals(sameConfig, configuration, "Same element must provide same config");

        PyFunction foo = getFunction("foo");
        final PyTestConfiguration differentConfig = createConfigurationByElement(foo, PyTestConfiguration.class);
        //Although targets are same, working dirs are different
        assertEquals(configuration.getTarget(), differentConfig.getTarget(), "Targets must be the same");

        assertNotEquals(differentConfig, configuration, "Function from different folder must provide different config");

        try {
          // Test "custom symbol" mode: instead of QN we must get custom with additional arguments pointing to file and symbol
          ((PyTestConfiguration)RunManager.getInstance(getProject())
            .getConfigurationTemplate(new PyTestFactory(PythonTestConfigurationType.getInstance())).getConfiguration()).setWorkingDirectory(
            bar.getContainingFile().getParent().getVirtualFile().getPath());
          PyTestConfiguration customConfiguration = createConfigurationByElement(foo, PyTestConfiguration.class);
          assertEquals(PyRunTargetVariant.CUSTOM, customConfiguration.getTarget().getTargetType());
          assertEquals(foo.getContainingFile().getVirtualFile().getPath() + "::test_test", customConfiguration.getAdditionalArguments());
        }
        finally {
          ((PyTestConfiguration)RunManager.getInstance(getProject())
            .getConfigurationTemplate(new PyTestFactory(PythonTestConfigurationType.getInstance())).getConfiguration()).setWorkingDirectory(
            null);
        }
      }

      @NotNull
      @Override
      protected List<PsiElement> getPsiElementsToRightClickOn() {
        return Collections.singletonList(getFunction("bar"));
      }
    });
  }

  /**
   * Checks tests are resolved when launched from subfolder
   */
  @OnPytestEnvironments
  public void testTestsInSubFolderResolvable() {
    runner.get().run(new PyTestsInSubFolderRunner<PyTestTestProcessRunner>("test_metheggs", "test_funeggs", "test_first") {
      @NotNull
      @Override
      protected PyTestTestProcessRunner createProcessRunner() {
        return new PyTestTestProcessRunner(toFullPath("tests"), 0) {
          @Override
          protected void configurationCreatedAndWillLaunch(@NotNull PyTestConfiguration configuration) throws IOException {
            super.configurationCreatedAndWillLaunch(configuration);
            configuration.setWorkingDirectory(getWorkingFolderForScript());
          }
        };
      }
    });
  }

  /**
   * Set test runner to autodetect, and ensure pytest fixture still works
   */
  @OnPytestEnvironments
  public void testFixturePyTestAutoDetected() {
    runner.get().run(new PyExecutionFixtureTestTask(PyTestFixtureAndParametrizedTestUtil.testSubfolder) {
      @Override
      public void runTestOn(@NotNull String sdkHome, @Nullable PythonInterpreter interpreter) throws InvalidSdkException, ExecutionException {
        Sdk sdk = createTempSdk(sdkHome, SdkCreationType.SDK_PACKAGES_ONLY);
        PyEnvTestPackages.reloadInstalledPackages(myFixture.getProject(), PythonInterpreterTestSupportKt.buildInterpreterOrThrowForTests(sdk, myFixture.getProject()));
        var runnerService = TestRunnerService.getInstance(myFixture.getModule());
        runnerService.setSelectedFactory(PythonTestConfigurationType.getInstance().getAutoDetectFactory());
        ApplicationManager.getApplication().invokeAndWait(() -> PyTestFixtureAndParametrizedTestUtil.INSTANCE.testInspectionStatic(myFixture));
      }
    });
  }

  /**
   * Ensures test output works
   */
  @OnPytestEnvironments
  public void testOutput() {
    runner.get().run(new PyTestsOutputRunner<PyTestTestProcessRunner>("test_metheggs", "test_funeggs", "test_first") {
      @NotNull
      @Override
      protected PyTestTestProcessRunner createProcessRunner() {
        return new PyTestTestProcessRunner(toFullPath("tests"), 0) {
          @Override
          protected void configurationCreatedAndWillLaunch(@NotNull PyTestConfiguration configuration) throws IOException {
            super.configurationCreatedAndWillLaunch(configuration);
            configuration.setWorkingDirectory(getWorkingFolderForScript());
            configuration.setAdditionalArguments(SHOW_PASSED_OUTPUT);
          }
        };
      }
    });
  }

  @OnPytestEnvironments
  public void testEmptyTargetTextFieldCanBeApplied() {
    runner.get().run(new CreateConfigurationTestTask.PyConfigurationCreationTask<PyTestConfiguration>() {
      @NotNull
      @Override
      protected PyTestFactory createFactory() {
        return new PyTestFactory(PythonTestConfigurationType.getInstance());
      }

      @Override
      public void runTestOn(@NotNull String sdkHome, @Nullable PythonInterpreter interpreter) {
        super.runTestOn(sdkHome, interpreter);
        PyTestConfiguration configuration = getConfiguration();
        configuration.getTarget().setTargetType(PyRunTargetVariant.PATH);
        configuration.getTarget().setTarget("test_sample.py");

        PyTestTargetChooserFragment targetFragment = new PyTestTargetChooserFragment();
        try {
          targetFragment.resetFrom(configuration);
          TextFieldWithBrowseButton targetField = (TextFieldWithBrowseButton)targetFragment.getFields().get(targetFragment.getSCRIPT_MODE());
          assertEquals("test_sample.py", targetField.getText());

          targetField.setText("");
          targetFragment.applyTo(configuration);
        }
        catch (ConfigurationException e) {
          throw new AssertionError(e);
        }
        finally {
          Disposer.dispose(targetFragment);
        }

        assertEquals(PyRunTargetVariant.PATH, configuration.getTarget().getTargetType());
        assertEquals("", configuration.getTarget().getTarget());
      }
    });
  }

  @OnPytestEnvironments
  public void testEmptyPathTargetDoesNotGeneratePathArgument() {
    runner.get().run(new CreateConfigurationTestTask.PyConfigurationCreationTask<PyTestConfiguration>() {
      @NotNull
      @Override
      protected PyTestFactory createFactory() {
        return new PyTestFactory(PythonTestConfigurationType.getInstance());
      }

      @Override
      public void runTestOn(@NotNull String sdkHome, @Nullable PythonInterpreter interpreter) {
        super.runTestOn(sdkHome, interpreter);
        PyTestConfiguration configuration = getConfiguration();
        configuration.getTarget().setTargetType(PyRunTargetVariant.PATH);
        configuration.getTarget().setTarget("");

        assertEquals(Collections.emptyList(), configuration.getTarget().generateArgumentsLine(configuration));
      }
    });
  }

  @Disabled("Flaky: the scroll to the start of the output can run after the scroll of PyScrollToBottomOnFailedTestSelection")
  @OnPytestEnvironments
  public void testOnlyPytestConsoleScrollsToBottomByDefault() {
    runner.get().run(new PyProcessWithConsoleTestTask<PyTestTestProcessRunner>("/testRunner/env/pytest/scroll_to_bottom", SdkCreationType.EMPTY_SDK) {
      private SMTRunnerConsoleView myConsoleView;

      @NotNull
      @Override
      protected PyTestTestProcessRunner createProcessRunner() {
        return new PyTestTestProcessRunner("test_scroll_to_bottom.py", 0) {
          @Override
          protected void fetchConsoleAndSetToField(@NotNull RunContentDescriptor descriptor) {
            super.fetchConsoleAndSetToField(descriptor);
            myConsoleView = (SMTRunnerConsoleView)descriptor.getExecutionConsole();
            TestConsoleProperties.HIDE_PASSED_TESTS.set(myConsoleView.getProperties(), false);
            TestConsoleProperties.SCROLL_TO_BOTTOM.set(myConsoleView.getProperties(), false);
            EditorTestUtil.setEditorVisibleSize(myConsole.getEditor(), 80, 4);
          }
        };
      }

      @Override
      protected void checkTestResults(@NotNull PyTestTestProcessRunner runner,
                                      @NotNull String stdout,
                                      @NotNull String stderr,
                                      @NotNull String all,
                                      int exitCode) {
        selectTestAndWait(runner, myConsoleView, "test_passing_after_failure_10");
        waitForConsole(runner, editor -> {
          String text = editor.getDocument().getText();
          return text.contains("test_passing_after_failure_10") && !text.contains(SCROLL_FAILURE_MESSAGE);
        });
        assertConsoleDoesNotScrollToBottomForSelectedPassingTest(runner);
        selectTestAndWait(runner, myConsoleView, "test_failing_scroll_to_bottom");
        waitForConsole(runner, editor -> editor.getDocument().getText().contains(SCROLL_FAILURE_MESSAGE) &&
                                         editor.getScrollingModel().getVisibleArea().y > 0);
        assertConsoleScrolledToBottom(runner);
      }
    });
  }

  private static void selectTestAndWait(@NotNull PyTestTestProcessRunner runner,
                                        @NotNull SMTRunnerConsoleView consoleView,
                                        @NotNull String testName) {
    AbstractTestProxy testProxy = runner.findTestByName(testName);
    if (testProxy == null) {
      throw new AssertionError("Test node should exist: " + testName);
    }
    EdtTestUtil.runInEdtAndWait(() -> {
      consoleView.getResultsViewer().getTreeBuilder().select(testProxy, null);
      PlatformTestUtil.waitWithEventsDispatching("Timed out selecting test node: " + testName,
                                                 () -> consoleView.getResultsViewer().getTreeView().getSelectedTest() == testProxy,
                                                 5);
      PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
      AbstractTestProxy selectedTest = consoleView.getResultsViewer().getTreeView().getSelectedTest();
      assertEquals(testName, selectedTest != null ? selectedTest.getName() : null, "Selected test");
    });
  }

  /**
   * The console shows the output of the selected test and scrolls to it asynchronously.
   */
  private static void waitForConsole(@NotNull PyTestTestProcessRunner runner, @NotNull Predicate<Editor> condition) {
    var editor = runner.getConsole().getEditor();
    EdtTestUtil.runInEdtAndWait(() -> {
      PlatformTestUtil.waitWithEventsDispatching(() -> "Unexpected console text or scroll position: " + editor.getDocument().getText(),
                                                 () -> condition.test(editor),
                                                 10);
      PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
    });
  }

  private static void assertConsoleDoesNotScrollToBottomForSelectedPassingTest(@NotNull PyTestTestProcessRunner runner) {
    var console = runner.getConsole();
    ApplicationManager.getApplication().invokeAndWait(() -> {
      var editor = console.getEditor();
      Rectangle visibleArea = editor.getScrollingModel().getVisibleArea();
      String consoleText = editor.getDocument().getText();
      assertTrue(consoleText.contains("test_passing_after_failure_10"), "Console should contain the selected passing test");
      assertFalse(consoleText.contains(SCROLL_FAILURE_MESSAGE),
                  "Passing test selection should not show the failure message");
      assertEquals(0, visibleArea.y, "Passing test selection should not scroll the pytest console away from the top");
    });
  }

  private static void assertConsoleScrolledToBottom(@NotNull PyTestTestProcessRunner runner) {
    var console = runner.getConsole();
    ApplicationManager.getApplication().invokeAndWait(() -> {
      var editor = console.getEditor();
      Rectangle visibleArea = editor.getScrollingModel().getVisibleArea();
      String consoleText = editor.getDocument().getText();
      int failureMessageOffset = consoleText.lastIndexOf(SCROLL_FAILURE_MESSAGE);
      assertTrue(failureMessageOffset >= 0, "Console should contain the failure message");
      int lineCount = editor.getDocument().getLineCount();
      assertTrue(lineCount > 0, "Console should contain output");
      int lastLineBottom = editor.logicalPositionToXY(new LogicalPosition(lineCount - 1, 0)).y + editor.getLineHeight();
      int failureMessageY = editor.logicalPositionToXY(editor.offsetToLogicalPosition(failureMessageOffset)).y;
      assertTrue(lastLineBottom > visibleArea.height, "Console output should be taller than the visible area");
      assertTrue(visibleArea.y > 0, "Pytest console should scroll away from the top");
      assertTrue(visibleArea.y <= failureMessageY && failureMessageY < visibleArea.y + visibleArea.height,
                 "Pytest console should show the failure message");
      assertTrue(visibleArea.y + visibleArea.height >= lastLineBottom, "Pytest console should show the final output line");
    });
  }

  @OnPytestEnvironments
  @SuppressWarnings("removal")
  public void testEmptyTargetIsValid() {
    runner.get().run(new PyConfigurationValidationTask<PyTestConfiguration>() {
      @NotNull
      @Override
      protected PyTestFactory createFactory() {
        return new PyTestFactory(PythonTestConfigurationType.getInstance());
      }

      @Override
      protected void validateConfiguration() {
        PyTestConfiguration configuration = getConfiguration();
        configuration.getTarget().setTargetType(PyRunTargetVariant.PATH);
        configuration.getTarget().setTarget("");
        PyEnvTestPackages.reloadInstalledPackages(configuration.getProject(), Objects.requireNonNull(configuration.getPythonInterpreter()));
        configuration.checkConfiguration();
      }
    });
  }

  @OnPytestEnvironments
  @SuppressWarnings("removal")
  public void testAutoDetectPyTestEmptyTargetIsValid() {
    runner.get().run(new PyConfigurationValidationTask<PyAutoDetectTestConfiguration>() {
      @NotNull
      @Override
      protected PyAbstractTestFactory<PyAutoDetectTestConfiguration> createFactory() {
        return PythonTestConfigurationType.getInstance().getAutoDetectFactory();
      }

      @Override
      protected void validateConfiguration() {
        PyAutoDetectTestConfiguration configuration = getConfiguration();
        configuration.getTarget().setTargetType(PyRunTargetVariant.PATH);
        configuration.getTarget().setTarget("");
        PyEnvTestPackages.reloadInstalledPackages(configuration.getProject(), Objects.requireNonNull(configuration.getPythonInterpreter()));
        configuration.checkConfiguration();
      }
    });
  }

  @OnPytestEnvironments
  public void testConfigurationProducerOnDirectory() {
    runner.get().run(
      new CreateConfigurationByFileTask.CreateConfigurationTestAndRenameFolderTask<>(getFrameworkId(), PyTestConfiguration.class));
  }

  @OnPytestEnvironments
  public void testProduceConfigurationOnFile() {
    runner.get().run(new CreateConfigurationByFileTask<>(getFrameworkId(), PyTestConfiguration.class, "test_file.py") {
      @NotNull
      @Override
      protected PsiElement getElementToRightClickOnByFile(@NotNull final String fileName) {
        return myFixture.configureByFile(fileName);
      }
    });
  }

  @OnPytestEnvironments
  public void testRenameClass() {
    runner.get().run(
      new CreateConfigurationByFileTask.CreateConfigurationTestAndRenameClassTask<>(getFrameworkId(), PyTestConfiguration.class));
  }

  /**
   * Ensure dots in test names do not break anything (PY-13833)
   */
  @OnPytestEnvironments
  public void testEscape() {
    runner.get().run(new PyProcessWithConsoleTestTask<PyTestTestProcessRunner>("/testRunner/env/pytest/", SdkCreationType.EMPTY_SDK) {
      @NotNull
      @Override
      protected PyTestTestProcessRunner createProcessRunner() {
        return new PyTestTestProcessRunner("test_escape_me.py", 0);
      }

      @Override
      protected void checkTestResults(@NotNull final PyTestTestProcessRunner runner,
                                      @NotNull final String stdout,
                                      @NotNull final String stderr,
                                      @NotNull final String all,
                                      int exitCode) {
        ApplicationManager.getApplication().invokeAndWait(() -> {
          final String resultTree = runner.getFormattedTestTree().trim();
          final String expectedTree = myFixture.configureByFile("test_escape_me.tree.txt").getText().trim();
          assertEquals(expectedTree, resultTree, "Test result wrong tree");
        });
      }
    });
  }

  // Import error should lead to test failure
  @OnPytestEnvironments
  public void testFailInCaseOfError() {
    runner.get().run(new PyProcessWithConsoleTestTask<PyTestTestProcessRunner>("/testRunner/env/pytest/failTest", SdkCreationType.EMPTY_SDK) {

      @NotNull
      @Override
      protected PyTestTestProcessRunner createProcessRunner() {
        return new PyTestTestProcessRunner(".", 0);
      }


      @Override
      protected void checkTestResults(@NotNull PyTestTestProcessRunner runner,
                                      @NotNull String stdout,
                                      @NotNull String stderr,
                                      @NotNull String all,
                                      int exitCode) {
        assertThat(runner.getFailedTestsCount()).describedAs("Import error is not marked as error").isGreaterThanOrEqualTo(1);
      }
    });
  }

  /**
   * Ensure element dir is used as curdir even if not set explicitly
   */
  @OnPytestEnvironments
  public void testCurrentDir() {
    runner.get().run(new PyProcessWithConsoleTestTask<PyTestTestProcessRunner>("/testRunner/env/pytest/", SdkCreationType.EMPTY_SDK) {
      @NotNull
      @Override
      protected PyTestTestProcessRunner createProcessRunner() {
        return new PyTestTestProcessRunner("", 0) {
          @Override
          protected void configurationCreatedAndWillLaunch(@NotNull final PyTestConfiguration configuration) throws IOException {
            super.configurationCreatedAndWillLaunch(configuration);
            configuration.setWorkingDirectory(null);
            configuration.setAdditionalArguments(SHOW_PASSED_OUTPUT);
            final VirtualFile fullFilePath = myFixture.getTempDirFixture().getFile("dir_test.py");
            assert fullFilePath != null : String.format("No dir_test.py in %s", myFixture.getTempDirFixture().getTempDirPath());
            configuration.getTarget().setTarget(fullFilePath.getPath());
            configuration.getTarget().setTargetType(PyRunTargetVariant.PATH);
          }
        };
      }

      @Override
      protected void checkTestResults(@NotNull final PyTestTestProcessRunner runner,
                                      @NotNull final String stdout,
                                      @NotNull final String stderr,
                                      @NotNull final String all,
                                      int exitCode) {
        final String projectDir = myFixture.getTempDirFixture().getTempDirPath();
        assertThat(runner.getConsole().getText())
          .describedAs("No directory found in output")
          .contains(String.format("Directory %s", PathUtil.toSystemDependentName(projectDir)));
      }
    });
  }

  @OnPytestEnvironments
  public void testPytestRunner() {

    runner.get().run(new PyProcessWithConsoleTestTask<PyTestTestProcessRunner>("/testRunner/env/pytest", SdkCreationType.EMPTY_SDK) {
      @NotNull
      @Override
      protected PyTestTestProcessRunner createProcessRunner() {
        return new PyTestTestProcessRunner("test1.py", 0);
      }

      @Override
      protected void checkTestResults(@NotNull final PyTestTestProcessRunner runner,
                                      @NotNull final String stdout,
                                      @NotNull final String stderr,
                                      @NotNull final String all,
                                      int exitCode) {
        assertEquals(3, runner.getAllTestsCount());
        assertEquals(3, runner.getPassedTestsCount());
        runner.assertAllTestsPassed();


        // This test has "sleep(1)", so duration should be >=1000
        final AbstractTestProxy testForOneSecond = runner.findTestByName("testOne");
        assertThat(testForOneSecond.getDuration()).describedAs("Wrong duration").isGreaterThanOrEqualTo(1000L);
      }
    });
  }

  /**
   * Ensure we can run path like "spam.bar" where "spam" is folder with out of init.py
   */
  @OnPytestEnvironments
  public void testPyTestFolderNoInitPy() {
    runner.get().run(new PyProcessWithConsoleTestTask<PyTestTestProcessRunner>("/testRunner/env/pytest", SdkCreationType.EMPTY_SDK) {
      @NotNull
      @Override
      protected PyTestTestProcessRunner createProcessRunner() {
        if (getLevelForSdk().isPy3K()) {
          return new PyTestTestProcessRunner("folder_no_init_py/test_test.py", 2);
        }
        else {
          return new PyTestTestProcessRunner(toFullPath("folder_no_init_py/test_test.py"), 2) {
            @Override
            protected void configurationCreatedAndWillLaunch(@NotNull PyTestConfiguration configuration) throws IOException {
              super.configurationCreatedAndWillLaunch(configuration);
              configuration.setWorkingDirectory(getWorkingFolderForScript());
            }
          };
        }
      }

      @Override
      protected void checkTestResults(@NotNull final PyTestTestProcessRunner runner,
                                      @NotNull final String stdout,
                                      @NotNull final String stderr,
                                      @NotNull final String all,
                                      int exitCode) {
        assertEquals(1, runner.getFailedTestsCount(), runner.getFormattedTestTree());
        if (runner.getCurrentRerunStep() == 0) {
          assertEquals(2, runner.getAllTestsCount(), runner.getFormattedTestTree());
          assertEquals(1, runner.getPassedTestsCount(), runner.getFormattedTestTree());
        }
        else {
          assertEquals(1, runner.getAllTestsCount(), runner.getFormattedTestTree());
          assertEquals(0, runner.getPassedTestsCount(), runner.getFormattedTestTree());
        }
      }
    });
  }

  //PY-32431
  @OnPytestEnvironments
  public void testRerunWithParent() {
    runner.get().run(new PyProcessWithConsoleTestTask<PyTestTestProcessRunner>("/testRunner/env/pytest/rerun", SdkCreationType.EMPTY_SDK) {
      @NotNull
      @Override
      protected PyTestTestProcessRunner createProcessRunner() {
        return new PyTestTestProcessRunner("test:test_subsystems.TestBar", 2);
      }

      @Override
      protected void checkTestResults(@NotNull final PyTestTestProcessRunner runner,
                                      @NotNull final String stdout,
                                      @NotNull final String stderr,
                                      @NotNull final String all,
                                      int exitCode) {
        assertEquals(0, runner.getPassedTestsCount(), "Wrong number of passed tests");
        assertEquals(1, runner.getFailedTestsCount(), "Wrong number of failed tests");
        assertEquals("""
                       Test tree:
                       [root](-)
                       .test_subsystems(-)
                       ..TestBar(-)
                       ...test_something(-)
                       """,
                     runner.getFormattedTestTree(), "Wrong tests executed");
      }
    });
  }

  /**
   * Rerun failed with with additional arguments
   */
  @OnPytestEnvironments
  public void testRerunWithArguments() {
    runner.get().run(new PyProcessWithConsoleTestTask<PyTestTestProcessRunner>("/testRunner/env/pytest/rerun", SdkCreationType.EMPTY_SDK) {
      @NotNull
      @Override
      protected PyTestTestProcessRunner createProcessRunner() {
        return new PyTestTestProcessRunner("failed_test.py", 2) {
          @Override
          protected void configurationCreatedAndWillLaunch(@NotNull PyTestConfiguration configuration) throws IOException {
            super.configurationCreatedAndWillLaunch(configuration);
            configuration.setAdditionalArguments("--log-level=INFO -vv");
          }
        };
      }

      @Override
      protected void checkTestResults(@NotNull final PyTestTestProcessRunner runner,
                                      @NotNull final String stdout,
                                      @NotNull final String stderr,
                                      @NotNull final String all,
                                      int exitCode) {
        assert runner.getFailedTestsCount() == 1 : "Test must fail";
        assertThat(stdout).describedAs("No -vv argument in command line").contains("-vv");
      }
    });
  }


  @OnPytestEnvironments
  public void testPytestRunner2() {
    runner.get().run(new PyProcessWithConsoleTestTask<PyTestTestProcessRunner>("/testRunner/env/pytest", SdkCreationType.EMPTY_SDK) {
      @NotNull
      @Override
      protected PyTestTestProcessRunner createProcessRunner() {
        return new PyTestTestProcessRunner("test2.py", 1);
      }

      @Override
      protected void checkTestResults(@NotNull final PyTestTestProcessRunner runner,
                                      @NotNull final String stdout,
                                      @NotNull final String stderr,
                                      @NotNull final String all,
                                      int exitCode) {
        if (runner.getCurrentRerunStep() > 0) {
          assertEquals(4, runner.getAllTestsCount(), runner.getFormattedTestTree());
          assertEquals(0, runner.getPassedTestsCount(), runner.getFormattedTestTree());
          assertEquals(4, runner.getFailedTestsCount(), runner.getFormattedTestTree());
          return;
        }
        assertEquals(9, runner.getAllTestsCount(), runner.getFormattedTestTree());
        assertEquals(5, runner.getPassedTestsCount(), runner.getFormattedTestTree());
        assertEquals(4, runner.getFailedTestsCount(), runner.getFormattedTestTree());
        // Py.test may report F before failed test, so we check string contains, not starts with
        assertThat(fillPrinter(runner.findTestByName("testOne")).getStdOut()).describedAs("No test stdout").contains("I am test1");

        // Ensure test has stdout even it fails
        final AbstractTestProxy testFail = runner.findTestByName("testFail");
        assertThat(fillPrinter(testFail).getStdOut()).describedAs("No stdout for fail").contains("I will fail");

        // This test has "sleep(1)", so duration should be >=1000
        assertThat(testFail.getDuration()).describedAs("Wrong duration").isGreaterThanOrEqualTo(900L);
      }
    });
  }


  /**
   * Ensures file references are highlighted for pytest traceback
   */
  @OnPytestEnvironments
  public void testPyTestFileReferences() {
    final String fileName = "reference_tests.py";

    runner.get().run(new PyProcessWithConsoleTestTask<PyTestTestProcessRunner>("/testRunner/env/unit", SdkCreationType.EMPTY_SDK) {
      @NotNull
      @Override
      protected PyTestTestProcessRunner createProcessRunner() {
        return new PyTestTestProcessRunner(fileName, 0) {
          @Override
          protected void configurationCreatedAndWillLaunch(@NotNull PyTestConfiguration configuration) throws IOException {
            super.configurationCreatedAndWillLaunch(configuration);
            configuration.setAdditionalArguments(SHOW_PASSED_OUTPUT);
          }
        };
      }

      @Override
      protected void checkTestResults(@NotNull final PyTestTestProcessRunner runner,
                                      @NotNull final String stdout,
                                      @NotNull final String stderr,
                                      @NotNull final String all,
                                      int exitCode) {
        final List<String> fileNames = runner.getHighlightedStringsInConsole().second;
        assertThat(fileNames).describedAs("No lines highlighted").isNotEmpty();
        // PyTest highlights file:line_number
        assertTrue(fileNames.contains("reference_tests.py:7"), "Assert fail not marked");
        assertTrue(fileNames.contains("reference_tests.py:12"), "Failed test not marked");
        assertTrue(fileNames.contains("reference_tests.py"), "Failed test not marked");
      }
    });
  }

  @OnPytestEnvironments
  public void testNoDeprecationWarningPkgResources() {
    runner.get().run(new PyProcessWithConsoleTestTask<PyTestTestProcessRunner>("/testRunner/env/pytest", SdkCreationType.EMPTY_SDK) {

      private static final String DEPRECATION_WARNING_STRING = "DeprecationWarning";
      @NotNull
      @Override
      protected PyTestTestProcessRunner createProcessRunner() {
        return new PyTestTestProcessRunner("test1.py", 0);
      }

      @Override
      protected void checkTestResults(@NotNull final PyTestTestProcessRunner runner,
                                      @NotNull final String stdout,
                                      @NotNull final String stderr,
                                      @NotNull final String all,
                                      int exitCode) {
        assertFalse(stderr.contains(DEPRECATION_WARNING_STRING));
      }
    });
  }

  /**
   * Test that parametrized tests with zero-length string arguments are rendered correctly
   */
  @OnPytestEnvironments
  public void testParametrizedWithEmptyString() {
    runner.get().run(
      new PyProcessWithConsoleTestTask<PyTestTestProcessRunner>("/testRunner/env/pytest/parametrized", SdkCreationType.EMPTY_SDK) {

        @NotNull
        @Override
        protected PyTestTestProcessRunner createProcessRunner() {
          return new PyTestTestProcessRunner("test_empty_param.py", 0);
        }

        @Override
        protected void checkTestResults(@NotNull final PyTestTestProcessRunner runner,
                                        @NotNull final String stdout,
                                        @NotNull final String stderr,
                                        @NotNull final String all,
                                        int exitCode) {
          assertEquals("""
                      Test tree:
                      [root](+)
                      .test_empty_param(+)
                      ..test_params(+)
                      ...()(+)
                      ...(other)(+)
                      """, runner.getFormattedTestTree(), "Parametrized test with empty string produced bad tree");
        }
      });
  }

  @OnPytestEnvironments
  public void testProgressFormat() {
    runner.get().run(new PyProcessWithConsoleTestTask<PyTestTestProcessRunner>("/testRunner/env/pytest/progress_format", SdkCreationType.EMPTY_SDK) {

      @NotNull
      @Override
      protected PyTestTestProcessRunner createProcessRunner() {
        return new PyTestTestProcessRunner("test_progress.py", 0);
      }

      @Override
      protected void checkTestResults(@NotNull final PyTestTestProcessRunner runner,
                                      @NotNull final String stdout,
                                      @NotNull final String stderr,
                                      @NotNull final String all,
                                      int exitCode) {
        var consoleText = runner.getAllConsoleText();
        Assertions.assertThat(consoleText.split("\n|(\r\n)"))
          .containsSubsequence(
            "test_progress.py::test_one PASSED                                        [ 33%]",
            "test_progress.py::test_two PASSED                                        [ 66%]",
            "test_progress.py::test_three FAILED                                      [100%]",
            "Here's some failing test output."
          );
      }
    });
  }

  @OnPytestEnvironments
  public void testStdoutCapturedForPassingTest() {
    runner.get().run(new PyProcessWithConsoleTestTask<PyTestTestProcessRunner>("/testRunner/env/pytest/capture_passed_output_config", SdkCreationType.EMPTY_SDK) {

      @NotNull
      @Override
      protected PyTestTestProcessRunner createProcessRunner() {
        return new PyTestTestProcessRunner("test_capture.py", 0) {
          @Override
          protected void configurationCreatedAndWillLaunch(@NotNull PyTestConfiguration configuration) throws IOException {
            super.configurationCreatedAndWillLaunch(configuration);
            configuration.setAdditionalArguments("-c pytest.ini");
          }
        };
      }

      @Override
      protected void checkTestResults(@NotNull final PyTestTestProcessRunner runner,
                                      @NotNull final String stdout,
                                      @NotNull final String stderr,
                                      @NotNull final String all,
                                      int exitCode) {
        var consoleText = runner.getAllConsoleText();
        Assertions.assertThat(consoleText.split("\n|(\r\n)"))
          .containsSubsequence(
            "test_capture.py::test_pass_with_print PASSED                             [100%]",
            "stdout_from_passing_test_config"
          );
      }
    });
  }

  @OnPytestEnvironments
  public void testStderrCapturedForPassingTest() {
    runner.get().run(new PyProcessWithConsoleTestTask<PyTestTestProcessRunner>(
      "/testRunner/env/pytest/capture_stderr_show_passed_output", SdkCreationType.EMPTY_SDK) {

      @NotNull
      @Override
      protected PyTestTestProcessRunner createProcessRunner() {
        return new PyTestTestProcessRunner("test_stderr.py", 0) {
          @Override
          protected void configurationCreatedAndWillLaunch(@NotNull PyTestConfiguration configuration) throws IOException {
            super.configurationCreatedAndWillLaunch(configuration);
            configuration.setAdditionalArguments("-c pytest.ini");
          }
        };
      }

      @Override
      protected void checkTestResults(@NotNull final PyTestTestProcessRunner runner,
                                      @NotNull final String stdout,
                                      @NotNull final String stderr,
                                      @NotNull final String all,
                                      int exitCode) {
        var consoleText = runner.getAllConsoleText();
        Assertions.assertThat(consoleText.split("\n|(\r\n)"))
          .containsSubsequence(
            "test_stderr.py::test_pass_with_stderr PASSED                             [ 50%]",
            "stderr_from_passing_test",
            "",
            "test_stderr.py::test_fail_with_stderr FAILED                             [100%]",
            "stderr_from_failing_test"
          );
      }
    });
  }

  @OnPytestEnvironments
  public void testStderrHiddenForPassingTest() {
    runner.get().run(new PyProcessWithConsoleTestTask<PyTestTestProcessRunner>("/testRunner/env/pytest/capture_stderr", SdkCreationType.EMPTY_SDK) {

      @NotNull
      @Override
      protected PyTestTestProcessRunner createProcessRunner() {
        return new PyTestTestProcessRunner("test_stderr.py", 0);
      }

      @Override
      protected void checkTestResults(@NotNull final PyTestTestProcessRunner runner,
                                      @NotNull final String stdout,
                                      @NotNull final String stderr,
                                      @NotNull final String all,
                                      int exitCode) {
        var passTest = runner.findTestByName("test_pass_with_stderr");
        var passOutput = fillPrinter(passTest).getAllOut();

        assertThat(passOutput).describedAs("Passing test should not show captured stderr")
          .doesNotContain("stderr_from_passing_test");
        assertThat(all).describedAs("Captured stderr from passing tests should not leak into the process output")
          .doesNotContain("stderr_from_passing_test");
      }
    });
  }

  @OnPytestEnvironments
  public void testStderrShownForFailingTest() {
    runner.get().run(new PyProcessWithConsoleTestTask<PyTestTestProcessRunner>("/testRunner/env/pytest/capture_stderr", SdkCreationType.EMPTY_SDK) {

      @NotNull
      @Override
      protected PyTestTestProcessRunner createProcessRunner() {
        return new PyTestTestProcessRunner("test_stderr.py", 0);
      }

      @Override
      protected void checkTestResults(@NotNull final PyTestTestProcessRunner runner,
                                      @NotNull final String stdout,
                                      @NotNull final String stderr,
                                      @NotNull final String all,
                                      int exitCode) {
        var failTest = runner.findTestByName("test_fail_with_stderr");
        var failOutput = fillPrinter(failTest).getAllOut();

        assertThat(failOutput).describedAs("Failing test should show captured stderr")
          .contains("stderr_from_failing_test");
      }
    });
  }

  @OnPytestEnvironments
  public void testLoggingCapturedForFailingTest() {
    runner.get().run(new PyProcessWithConsoleTestTask<PyTestTestProcessRunner>("/testRunner/env/pytest/capture_logging", SdkCreationType.EMPTY_SDK) {

      @NotNull
      @Override
      protected PyTestTestProcessRunner createProcessRunner() {
        return new PyTestTestProcessRunner("test_logging_fail.py", 0);
      }

      @Override
      protected void checkTestResults(@NotNull final PyTestTestProcessRunner runner,
                                      @NotNull final String stdout,
                                      @NotNull final String stderr,
                                      @NotNull final String all,
                                      int exitCode) {
        var consoleText = runner.getAllConsoleText();
        Assertions.assertThat(consoleText.split("\n|(\r\n)"))
          .containsSubsequence(
            "test_logging_fail.py::test_fail_with_logging FAILED                      [100%]",
            "WARNING  test_logging_fail:test_logging_fail.py:6 warning_from_failing_test"
          );
        assertThat(all).describedAs("Captured logs should use a dedicated service message").contains("[testLog");
        assertThat(all).describedAs("Captured logs should not be reported as stdout").doesNotContain("[testStdOut");
      }
    });
  }

  @OnPytestEnvironments
  public void testLoggingSkippedForPassingTest() {
    runner.get().run(new PyProcessWithConsoleTestTask<PyTestTestProcessRunner>("/testRunner/env/pytest/capture_logging_default", SdkCreationType.EMPTY_SDK) {

      @NotNull
      @Override
      protected PyTestTestProcessRunner createProcessRunner() {
        return new PyTestTestProcessRunner("test_logging_pass.py", 0);
      }

      @Override
      protected void checkTestResults(@NotNull final PyTestTestProcessRunner runner,
                                      @NotNull final String stdout,
                                      @NotNull final String stderr,
                                      @NotNull final String all,
                                      int exitCode) {
        var consoleText = runner.getAllConsoleText();
        Assertions.assertThat(consoleText)
          .doesNotContain("warning_from_passing_test");
        assertThat(all).describedAs("Captured logs from passing tests should not leak into the process output")
          .doesNotContain("warning_from_passing_test");
      }
    });
  }

  @OnPytestEnvironments
  public void testLoggingCapturedForPassingTestWhenConfigured() {
    runner.get().run(new PyProcessWithConsoleTestTask<PyTestTestProcessRunner>("/testRunner/env/pytest/capture_logging", SdkCreationType.EMPTY_SDK) {

      @NotNull
      @Override
      protected PyTestTestProcessRunner createProcessRunner() {
        return new PyTestTestProcessRunner("test_logging_pass.py", 0) {
          @Override
          protected void configurationCreatedAndWillLaunch(@NotNull PyTestConfiguration configuration) throws IOException {
            super.configurationCreatedAndWillLaunch(configuration);
            configuration.setAdditionalArguments("-c pytest.ini");
          }
        };
      }

      @Override
      protected void checkTestResults(@NotNull final PyTestTestProcessRunner runner,
                                      @NotNull final String stdout,
                                      @NotNull final String stderr,
                                      @NotNull final String all,
                                      int exitCode) {
        var consoleText = runner.getAllConsoleText();
        Assertions.assertThat(consoleText.split("\n|(\r\n)"))
          .containsSubsequence(
            "test_logging_pass.py::test_pass_with_logging PASSED                      [100%]",
            "WARNING  test_logging_pass:test_logging_pass.py:6 warning_from_passing_test"
          );
        assertThat(all).describedAs("Captured logs should use a dedicated service message").contains("[testLog");
        assertThat(all).describedAs("Captured logs should not be reported as stdout").doesNotContain("[testStdOut");
      }
    });
  }

  @NotNull
  private static String getFrameworkId() {
    return PyTestFactory.id;
  }
}
