// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.env.debug.tasks;

import com.intellij.python.sdk.backend.PythonInterpreter;
import com.google.common.collect.ImmutableMap;
import com.intellij.execution.RunManager;
import com.intellij.execution.configurations.ConfigurationFactory;
import com.intellij.execution.impl.ConsoleViewImpl;
import com.intellij.xdebugger.XDebuggerTestUtil;
import com.jetbrains.python.console.PythonDebugLanguageConsoleView;
import com.jetbrains.python.run.AbstractPythonRunConfiguration;
import com.jetbrains.python.run.PythonConfigurationType;
import com.jetbrains.python.run.PythonRunConfiguration;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Map;

public class PyDebuggerTask extends PyCustomConfigDebuggerTask {
  public PyDebuggerTask(@Nullable final String relativeTestDataPath, String scriptName, String scriptParameters) {
    super(relativeTestDataPath);
    setScriptName(scriptName);
    setScriptParameters(scriptParameters);
    init();
  }

  public PyDebuggerTask(@Nullable final String relativeTestDataPath, String scriptName) {
    this(relativeTestDataPath, scriptName, null);
  }

  protected void init() {

  }

  protected boolean usePytestRunner() {
    return false;
  }

  @Override
  protected AbstractPythonRunConfiguration createRunConfiguration(@NotNull String sdkHome, @Nullable PythonInterpreter interpreter) {
    ConfigurationFactory factory = PythonConfigurationType.getInstance().getConfigurationFactories()[0];
    mySettings = RunManager.getInstance(getProject()).createConfiguration("test", factory);
    PythonRunConfiguration runConfiguration = (PythonRunConfiguration)mySettings.getConfiguration();
    runConfiguration.setPythonInterpreter(interpreter);
    runConfiguration.setScriptName(getScriptName());
    runConfiguration.setWorkingDirectory(myFixture.getTempDirPath());
    runConfiguration.setScriptParameters(getScriptParameters());
    runConfiguration.setEnvs(getEnvs());
    return runConfiguration;
  }

  protected @NotNull Map<String, String> getEnvs() {
    return ImmutableMap.of();
  }

  public @Nullable PythonRunConfiguration getRunConfiguration() {
    return myRunConfiguration != null ? (PythonRunConfiguration)myRunConfiguration : null;
  }

  @Override
  @NotNull
  protected String output() {
    String consoleNotAvailableMessage = "Console output not available.";
    if (mySession != null && mySession.getConsoleView() != null) {
      PythonDebugLanguageConsoleView pydevConsoleView = (PythonDebugLanguageConsoleView)mySession.getConsoleView();
      ConsoleViewImpl consoleView = pydevConsoleView.getTextConsole();
      return consoleView != null ? XDebuggerTestUtil.getConsoleText(consoleView) : consoleNotAvailableMessage;
    }
    return consoleNotAvailableMessage;
  }
}
