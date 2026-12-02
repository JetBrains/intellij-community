// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.env.debug.tests;

import com.intellij.openapi.util.SystemInfo;
import com.intellij.python.junit5Tests.framework.env.PyEnvTestCase;
import com.intellij.python.junit5Tests.framework.env.RequiresPyEnvConfiguration;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.env.PyEnvTestSettings;
import com.jetbrains.env.PyTaskRunner;
import com.jetbrains.env.debug.tasks.PyDebuggerTask;
import com.jetbrains.python.debugger.PyDebuggerOptionsProvider;
import com.jetbrains.python.psi.LanguageLevel;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;

import static com.jetbrains.env.PyTaskRunnerFixtureKt.pyTaskRunnerFixture;

@RequiresPyEnvConfiguration
@PyEnvTestCase
public class PythonDebuggerQtTest {
  private static final String NO_QT_ENVIRONMENT = "No test environment has the qt tag, so the JUnit 4 test ran on no environment";

  private final TestFixture<PyTaskRunner> runner = pyTaskRunnerFixture();

  private static class PyDebuggerQtTask extends PyDebuggerTask {

    PyDebuggerQtTask(@Nullable String relativeTestDataPath, String scriptName) {
      super(relativeTestDataPath, scriptName);
    }

    @Override
    public boolean isLanguageLevelSupported(@NotNull final LanguageLevel level) {
      return level.compareTo(LanguageLevel.PYTHON38) != 0;
    }
  }

  @Test
  @Disabled(NO_QT_ENVIRONMENT)
  public void testPyQtQThreadInheritor() {
    Assumptions.assumeFalse(PyEnvTestSettings.Companion.fromEnvVariables().isUnderTeamCity() && SystemInfo.isWindows, "Don't run under Windows");

    runner.get().run(new PyDebuggerQtTask("/debug/qt", "test_pyqt1.py") {

      @Override
      public void before() {
        toggleBreakpoint(getScriptName(), 8);
        PyDebuggerOptionsProvider.getInstance(myFixture.getProject()).setPyQtBackend("pyqt5");
      }

      @Override
      public void doFinally() {
        PyDebuggerOptionsProvider.getInstance(myFixture.getProject()).setPyQtBackend("auto");
      }

      @Override
      public void testing() throws Exception {
        waitForPause();
        eval("i").hasValue("0");
        resume();
        waitForPause();
        eval("i").hasValue("1");
        resume();
      }
    });
  }

  @Test
  @Disabled(NO_QT_ENVIRONMENT)
  public void testPyQtMoveToThread() {
    Assumptions.assumeFalse(PyEnvTestSettings.Companion.fromEnvVariables().isUnderTeamCity() && SystemInfo.isWindows, "Don't run under Windows");

    runner.get().run(new PyDebuggerQtTask("/debug/qt", "test_pyqt2.py") {

      @Override
      public void before() {
        toggleBreakpoint(getScriptName(), 10);
        PyDebuggerOptionsProvider.getInstance(myFixture.getProject()).setPyQtBackend("pyqt5");
      }

      @Override
      public void doFinally() {
        PyDebuggerOptionsProvider.getInstance(myFixture.getProject()).setPyQtBackend("auto");
      }

      @Override
      public void testing() throws Exception {
        waitForPause();
        eval("i").hasValue("0");
        resume();
        waitForPause();
        eval("i").hasValue("1");
        resume();
      }
    });
  }


  @Test
  @Disabled(NO_QT_ENVIRONMENT)
  public void testPyQtQRunnableInheritor() {
    Assumptions.assumeFalse(PyEnvTestSettings.Companion.fromEnvVariables().isUnderTeamCity() && SystemInfo.isWindows, "Don't run under Windows");

    runner.get().run(new PyDebuggerQtTask("/debug/qt", "test_pyqt3.py") {

      @Override
      public void before() {
        toggleBreakpoint(getScriptName(), 9);
        PyDebuggerOptionsProvider.getInstance(myFixture.getProject()).setPyQtBackend("pyqt5");
      }

      @Override
      public void doFinally() {
        PyDebuggerOptionsProvider.getInstance(myFixture.getProject()).setPyQtBackend("auto");
      }

      @Override
      public void testing() throws Exception {
        waitForPause();
        eval("i").hasValue("0");
        resume();
        waitForPause();
        eval("i").hasValue("1");
        resume();
      }
    });
  }

  @Test
  @Disabled(NO_QT_ENVIRONMENT)
  public void testPyQtStopOnCrash() {
    Assumptions.assumeFalse(PyEnvTestSettings.Companion.fromEnvVariables().isUnderTeamCity() && SystemInfo.isWindows, "Don't run under Windows");

    runner.get().run(new PyDebuggerQtTask("/debug/qt", "test_pyqt4.py") {
      @Override
      public void before() throws Exception {
        createExceptionBreak(myFixture, true, true, true);
        toggleBreakpoint(getFilePath(getScriptName()), 16);
      }

      @Override
      public void testing() throws Exception {
        waitForPause();
        resume();
        waitForPause();
        eval("__exception__[0].__name__").hasValue("'NameError'");
        setProcessCanTerminate(true);
        resume();
        waitForPause();
        resume();
        waitForOutput("Process finished with exit code 1");
      }
    });
  }

  @Test
  @Disabled(NO_QT_ENVIRONMENT)
  public void testPyQtCrashTracebackIsShownForConditionalException() {
    Assumptions.assumeFalse(PyEnvTestSettings.Companion.fromEnvVariables().isUnderTeamCity() && SystemInfo.isWindows, "Don't run under Windows");

    runner.get().run(new PyDebuggerQtTask("/debug/qt", "test_pyqt4.py") {
      @Override
      public void before() throws Exception {
        createExceptionBreak(myFixture, true, true, true, "2 + 2 == 5",
                             null);
        toggleBreakpoint(getFilePath(getScriptName()), 16);
      }

      @Override
      public void testing() throws Exception {
        waitForPause();
        setProcessCanTerminate(true);
        resume();
        waitForOutput("NameError: name 'wrong_arg' is not defined");
        waitForOutput("Process finished with exit code 1");
      }
    });
  }

  @Test
  @Disabled(NO_QT_ENVIRONMENT)
  public void testPySide2QThreadInheritor() {
    Assumptions.assumeFalse(PyEnvTestSettings.Companion.fromEnvVariables().isUnderTeamCity() && SystemInfo.isWindows, "Don't run under Windows");

    runner.get().run(new PyDebuggerQtTask("/debug/qt", "test_pyside2_1.py") {

      @Override
      public void before() {
        toggleBreakpoint(getScriptName(), 8);
        PyDebuggerOptionsProvider.getInstance(myFixture.getProject()).setPyQtBackend("pyside2");
      }

      @Override
      public void doFinally() {
        PyDebuggerOptionsProvider.getInstance(myFixture.getProject()).setPyQtBackend("auto");
      }

      @Override
      public void testing() throws Exception {
        waitForPause();
        eval("i").hasValue("0");
        resume();
        waitForPause();
        eval("i").hasValue("1");
        resume();
      }
    });

  }

  @Test
  @Disabled(NO_QT_ENVIRONMENT)
  public void testPySide2MoveToThread() {
    Assumptions.assumeFalse(PyEnvTestSettings.Companion.fromEnvVariables().isUnderTeamCity() && SystemInfo.isWindows, "Don't run under Windows");

    runner.get().run(new PyDebuggerQtTask("/debug/qt", "test_pyside2_2.py") {

      @Override
      public void before() {
        toggleBreakpoint(getScriptName(), 10);
        PyDebuggerOptionsProvider.getInstance(myFixture.getProject()).setPyQtBackend("pyside2");
      }

      @Override
      public void doFinally() {
        PyDebuggerOptionsProvider.getInstance(myFixture.getProject()).setPyQtBackend("auto");
      }

      @Override
      public void testing() throws Exception {
        waitForPause();
        eval("i").hasValue("0");
        resume();
        waitForPause();
        eval("i").hasValue("1");
        resume();
      }
    });
  }

  @Test
  @Disabled(NO_QT_ENVIRONMENT)
  public void testPySide2QRunnableInheritor() {
    Assumptions.assumeFalse(PyEnvTestSettings.Companion.fromEnvVariables().isUnderTeamCity() && SystemInfo.isWindows, "Don't run under Windows");

    runner.get().run(new PyDebuggerQtTask("/debug/qt", "test_pyside2_3.py") {

      @Override
      public void before() {
        toggleBreakpoint(getScriptName(), 9);
        PyDebuggerOptionsProvider.getInstance(myFixture.getProject()).setPyQtBackend("pyside2");
      }

      @Override
      public void doFinally() {
        PyDebuggerOptionsProvider.getInstance(myFixture.getProject()).setPyQtBackend("auto");
      }

      @Override
      public void testing() throws Exception {
        waitForPause();
        eval("i").hasValue("0");
        resume();
        waitForPause();
        eval("i").hasValue("1");
        resume();
      }
    });
  }
}
