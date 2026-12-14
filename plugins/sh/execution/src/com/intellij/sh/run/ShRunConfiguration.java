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
import com.intellij.openapi.options.SettingsEditor;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.InvalidDataException;
import com.intellij.openapi.util.JDOMExternalizerUtil;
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
import org.jdom.Element;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NonNls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;

import static com.intellij.openapi.util.io.FileUtil.toSystemDependentName;
import static com.intellij.openapi.util.text.StringUtilRt.notNullize;
import static com.intellij.platform.eel.provider.EelProviderUtil.getEelDescriptor;
import static com.intellij.sh.ShBundle.message;

public final class ShRunConfiguration extends LocatableConfigurationBase
  implements RefactoringListenerProvider, RunConfigurationWithTargetFile {
  private static final @NonNls String TAG_PREFIX = "INDEPENDENT_";
  private static final @NonNls String SCRIPT_TEXT_TAG = "SCRIPT_TEXT";
  private static final @NonNls String SCRIPT_PATH_TAG = "SCRIPT_PATH";
  private static final @NonNls String SCRIPT_OPTIONS_TAG = "SCRIPT_OPTIONS";
  private static final @NonNls String SCRIPT_WORKING_DIRECTORY_TAG = "SCRIPT_WORKING_DIRECTORY";
  private static final @NonNls String INTERPRETER_PATH_TAG = "INTERPRETER_PATH";
  private static final @NonNls String INTERPRETER_OPTIONS_TAG = "INTERPRETER_OPTIONS";
  private static final @NonNls String INTERPRETER_FROM_FILE_TAG = "INTERPRETER_FROM_FILE";
  private static final @NonNls String EXECUTE_IN_TERMINAL_TAG = "EXECUTE_IN_TERMINAL";
  private static final @NonNls String EXECUTE_SCRIPT_FILE_TAG = "EXECUTE_SCRIPT_FILE";
  private static final @NonNls String SCRIPT_TEXT_SHELL_TAG = "SCRIPT_TEXT_SHELL";
  private static final @NonNls String MARKDOWN_CODE_BLOCK_TAG = "MARKDOWN_CODE_BLOCK";

  private String myScriptText = "";
  private String myScriptTextShell = "";
  private String myScriptPath = "";
  private String myScriptOptions = "";
  private String myInterpreterPath = "";
  private String myInterpreterOptions = "";
  private boolean myInterpreterFromFile = false;
  private String myScriptWorkingDirectory = "";
  private boolean myExecuteInTerminal = true;
  private boolean myExecuteScriptFile = true;
  private boolean myMarkdownCodeBlock = false;
  private EnvironmentVariablesData myEnvData = EnvironmentVariablesData.DEFAULT;

  ShRunConfiguration(@NotNull Project project, @NotNull ConfigurationFactory factory, @NotNull String name) {
    super(project, factory, name);
  }

  @Override
  public @NotNull SettingsEditor<? extends RunConfiguration> getConfigurationEditor() {
    return ShRunConfigurationNewEditor.isEnabled()
           ? new ShRunConfigurationNewEditor(getProject())
           : new ShRunConfigurationEditor(getProject());
  }

  /**
   * Keeps only the cheap checks on the calling thread. The method can run after each typed character, so it must not touch the
   * file system. {@link AsyncPathVerdictCache} answers the existence question and the executable question, and it reports a problem
   * only for a verdict it already knows.
   */
  @Override
  public void checkConfiguration() throws RuntimeConfigurationException {
    AsyncPathVerdictCache cache = AsyncPathVerdictCache.getInstance();
    if (myExecuteScriptFile) {
      Path scriptPath = toPathOrNull(myScriptPath);
      if (scriptPath == null) {
        throw new RuntimeConfigurationError(message("sh.run.script.not.found"));
      }
      PathVerdict script = cache.getVerdict(scriptPath);
      if (Boolean.FALSE.equals(script.getExists())) {
        throw new RuntimeConfigurationError(message("sh.run.script.not.found"));
      }
      if (StringUtil.isNotEmpty(myInterpreterPath) || isInterpreterRequired()) {
        checkInterpreterConfiguration(computeEelDescriptor());
      }
    }
    else if (StringUtil.isEmptyOrSpaces(myScriptText)) {
      throw new RuntimeConfigurationError(message("sh.run.command.not.specified"));
    }
    Path workingDirectory = toPathOrNull(myScriptWorkingDirectory);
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
      path = toPathOrNull(myInterpreterPath);
      if (path == null || !path.isAbsolute() || getEelDescriptor(path) != LocalEelDescriptor.INSTANCE) {
        if (isTerminalShellPath(myInterpreterPath)) return;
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
    Path scriptPath = myExecuteScriptFile ? toPathOrNull(myScriptPath) : null;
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
    if (myExecuteScriptFile) {
      return myScriptPath.isBlank() ? null : PathUtil.getFileName(myScriptPath);
    }
    String command = notNullize(myScriptText).trim();
    return command.isEmpty() ? null : command;
  }

  /**
   * Returns {@code true} when the user did not change the name.
   * Unlike the base method, the result is also {@code true} without a suggested name when the script path is blank.
   * Thus the run configuration dialog gives a new configuration the name of its first command or script file.
   */
  @Override
  public boolean isGeneratedName() {
    return getOptions().isNameGenerated() && (suggestedName() != null || myScriptPath.isBlank());
  }

  /**
   * Tells if the terminal shell resolves {@code path} in its own environment. A shebang path such as {@code /bin/bash} is not absolute
   * on a Windows host, so the host has no file to check. The terminal of Git Bash resolves it.
   * A command name such as {@code zsh} or {@code powershell.exe} has no directory. The shell finds it on {@code PATH}.
   * The default shell of the terminal settings can be such a name.
   * The check uses this method only when the path is not an absolute path of the target environment.
   */
  private boolean isTerminalShellPath(@NotNull String path) {
    if (!myExecuteInTerminal) return false;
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
    EelDescriptor eelDescriptor = nullizeIfLocal(toPathOrNull(myScriptWorkingDirectory));
    if (eelDescriptor == null) {
      eelDescriptor = nullizeIfLocal(toPathOrNull(myInterpreterPath));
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
    Path hostPath = toPathOrNull(myInterpreterPath);
    try {
      if (hostPath != null && hostPath.isAbsolute() && getEelDescriptor(hostPath).equals(target)) {
        return EelNioBridgeServiceKt.asEelPath(hostPath);
      }
      return EelPath.parse(myInterpreterPath, target);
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

  @Override
  public void writeExternal(@NotNull Element element) {
    super.writeExternal(element);
    JDOMExternalizerUtil.writeField(element, SCRIPT_TEXT_TAG, myScriptText);
    writePathWithMetadata(element, myScriptPath, SCRIPT_PATH_TAG);
    JDOMExternalizerUtil.writeField(element, SCRIPT_OPTIONS_TAG, myScriptOptions);
    writePathWithMetadata(element, myScriptWorkingDirectory, SCRIPT_WORKING_DIRECTORY_TAG);
    writePathWithMetadata(element, myInterpreterPath, INTERPRETER_PATH_TAG);
    JDOMExternalizerUtil.writeField(element, INTERPRETER_OPTIONS_TAG, myInterpreterOptions);
    if (myInterpreterFromFile) {
      JDOMExternalizerUtil.writeField(element, INTERPRETER_FROM_FILE_TAG, Boolean.TRUE.toString());
    }
    JDOMExternalizerUtil.writeField(element, EXECUTE_IN_TERMINAL_TAG, String.valueOf(myExecuteInTerminal));
    JDOMExternalizerUtil.writeField(element, EXECUTE_SCRIPT_FILE_TAG, String.valueOf(myExecuteScriptFile));
    if (!myScriptTextShell.isEmpty()) {
      JDOMExternalizerUtil.writeField(element, SCRIPT_TEXT_SHELL_TAG, myScriptTextShell);
    }
    if (myMarkdownCodeBlock) {
      JDOMExternalizerUtil.writeField(element, MARKDOWN_CODE_BLOCK_TAG, Boolean.TRUE.toString());
    }
    myEnvData.writeExternal(element);
  }

  @Override
  public void readExternal(@NotNull Element element) throws InvalidDataException {
    super.readExternal(element);
    myScriptText = readStringTagValue(element, SCRIPT_TEXT_TAG);
    myScriptTextShell = readStringTagValue(element, SCRIPT_TEXT_SHELL_TAG);
    myScriptPath = readPathWithMetadata(element, SCRIPT_PATH_TAG);
    myScriptOptions = readStringTagValue(element, SCRIPT_OPTIONS_TAG);
    myScriptWorkingDirectory = readPathWithMetadata(element, SCRIPT_WORKING_DIRECTORY_TAG);
    myInterpreterPath = readPathWithMetadata(element, INTERPRETER_PATH_TAG);
    myInterpreterOptions = readStringTagValue(element, INTERPRETER_OPTIONS_TAG);
    myInterpreterFromFile = Boolean.parseBoolean(JDOMExternalizerUtil.readField(element, INTERPRETER_FROM_FILE_TAG));
    myExecuteInTerminal = Boolean.parseBoolean(JDOMExternalizerUtil.readField(element, EXECUTE_IN_TERMINAL_TAG, Boolean.TRUE.toString()));
    myExecuteScriptFile = Boolean.parseBoolean(JDOMExternalizerUtil.readField(element, EXECUTE_SCRIPT_FILE_TAG, Boolean.TRUE.toString()));
    myMarkdownCodeBlock = Boolean.parseBoolean(JDOMExternalizerUtil.readField(element, MARKDOWN_CODE_BLOCK_TAG));
    myEnvData = EnvironmentVariablesData.readExternal(element);
  }

  /**
   * Follows a rename or a move of the script file. The script file can be any file, such as a Python file with a shebang.
   * A working directory that is the directory of the script file follows the move too. Another working directory stays.
   */
  @Override
  public @Nullable RefactoringElementListener getRefactoringElementListener(PsiElement element) {
    if (!myExecuteScriptFile) return null;
    if (StringUtil.isEmpty(myScriptPath) || !(element instanceof PsiFile) ||
        !FileUtil.pathsEqual(myScriptPath, getPathByElement(element))) return null;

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
        String oldDirectory = PathUtil.getParentPath(FileUtil.toSystemIndependentName(myScriptPath));
        if (newDirectory != null && FileUtil.pathsEqual(myScriptWorkingDirectory, oldDirectory) &&
            !myScriptWorkingDirectory.equals(newDirectory.getPath())) {
          myPreviousWorkingDirectory = myScriptWorkingDirectory;
          setScriptWorkingDirectory(newDirectory.getPath());
          myMovedWorkingDirectory = myScriptWorkingDirectory;
        }
        setScriptPath(newFile.getPath());
      }

      @Override
      public void undoElementMovedOrRenamed(@NotNull PsiElement newElement, @NotNull String oldQualifiedName) {
        String restoredPath = newElement instanceof PsiFile ? getPathByElement(newElement) : null;
        if (restoredPath == null) return;
        if (myPreviousWorkingDirectory != null && myScriptWorkingDirectory.equals(myMovedWorkingDirectory)) {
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

  private static void writePathWithMetadata(@NotNull Element element, @NotNull String path, @NotNull String pathTag) {
    String systemIndependentPath = FileUtil.toSystemIndependentName(path);
    JDOMExternalizerUtil.writeField(element, TAG_PREFIX + pathTag, Boolean.toString(systemIndependentPath.equals(path)));
    JDOMExternalizerUtil.writeField(element, pathTag, systemIndependentPath);
  }

  private static String readPathWithMetadata(@NotNull Element element, @NotNull String pathTag) {
    return Boolean.parseBoolean(JDOMExternalizerUtil.readField(element, TAG_PREFIX + pathTag))
           ? readStringTagValue(element, pathTag)
           : toSystemDependentName(readStringTagValue(element, pathTag));
  }

  private static @NotNull String readStringTagValue(@NotNull Element element, @NotNull String tagName) {
    return notNullize(JDOMExternalizerUtil.readField(element, tagName), "");
  }

  public String getScriptText() {
    return myScriptText;
  }

  public void setScriptText(String scriptText) {
    myScriptText = scriptText;
  }

  /**
   * The name of the shell that runs the script text, such as {@code bash}. An empty name means the default shell.
   * The run configuration editors do not show it. A Markdown code block sets it from its language.
   */
  public @NotNull String getScriptTextShell() {
    return myScriptTextShell;
  }

  public void setScriptTextShell(@NotNull String scriptTextShell) {
    myScriptTextShell = scriptTextShell.trim();
  }

  /**
   * Tells if the run of a Markdown code block created this configuration.
   * The run of a code block reuses only such a configuration. The run configuration editors do not show it.
   */
  public boolean isMarkdownCodeBlock() {
    return myMarkdownCodeBlock;
  }

  public void setMarkdownCodeBlock(boolean markdownCodeBlock) {
    myMarkdownCodeBlock = markdownCodeBlock;
  }

  public String getScriptPath() {
    return myScriptPath;
  }

  public void setScriptPath(@NotNull String scriptPath) {
    myScriptPath = scriptPath.trim();
  }

  public String getScriptOptions() {
    return myScriptOptions;
  }

  public void setScriptOptions(@NotNull String scriptOptions) {
    myScriptOptions = scriptOptions.trim();
  }

  public String getScriptWorkingDirectory() {
    return myScriptWorkingDirectory;
  }

  public void setScriptWorkingDirectory(String scriptWorkingDirectory) {
    myScriptWorkingDirectory = scriptWorkingDirectory.trim();
  }

  public boolean isExecuteInTerminal() {
    return myExecuteInTerminal;
  }

  public void setExecuteInTerminal(boolean executeInTerminal) {
    myExecuteInTerminal = executeInTerminal;
  }

  /** A configuration that runs the inline script text instead of a file has no file of its own. */
  @Override
  public @Nullable VirtualFile getTargetFile() {
    if (!myExecuteScriptFile || myScriptPath.isBlank()) {
      return null;
    }
    return LocalFileSystem.getInstance().findFileByPath(FileUtil.toSystemIndependentName(myScriptPath));
  }

  public boolean isExecuteScriptFile() {
    return myExecuteScriptFile;
  }

  public void setExecuteScriptFile(boolean executeScriptFile) {
    myExecuteScriptFile = executeScriptFile;
  }

  public EnvironmentVariablesData getEnvData() {
    return myEnvData;
  }

  public void setEnvData(EnvironmentVariablesData envData) {
    myEnvData = envData;
  }

  public String getInterpreterPath() {
    return myInterpreterPath;
  }

  /** A change of the interpreter path clears {@link #isInterpreterFromFile()}. */
  public void setInterpreterPath(@NotNull String interpreterPath) {
    String value = interpreterPath.trim();
    if (!value.equals(myInterpreterPath)) {
      myInterpreterFromFile = false;
    }
    myInterpreterPath = value;
  }

  public String getInterpreterOptions() {
    return myInterpreterOptions;
  }

  /** A change of the interpreter options clears {@link #isInterpreterFromFile()}. */
  public void setInterpreterOptions(@NotNull String interpreterOptions) {
    String value = interpreterOptions.trim();
    if (!value.equals(myInterpreterOptions)) {
      myInterpreterFromFile = false;
    }
    myInterpreterOptions = value;
  }

  /**
   * Tells if the interpreter and its options come from the script file: from its shebang, or the default shell for a file without one.
   * A run from the gutter then gives a temporary configuration the interpreter of the current shebang.
   * An edit of the interpreter or of its options clears the mark, so the run keeps the choice of the user.
   * The run configuration editors do not show it.
   */
  public boolean isInterpreterFromFile() {
    return myInterpreterFromFile;
  }

  /** Sets the interpreter and its options that the script file gives, and sets {@link #isInterpreterFromFile()}. */
  public void setInterpreterFromFile(@NotNull String interpreterPath, @NotNull String interpreterOptions) {
    myInterpreterPath = interpreterPath.trim();
    myInterpreterOptions = interpreterOptions.trim();
    myInterpreterFromFile = true;
  }
}
