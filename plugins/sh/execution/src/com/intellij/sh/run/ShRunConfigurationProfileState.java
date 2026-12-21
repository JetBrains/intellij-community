// Copyright 2000-2021 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.sh.run;

import com.intellij.execution.DefaultExecutionResult;
import com.intellij.execution.ExecutionException;
import com.intellij.execution.ExecutionResult;
import com.intellij.execution.Executor;
import com.intellij.execution.RunManager;
import com.intellij.execution.RunnerAndConfigurationSettings;
import com.intellij.execution.configuration.EnvironmentVariablesData;
import com.intellij.execution.configurations.GeneralCommandLine;
import com.intellij.execution.configurations.PtyCommandLine;
import com.intellij.execution.configurations.RunProfileState;
import com.intellij.execution.process.KillableProcessHandler;
import com.intellij.execution.process.ProcessHandler;
import com.intellij.execution.process.ProcessTerminatedListener;
import com.intellij.execution.runners.ProgramRunner;
import com.intellij.execution.ui.ConsoleView;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Key;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.StandardFileSystems;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.platform.eel.EelDescriptor;
import com.intellij.platform.eel.EelOsFamily;
import com.intellij.platform.eel.path.EelPath;
import com.intellij.platform.eel.provider.EelNioBridgeServiceKt;
import com.intellij.platform.eel.provider.LocalEelDescriptor;
import com.intellij.sh.ShBundle;
import com.intellij.terminal.TerminalExecutionConsole;
import com.intellij.util.execution.ParametersListUtil;
import com.intellij.util.io.BaseOutputReader;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.VisibleForTesting;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static com.intellij.platform.eel.provider.EelProviderUtil.getEelDescriptor;

@ApiStatus.Internal
public final class ShRunConfigurationProfileState implements RunProfileState {
  private final Project myProject;
  private final ShRunConfiguration myRunConfiguration;

  @VisibleForTesting
  public ShRunConfigurationProfileState(@NotNull Project project, @NotNull ShRunConfiguration runConfiguration) {
    myProject = project;
    myRunConfiguration = runConfiguration;
  }

  @Override
  public @Nullable ExecutionResult execute(Executor executor, @NotNull ProgramRunner<?> runner) throws ExecutionException {
    final EelDescriptor eelDescriptor = myRunConfiguration.computeEelDescriptor();
    if (myRunConfiguration.isExecuteScriptFile() &&
        ShBatchFile.isBatchRunOutsideWindows(myRunConfiguration.getInterpreterPath(), myRunConfiguration.getScriptPath(), eelDescriptor)) {
      throw new ExecutionException(ShBundle.message("sh.run.batch.environment"));
    }

    if (myRunConfiguration.isExecuteInTerminal() && !isRunBeforeConfig()) {
      ShRunner shRunner = ApplicationManager.getApplication().getService(ShRunner.class);
      if (shRunner != null && shRunner.isAvailable(myProject)) {
        List<String> batchProcess = batchProcessCommand(myRunConfiguration, eelDescriptor.getOsFamily(), interpreterPath(eelDescriptor),
                                                        convertPathUsingEel(myRunConfiguration.getScriptPath(), eelDescriptor));
        if (batchProcess != null) {
          runBatchProcess(shRunner, batchProcess, eelDescriptor);
          return null;
        }
        shRunner.run(myProject, buildCommand(eelDescriptor), terminalWorkingDirectory(eelDescriptor), myRunConfiguration.getName(),
                     isActivateToolWindow(), scriptTextShell());
        return null;
      }
    }
    return buildExecutionResult(eelDescriptor);
  }

  /**
   * The executable and the arguments of the Windows batch file of {@code configuration}, or {@code null} for another configuration.
   * The terminal starts this process without a shell, and a run without the terminal starts the same process.
   * See {@link ShBatchFile#batchProcessCommand}.
   * A UNC working directory throws {@link ExecutionException}, because cmd would run the batch file in the Windows directory.
   * See {@link ShBatchFile#checkCmdWorkingDirectory}.
   * A configuration with another interpreter than cmd gives {@code null}, so it runs as a shell script configuration does:
   * the terminal shell gets the command line, and the shell finds the interpreter, such as {@code /bin/bash} in Git Bash.
   */
  @VisibleForTesting
  public static @Nullable List<String> batchProcessCommand(@NotNull ShRunConfiguration configuration,
                                                           @NotNull EelOsFamily osFamily,
                                                           @NotNull String interpreterPath,
                                                           @NotNull String scriptPath) throws ExecutionException {
    if (!configuration.isExecuteScriptFile()) return null;
    boolean windows = switch (osFamily) {
      case Windows -> true;
      case Posix -> false;
    };
    if (!windows || !ShBatchFile.isBatchFileName(scriptPath) || !ShBatchFile.isCmdInterpreter(configuration.getInterpreterPath())) {
      return null;
    }
    ShBatchFile.checkCmdWorkingDirectory(configuration.getScriptWorkingDirectory());
    return ShBatchFile.batchProcessCommand(interpreterPath, configuration.getInterpreterOptions(), scriptPath,
                                           configuration.getScriptOptions());
  }

  /**
   * Starts {@code command} in a terminal tab without a shell.
   * The terminal adds the variables of the configuration to the parent environment, and it cannot remove the parent environment.
   */
  private void runBatchProcess(@NotNull ShRunner shRunner, @NotNull List<String> command, @NotNull EelDescriptor eelDescriptor)
    throws ExecutionException {
    EnvironmentVariablesData envData = myRunConfiguration.getEnvData();
    if (!envData.isPassParentEnvs()) {
      throw new ExecutionException(ShBundle.message("sh.run.batch.terminal.parent.environment"));
    }
    boolean started = shRunner.runProcess(myProject, command.get(0), command.subList(1, command.size()), envData.getEnvs(),
                                          terminalWorkingDirectory(eelDescriptor), myRunConfiguration.getName(), isActivateToolWindow());
    if (!started) {
      throw new ExecutionException(ShBundle.message("sh.run.batch.terminal.unsupported"));
    }
  }

  private boolean isActivateToolWindow() {
    RunnerAndConfigurationSettings settings = RunManager.getInstance(myProject).findSettings(myRunConfiguration);
    return settings == null || settings.isActivateToolWindowBeforeRun() || settings.isFocusToolWindowBeforeRun();
  }

  private ExecutionResult buildExecutionResult(@NotNull EelDescriptor eelDescriptor) throws ExecutionException {
    GeneralCommandLine commandLine;
    if (myRunConfiguration.isExecuteScriptFile()) {
      commandLine = createCommandLineForFile(eelDescriptor);
    }
    else {
      commandLine = createCommandLineForScript(eelDescriptor);
    }
    ProcessHandler processHandler = createProcessHandler(commandLine);
    ProcessTerminatedListener.attach(processHandler);
    ConsoleView console = new TerminalExecutionConsole(myProject, processHandler);
    console.attachToProcess(processHandler);
    return new DefaultExecutionResult(console, processHandler);
  }

  private static @NotNull ProcessHandler createProcessHandler(GeneralCommandLine commandLine) throws ExecutionException {
    return new KillableProcessHandler(commandLine) {
      @Override
      protected @NotNull BaseOutputReader.Options readerOptions() {
        return BaseOutputReader.Options.forTerminalPtyProcess();
      }
    };
  }

  private @NotNull GeneralCommandLine createCommandLineForScript(@NotNull EelDescriptor eelDescriptor) throws ExecutionException {
    PtyCommandLine commandLine = new PtyCommandLine();
    commandLine.withConsoleMode(false);
    commandLine.withInitialColumns(120);
    commandLine.withParentEnvironmentType(GeneralCommandLine.ParentEnvironmentType.CONSOLE);
    commandLine.withWorkingDirectory(Path.of(myRunConfiguration.getScriptWorkingDirectory()));
    String shell = scriptTextShell();
    commandLine.withExePath(shell != null ? scriptTextShellExecutable(shell, eelDescriptor)
                                          : ShShellDetection.getDefaultShellPathBlocking(myProject).toString());
    commandLine.withParameters("-c");
    commandLine.withParameters(myRunConfiguration.getScriptText());
    return commandLine;
  }

  private @NotNull GeneralCommandLine createCommandLineForFile(@NotNull EelDescriptor eelDescriptor) throws ExecutionException {
    VirtualFile virtualFile = StandardFileSystems.local().findFileByPath(myRunConfiguration.getScriptPath());
    if (virtualFile == null || virtualFile.getParent() == null) {
      throw new ExecutionException(ShBundle.message("error.message.cannot.determine.shell.script.parent.directory"));
    }

    PtyCommandLine commandLine = new PtyCommandLine();
    commandLine.withConsoleMode(false);
    commandLine.withInitialColumns(120);
    commandLine.withEnvironment(myRunConfiguration.getEnvData().getEnvs());
    commandLine.withParentEnvironmentType(GeneralCommandLine.ParentEnvironmentType.CONSOLE);
    commandLine.withWorkingDirectory(Path.of(myRunConfiguration.getScriptWorkingDirectory()));

    List<String> batchProcess = batchProcessCommand(myRunConfiguration, eelDescriptor.getOsFamily(), interpreterPath(eelDescriptor),
                                                    convertPathUsingEel(myRunConfiguration.getScriptPath(), eelDescriptor));
    if (batchProcess != null) {
      commandLine.setExePath(batchProcess.get(0));
      commandLine.addParameters(batchProcess.subList(1, batchProcess.size()));
      return commandLine;
    }

    commandLine.setExePath(interpreterPath(eelDescriptor));
    if (StringUtil.isNotEmpty(myRunConfiguration.getInterpreterOptions())) {
      commandLine.addParameters(ParametersListUtil.parse(myRunConfiguration.getInterpreterOptions()));
    }
    commandLine.addParameter(convertPathUsingEel(myRunConfiguration.getScriptPath(), eelDescriptor));
    if (StringUtil.isNotEmpty(myRunConfiguration.getScriptOptions())) {
      commandLine.addParameters(ParametersListUtil.parse(myRunConfiguration.getScriptOptions()));
    }

    return commandLine;
  }

  /** The shell of the script text, or {@code null} for the default shell. A script file runs by its own interpreter. */
  private @Nullable String scriptTextShell() {
    String shell = myRunConfiguration.getScriptTextShell();
    return myRunConfiguration.isExecuteScriptFile() || shell.isEmpty() ? null : shell;
  }

  /** The executable of the {@code shell} in the run environment. A missing shell stops the run, so no other shell runs the script text. */
  private @NotNull String scriptTextShellExecutable(@NotNull String shell, @NotNull EelDescriptor eelDescriptor) throws ExecutionException {
    String executable = ShShellDetection.resolveShellExecutableBlocking(myProject, eelDescriptor, shell);
    if (executable == null) {
      throw new ExecutionException(ShBundle.message("sh.run.shell.not.found", shell));
    }
    return executable;
  }

  private boolean isRunBeforeConfig() {
    Key<Boolean> userDataKey = ShBeforeRunProviderDelegate.getRunBeforeUserDataKey(myRunConfiguration);
    Boolean userDataValue = myProject.getUserData(userDataKey);
    boolean isRunBeforeConfig = userDataValue != null && userDataValue.booleanValue();
    myRunConfiguration.getProject().putUserData(userDataKey, false);
    return isRunBeforeConfig;
  }

  /**
   * A directory inside the project's environment travels in that environment's spelling; a directory elsewhere (a WSL script
   * in a local project) keeps the nio spelling the terminal can route directly. See {@link ShRunner#run}.
   */
  private @NotNull String terminalWorkingDirectory(@NotNull EelDescriptor eelDescriptor) {
    String workingDirectory = myRunConfiguration.getScriptWorkingDirectory();
    return eelDescriptor.equals(getEelDescriptor(myProject)) ? convertPathUsingEel(workingDirectory, eelDescriptor) : workingDirectory;
  }

  /** The shell line for the terminal; every path is passed in the spelling of the environment the shell runs in. */
  private @NotNull String buildCommand(@NotNull EelDescriptor eelDescriptor) {
    Map<String, String> envs = myRunConfiguration.getEnvData().getEnvs();
    EelOsFamily osFamily = eelDescriptor.getOsFamily();
    if (myRunConfiguration.isExecuteScriptFile()) {
      return ShTerminalCommandBuilder.scriptFileCommand(interpreterPath(eelDescriptor),
                                                        myRunConfiguration.getInterpreterOptions(),
                                                        convertPathUsingEel(myRunConfiguration.getScriptPath(), eelDescriptor),
                                                        myRunConfiguration.getScriptOptions(),
                                                        envs, osFamily);
    }
    return ShTerminalCommandBuilder.scriptTextCommand(myRunConfiguration.getScriptText(), envs, osFamily);
  }

  /**
   * The interpreter path in the spelling of the environment that runs the script.
   * A path that is not an absolute path there, such as {@code bash} or {@code /bin/bash} on a Windows host, keeps its spelling.
   * The shell resolves it, as {@link ShRunFileAction} does.
   */
  private @NotNull String interpreterPath(@NotNull EelDescriptor eelDescriptor) {
    EelPath interpreterPath = myRunConfiguration.getInterpreterEelPath(eelDescriptor);
    return interpreterPath != null ? interpreterPath.toString() : myRunConfiguration.getInterpreterPath();
  }

  private static String convertPathUsingEel(@NotNull String path, @NotNull EelDescriptor eelDescriptor) {
    if (path.isEmpty()) return path;
    if (eelDescriptor == LocalEelDescriptor.INSTANCE) return path;
    return EelNioBridgeServiceKt.asEelPath(Path.of(path)).toString();
  }
}