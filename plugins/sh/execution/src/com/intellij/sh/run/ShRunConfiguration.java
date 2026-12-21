// Copyright 2000-2021 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.sh.run;

import com.intellij.execution.Executor;
import com.intellij.execution.configuration.EnvironmentVariablesData;
import com.intellij.execution.configurations.AsyncPathVerdictCache;
import com.intellij.execution.configurations.ConfigurationFactory;
import com.intellij.execution.configurations.LocatableConfigurationBase;
import com.intellij.execution.configurations.PathVerdict;
import com.intellij.execution.configurations.RefactoringListenerProvider;
import com.intellij.execution.configurations.RunConfiguration;
import com.intellij.execution.configurations.RunConfigurationWithTargetFile;
import com.intellij.execution.configurations.RunProfileState;
import com.intellij.execution.configurations.RuntimeConfigurationError;
import com.intellij.execution.configurations.RuntimeConfigurationException;
import com.intellij.execution.runners.ExecutionEnvironment;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.options.SettingsEditor;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.platform.eel.EelDescriptor;
import com.intellij.platform.eel.path.EelPath;
import com.intellij.platform.eel.path.EelPathException;
import com.intellij.platform.eel.provider.EelNioBridgeServiceKt;
import com.intellij.platform.eel.provider.LocalEelDescriptor;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.util.PsiUtilCore;
import com.intellij.refactoring.listeners.RefactoringElementAdapter;
import com.intellij.refactoring.listeners.RefactoringElementListener;
import com.intellij.util.PathUtil;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.intellij.openapi.util.io.FileUtil.toSystemDependentName;
import static com.intellij.openapi.util.text.StringUtilRt.notNullize;
import static com.intellij.platform.eel.provider.EelProviderUtil.getEelDescriptor;
import static com.intellij.sh.ShBundle.message;

public final class ShRunConfiguration extends LocatableConfigurationBase<ShRunConfigurationOptions>
  implements RefactoringListenerProvider, RunConfigurationWithTargetFile {
  ShRunConfiguration(@NotNull Project project, @NotNull ConfigurationFactory factory, @NotNull String name) {
    super(project, factory, name);
  }

  @Override
  protected @NotNull ShRunConfigurationOptions getOptions() {
    return (ShRunConfigurationOptions)super.getOptions();
  }

  @Override
  public @NotNull SettingsEditor<? extends RunConfiguration> getConfigurationEditor() {
    return ShRunConfigurationNewEditor.isEnabled()
           ? new ShRunConfigurationNewEditor(getProject())
           : new ShRunConfigurationEditor(getProject());
  }

  /**
   * Gives the configuration the default shell when the template has no interpreter.
   * The Add button of the run configuration dialog calls this method on the EDT, so the lookup shows modal progress.
   * When the user cancels the progress, the configuration keeps an empty interpreter.
   */
  @Override
  public void onNewConfigurationCreated() {
    super.onNewConfigurationCreated();
    if (!getInterpreterPath().isEmpty()) return;
    try {
      setInterpreterPath(EelNioBridgeServiceKt.asNioPath(ShShellDetection.getDefaultShellPathBlocking(getProject())).toString());
    }
    catch (ProcessCanceledException e) {
      // only the EDT shows the progress, so on another thread the cancel is not from the user
      if (!ApplicationManager.getApplication().isDispatchThread()) throw e;
    }
  }

  /**
   * Keeps only the cheap checks on the calling thread. The method can run after each typed character, so it must not touch the
   * file system. {@link AsyncPathVerdictCache} answers the existence question and the executable question, and it reports a problem
   * only for a verdict it already knows.
   */
  @Override
  public void checkConfiguration() throws RuntimeConfigurationException {
    AsyncPathVerdictCache cache = AsyncPathVerdictCache.getInstance();
    if (isExecuteScriptFile()) {
      Path scriptPath = toPathOrNull(getScriptPath());
      if (scriptPath == null) {
        throw new RuntimeConfigurationError(message("sh.run.script.not.found"));
      }
      PathVerdict script = cache.getVerdict(scriptPath);
      if (Boolean.FALSE.equals(script.getExists())) {
        throw new RuntimeConfigurationError(message("sh.run.script.not.found"));
      }
      if (ShBatchFile.isBatchRunOutsideWindows(getInterpreterPath(), getScriptPath(), computeEelDescriptor())) {
        throw new RuntimeConfigurationError(message("sh.run.batch.environment"));
      }
      if (ShBatchFile.isBatchRunInUnsupportedWorkingDirectory(getInterpreterPath(), getScriptPath(), getScriptWorkingDirectory(),
                                                              computeEelDescriptor())) {
        throw new RuntimeConfigurationError(message("sh.run.batch.unc.working.directory"));
      }
      if (StringUtil.isNotEmpty(getInterpreterPath()) || isInterpreterRequired()) {
        checkInterpreterConfiguration(computeEelDescriptor());
      }
    }
    else if (StringUtil.isEmptyOrSpaces(getScriptText())) {
      throw new RuntimeConfigurationError(message("sh.run.command.not.specified"));
    }
    Path workingDirectory = toPathOrNull(getScriptWorkingDirectory());
    if (workingDirectory == null || Boolean.FALSE.equals(cache.getVerdict(workingDirectory).getExists())) {
      throw new RuntimeConfigurationError(message("sh.run.working.dir.not.found"));
    }
  }

  @ApiStatus.Internal
  public void checkInterpreterConfiguration(@NotNull EelDescriptor target) throws RuntimeConfigurationError {
    var interpreterPath = getInterpreterEelPath(target);
    Path path;
    if (interpreterPath != null) {
      path = toNioPathOrNull(interpreterPath);
      if (path == null) return;
    }
    else {
      path = toPathOrNull(getInterpreterPath());
      if (path == null || !path.isAbsolute() || getEelDescriptor(path) != LocalEelDescriptor.INSTANCE) {
        if (isTerminalShellPath(getInterpreterPath())) return;
        throw new RuntimeConfigurationError(message("sh.run.interpreter.not.found"));
      }
    }

    var interpreter = AsyncPathVerdictCache.getInstance().getVerdict(path);
    if (Boolean.FALSE.equals(interpreter.getExists())) {
      throw new RuntimeConfigurationError(message("sh.run.interpreter.not.found"));
    }
    if (Boolean.FALSE.equals(interpreter.getExecutable())) {
      throw new RuntimeConfigurationError(message("sh.run.interpreter.should.be.executable"));
    }
  }

  /**
   * Returns {@code true} when the script file is not executable, so the configuration needs an interpreter path.
   * It returns {@code false} for a script file that does not exist.
   */
  boolean isInterpreterRequired() {
    Path scriptPath = isExecuteScriptFile() ? toPathOrNull(getScriptPath()) : null;
    if (scriptPath == null) return false;
    PathVerdict script = AsyncPathVerdictCache.getInstance().getVerdict(scriptPath);
    return !Boolean.FALSE.equals(script.getExists()) && Boolean.FALSE.equals(script.getExecutable());
  }

  /**
   * Returns the file name of the script path for a script file, and the command for a command.
   * Returns {@code null} when the script path or the command is blank.
   */
  @Override
  public @Nullable String suggestedName() {
    if (isExecuteScriptFile()) {
      String scriptPath = getScriptPath();
      return scriptPath.isBlank() ? null : PathUtil.getFileName(scriptPath);
    }
    String command = getScriptText().trim();
    return command.isEmpty() ? null : command;
  }

  /**
   * Returns {@code true} when the user did not change the name.
   * Unlike the base method, the result is also {@code true} without a suggested name when the script path is blank.
   * Thus the run configuration dialog gives a new configuration the name of its first command or script file.
   */
  @Override
  public boolean isGeneratedName() {
    return getOptions().isNameGenerated() && (suggestedName() != null || getScriptPath().isBlank());
  }

  /**
   * Tells if the terminal shell resolves {@code path} in its own environment. A shebang path such as {@code /bin/bash} is not absolute
   * on a Windows host, so the host has no file to check. The terminal of Git Bash resolves it.
   * A command name such as {@code zsh} or {@code powershell.exe} has no directory. The shell finds it on {@code PATH}.
   * The check uses this method only when the path is not an absolute path of the target environment.
   */
  private boolean isTerminalShellPath(@NotNull String path) {
    if (!isExecuteInTerminal()) return false;
    if (isCommandName(path)) return true;
    if (!path.startsWith("/")) return false;
    Path hostPath = toPathOrNull(path);
    return hostPath != null && !hostPath.isAbsolute();
  }

  /** Tells if {@code path} is a command name: it has no directory and no arguments. */
  private static boolean isCommandName(@NotNull String path) {
    return !path.isEmpty() && path.chars().noneMatch(c -> c == '/' || c == '\\' || Character.isWhitespace(c));
  }

  /**
   * The environment that runs the configuration: the environment of the working directory, then of the interpreter path,
   * then of the project.
   */
  @NotNull EelDescriptor computeEelDescriptor() {
    EelDescriptor eelDescriptor = nullizeIfLocal(toPathOrNull(getScriptWorkingDirectory()));
    if (eelDescriptor == null) {
      eelDescriptor = nullizeIfLocal(toPathOrNull(getInterpreterPath()));
    }
    return eelDescriptor != null ? eelDescriptor : getEelDescriptor(getProject());
  }

  private static @Nullable EelDescriptor nullizeIfLocal(@Nullable Path path) {
    if (path == null) return null;
    EelDescriptor eelDescriptor = getEelDescriptor(path);
    return eelDescriptor == LocalEelDescriptor.INSTANCE ? null : eelDescriptor;
  }

  /**
   * The interpreter path in the {@code target} environment. The path can be a nio path of the host that routes to {@code target}.
   * It can also be a path in the spelling of {@code target}, such as the {@code /usr/bin/env} of a shebang in a container.
   * Returns {@code null} when the path is not an absolute path of {@code target}, for example a plain name such as {@code bash}.
   */
  @ApiStatus.Internal
  public @Nullable EelPath getInterpreterEelPath(@NotNull EelDescriptor target) {
    String interpreterPath = getInterpreterPath();
    Path hostPath = toPathOrNull(interpreterPath);
    try {
      if (hostPath != null && hostPath.isAbsolute() && getEelDescriptor(hostPath).equals(target)) {
        return EelNioBridgeServiceKt.asEelPath(hostPath);
      }
      return EelPath.parse(interpreterPath, target);
    }
    catch (EelPathException e) {
      return null;
    }
  }

  /** The nio path of {@code path} for the file checks, or {@code null} when the host has no file system of its environment. */
  private static @Nullable Path toNioPathOrNull(@NotNull EelPath path) {
    try {
      return EelNioBridgeServiceKt.asNioPath(path);
    }
    catch (IllegalArgumentException e) {
      return null;
    }
  }

  private static @Nullable Path toPathOrNull(@NotNull String path) {
    if (path.isBlank()) return null;
    try {
      return Path.of(path);
    }
    catch (InvalidPathException e) {
      return null;
    }
  }

  @Override
  public @NotNull RunProfileState getState(@NotNull Executor executor, @NotNull ExecutionEnvironment environment) {
    return new ShRunConfigurationProfileState(environment.getProject(), this);
  }

  /**
   * Follows a rename or a move of the script file. The script file can be any file, such as a Python file with a shebang.
   * A working directory that is the directory of the script file follows the move too. Another working directory stays.
   */
  @Override
  public @Nullable RefactoringElementListener getRefactoringElementListener(PsiElement element) {
    if (!isExecuteScriptFile()) return null;
    String scriptPath = getScriptPath();
    if (StringUtil.isEmpty(scriptPath) || !(element instanceof PsiFile) ||
        !FileUtil.pathsEqual(scriptPath, getPathByElement(element))) return null;

    return new RefactoringElementAdapter() {
      private @Nullable String myPreviousWorkingDirectory;
      private @Nullable String myMovedWorkingDirectory;

      @Override
      protected void elementRenamedOrMoved(@NotNull PsiElement newElement) {
        myPreviousWorkingDirectory = null;
        myMovedWorkingDirectory = null;
        VirtualFile newFile = newElement instanceof PsiFile ? PsiUtilCore.getVirtualFile(newElement) : null;
        if (newFile == null) return;
        VirtualFile newDirectory = newFile.getParent();
        String oldDirectory = PathUtil.getParentPath(FileUtil.toSystemIndependentName(getScriptPath()));
        String workingDirectory = getScriptWorkingDirectory();
        if (newDirectory != null && FileUtil.pathsEqual(workingDirectory, oldDirectory) &&
            !workingDirectory.equals(newDirectory.getPath())) {
          myPreviousWorkingDirectory = workingDirectory;
          setScriptWorkingDirectory(newDirectory.getPath());
          myMovedWorkingDirectory = getScriptWorkingDirectory();
        }
        setScriptPath(newFile.getPath());
      }

      @Override
      public void undoElementMovedOrRenamed(@NotNull PsiElement newElement, @NotNull String oldQualifiedName) {
        String restoredPath = newElement instanceof PsiFile ? getPathByElement(newElement) : null;
        if (restoredPath == null) return;
        if (myPreviousWorkingDirectory != null && getScriptWorkingDirectory().equals(myMovedWorkingDirectory)) {
          setScriptWorkingDirectory(myPreviousWorkingDirectory);
        }
        setScriptPath(restoredPath);
      }
    };
  }

  private static @Nullable String getPathByElement(@NotNull PsiElement element) {
    VirtualFile vfile = PsiUtilCore.getVirtualFile(element);
    if (vfile == null) return null;
    return vfile.getPath();
  }

  /** Restores the spelling of the user from the stored system-independent path and the independence mark. */
  private static @NotNull String restorePath(@Nullable String path, boolean independent) {
    String value = notNullize(path);
    return independent ? value : toSystemDependentName(value);
  }

  private static boolean isSystemIndependent(@NotNull String path) {
    return FileUtil.toSystemIndependentName(path).equals(path);
  }

  public String getScriptText() {
    return notNullize(getOptions().getScriptText());
  }

  public void setScriptText(String scriptText) {
    getOptions().setScriptText(scriptText);
  }

  /**
   * The name of the shell that runs the script text, such as {@code bash}. An empty name means the default shell.
   * The run configuration editors do not show it. A Markdown code block sets it from its language.
   */
  public @NotNull String getScriptTextShell() {
    return notNullize(getOptions().getScriptTextShell());
  }

  public void setScriptTextShell(@NotNull String scriptTextShell) {
    getOptions().setScriptTextShell(scriptTextShell.trim());
  }

  /**
   * Tells if the run of a Markdown code block created this configuration.
   * The run of a code block reuses only such a configuration. The run configuration editors do not show it.
   */
  public boolean isMarkdownCodeBlock() {
    return getOptions().getMarkdownCodeBlock();
  }

  public void setMarkdownCodeBlock(boolean markdownCodeBlock) {
    getOptions().setMarkdownCodeBlock(markdownCodeBlock);
  }

  public String getScriptPath() {
    return restorePath(getOptions().getScriptPath(), getOptions().getIndependentScriptPath());
  }

  public void setScriptPath(@NotNull String scriptPath) {
    String value = scriptPath.trim();
    getOptions().setIndependentScriptPath(isSystemIndependent(value));
    getOptions().setScriptPath(FileUtil.toSystemIndependentName(value));
  }

  public String getScriptOptions() {
    return notNullize(getOptions().getScriptOptions());
  }

  public void setScriptOptions(@NotNull String scriptOptions) {
    getOptions().setScriptOptions(scriptOptions.trim());
  }

  public String getScriptWorkingDirectory() {
    return restorePath(getOptions().getScriptWorkingDirectory(), getOptions().getIndependentScriptWorkingDirectory());
  }

  public void setScriptWorkingDirectory(String scriptWorkingDirectory) {
    String value = scriptWorkingDirectory.trim();
    getOptions().setIndependentScriptWorkingDirectory(isSystemIndependent(value));
    getOptions().setScriptWorkingDirectory(FileUtil.toSystemIndependentName(value));
  }

  public boolean isExecuteInTerminal() {
    return getOptions().getExecuteInTerminal();
  }

  public void setExecuteInTerminal(boolean executeInTerminal) {
    getOptions().setExecuteInTerminal(executeInTerminal);
  }

  /** A configuration that runs the inline script text instead of a file has no file of its own. */
  @Override
  public @Nullable VirtualFile getTargetFile() {
    String scriptPath = getScriptPath();
    if (!isExecuteScriptFile() || scriptPath.isBlank()) {
      return null;
    }
    return LocalFileSystem.getInstance().findFileByPath(FileUtil.toSystemIndependentName(scriptPath));
  }

  public boolean isExecuteScriptFile() {
    return getOptions().getExecuteScriptFile();
  }

  public void setExecuteScriptFile(boolean executeScriptFile) {
    getOptions().setExecuteScriptFile(executeScriptFile);
  }

  public EnvironmentVariablesData getEnvData() {
    ShEnvironmentVariablesOptions envs = getOptions().getEnvs();
    Map<String, String> map = new LinkedHashMap<>();
    for (ShEnvironmentVariable variable : envs.getEnvs()) {
      String name = variable.getName();
      String value = variable.getValue();
      if (name != null && value != null) {
        map.put(name, value);
      }
    }
    return EnvironmentVariablesData.create(map, envs.getPassParentEnvs());
  }

  public void setEnvData(EnvironmentVariablesData envData) {
    // a clone shares the nested state with its template, so replace the object instead of a mutation in place
    ShEnvironmentVariablesOptions envs = new ShEnvironmentVariablesOptions();
    envs.setPassParentEnvs(envData.isPassParentEnvs());
    List<ShEnvironmentVariable> variables = new ArrayList<>();
    for (Map.Entry<String, String> entry : envData.getEnvs().entrySet()) {
      variables.add(new ShEnvironmentVariable(entry.getKey(), entry.getValue()));
    }
    envs.setEnvs(variables);
    getOptions().setEnvs(envs);
  }

  public String getInterpreterPath() {
    return restorePath(getOptions().getInterpreterPath(), getOptions().getIndependentInterpreterPath());
  }

  public void setInterpreterPath(@NotNull String interpreterPath) {
    String value = interpreterPath.trim();
    getOptions().setIndependentInterpreterPath(isSystemIndependent(value));
    getOptions().setInterpreterPath(FileUtil.toSystemIndependentName(value));
  }

  public String getInterpreterOptions() {
    return notNullize(getOptions().getInterpreterOptions());
  }

  public void setInterpreterOptions(@NotNull String interpreterOptions) {
    getOptions().setInterpreterOptions(interpreterOptions.trim());
  }
}
