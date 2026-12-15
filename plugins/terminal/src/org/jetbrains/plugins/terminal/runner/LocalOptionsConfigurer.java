// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.terminal.runner;

// @spec community/plugins/terminal/openspec/specs/start-directory/spec.md

import com.intellij.execution.configuration.EnvironmentVariablesData;
import com.intellij.execution.wsl.WslPath;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.wm.ex.ProjectFrameCapabilitiesService;
import com.intellij.openapi.wm.ex.ProjectFrameCapability;
import com.intellij.openapi.wm.impl.IdeFrameGuests;
import com.intellij.platform.eel.EelDescriptor;
import com.intellij.platform.eel.EelPlatform;
import com.intellij.platform.eel.EelPlatformKt;
import com.intellij.platform.eel.provider.EelProviderUtil;
import com.intellij.platform.eel.provider.RemoteProjectPathProviderKt;
import com.intellij.terminal.ui.TerminalWidget;
import com.intellij.util.EnvironmentRestorer;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.util.system.OS;
import kotlin.Unit;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.plugins.terminal.ShellStartupOptions;
import org.jetbrains.plugins.terminal.ShellStartupOptionsKt;
import org.jetbrains.plugins.terminal.TerminalProjectOptionsProvider;
import org.jetbrains.plugins.terminal.TerminalStartupKt;
import org.jetbrains.plugins.terminal.startup.TerminalProcessType;
import org.jetbrains.plugins.terminal.util.TerminalEnvironment;

import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.jetbrains.plugins.terminal.TerminalStartupKt.buildStartupEelContext;
import static org.jetbrains.plugins.terminal.util.TerminalEnvironment.TERMINAL_EMULATOR;
import static org.jetbrains.plugins.terminal.util.TerminalEnvironment.TERM_SESSION_ID;
import static org.jetbrains.plugins.terminal.util.TerminalUtilKt.toExistentNioDirectory;

@ApiStatus.Internal
public final class LocalOptionsConfigurer {
  private static final Logger LOG = Logger.getInstance(LocalOptionsConfigurer.class);

  public static @NotNull ShellStartupOptions configureStartupOptions(@NotNull ShellStartupOptions baseOptions, @NotNull Project project) {
    Path requestedWorkingDirectory = findValidWorkingDirectory(baseOptions.getWorkingDirectory());
    boolean isRequestedWorkingDirectoryInvalid = baseOptions.getWorkingDirectory() != null && requestedWorkingDirectory == null;
    Path workingDir = requestedWorkingDirectory != null ? requestedWorkingDirectory : getDefaultStartingDirectory(project);
    Project contextProject = getContextProject(project, workingDir);
    List<String> initialCommand = getInitialCommand(baseOptions, contextProject, workingDir, isRequestedWorkingDirectoryInvalid);
    var eelContext = buildStartupEelContext(workingDir, initialCommand);
    Map<String, String> envs = getTerminalEnvironment(
      baseOptions.getEnvVariables(),
      baseOptions.getRemovedEnvVariables(),
      baseOptions.getProcessType(),
      contextProject,
      eelContext.getEelDescriptor(),
      eelContext.getPlatform(),
      eelContext.getShellCommand().getCommand()
    );

    TerminalWidget widget = baseOptions.getWidget();
    if (widget != null) {
      widget.setShellCommand(initialCommand);
    }

    return baseOptions.builder()
      .shellCommand(eelContext.getShellCommand().getCommand())
      .setFinalWorkingDirectoryEelPath(eelContext.getWorkingDirectory())
      .envVariables(envs)
      .modify(builder -> {
        builder.setInitialShellCommand(new InitialShellCommand(initialCommand));
        return Unit.INSTANCE;
      })
      .build();
  }

  /**
   * The project whose settings and customizers configure a process in {@code workingDirectory}: the frame guest of
   * {@code project} whose folder holds the directory, the deepest one, or else {@code project}.
   * The frame guests share the Terminal tool window of {@code project}, see {@link IdeFrameGuests}.
   */
  public static @NotNull Project getContextProject(@NotNull Project project, @Nullable String workingDirectory) {
    Path workingDir = findValidWorkingDirectory(workingDirectory);
    return workingDir != null ? getContextProject(project, workingDir) : project;
  }

  private static @NotNull Project getContextProject(@NotNull Project project, @NotNull Path workingDir) {
    Project contextProject = project;
    int contextDepth = -1;
    for (Project guest : IdeFrameGuests.frameGuestsOf(project)) {
      if (guest.isDisposed() || !guest.isInitialized()) continue;
      Path folder = RemoteProjectPathProviderKt.getRemoteProjectBaseNioPath(guest);
      if (folder != null && folder.getNameCount() > contextDepth && workingDir.startsWith(folder)) {
        contextProject = guest;
        contextDepth = folder.getNameCount();
      }
    }
    return contextProject;
  }

  private static @NotNull Path getDefaultStartingDirectory(@NotNull Project project) {
    // A frame owner shows the tabs of its frame guests, so a new tab starts as a tab of the active frame guest.
    Project activeProject = IdeFrameGuests.activeProjectOf(project);
    if (activeProject != project && !IdeFrameGuests.isFrameGuest(project)) {
      return getDefaultStartingDirectory(activeProject);
    }
    ProjectFrameCapabilitiesService capabilities = ApplicationManager.getApplication().getService(ProjectFrameCapabilitiesService.class);
    if (capabilities.has(project, ProjectFrameCapability.SUPPRESS_OWN_PROJECT_SETTINGS) || IdeFrameGuests.isHiddenGuest(project)) {
      // The project has no folder of the user, as the host of a workspace or a hidden guest of its frame.
      return TerminalStartupKt.getUserHomePathBlocking(EelProviderUtil.getEelDescriptor(project));
    }

    Path contextualStartingDirectory = toExistentNioDirectory(
      TerminalStartupKt.getContextualStartWorkingDirectoryBlocking(project),
      "Contextual directory"
    );
    if (contextualStartingDirectory != null) {
      return contextualStartingDirectory;
    }

    Path configuredStartingDirectory = toExistentNioDirectory(
      TerminalProjectOptionsProvider.getInstance(project).getStartingDirectory(),
      "Starting directory"
    );
    if (configuredStartingDirectory != null) {
      return configuredStartingDirectory;
    }

    Path defaultStartingDirectory = toExistentNioDirectory(
      TerminalProjectOptionsProvider.getInstance(project).getDefaultStartingDirectory(),
      "Default starting directory"
    );
    if (defaultStartingDirectory != null) {
      return defaultStartingDirectory;
    }

    Path projectPath = RemoteProjectPathProviderKt.getRemoteProjectBaseNioPath(project);
    if (projectPath != null) {
      return projectPath;
    }

    EelDescriptor projectDescriptor = EelProviderUtil.getEelDescriptor(project);
    return TerminalStartupKt.getUserHomePathBlocking(projectDescriptor);
  }

  /**
   * @param path can be null, incorrect path or path to the valid file or directory.
   * @return the provided path if it is a valid directory path or parent directory path if provided path points to a valid file.
   *
   * TODO Fix RevealFileInTerminalAction to pass directory (not file) and replace with toExistentNioDirectory.
   */
  private static @Nullable Path findValidWorkingDirectory(@Nullable String path) {
    if (path == null) return null;

    Path directoryPath;
    try {
      directoryPath = Path.of(path);
    }
    catch (InvalidPathException e) {
      return null;
    }

    if (!directoryPath.isAbsolute()) return null;

    if (Files.isDirectory(directoryPath)) {
      return directoryPath;
    }

    Path parentPath = directoryPath.getParent();
    if (parentPath != null && Files.isDirectory(parentPath)) {
      return parentPath;
    }

    return null;
  }

  private static @NotNull Map<String, String> getTerminalEnvironment(@NotNull Map<String, String> baseEnvs,
                                                                     @NotNull Set<String> removedEnvs,
                                                                     @NotNull TerminalProcessType processType,
                                                                     @NotNull Project project,
                                                                     @NotNull EelDescriptor eelDescriptor,
                                                                     @NotNull EelPlatform platform,
                                                                     @NotNull List<String> shellCommand) {
    final var isWindows = EelPlatformKt.isWindows(eelDescriptor.getOsFamily());

    Map<String, String> envs = ShellStartupOptionsKt.createEnvVariablesMap(eelDescriptor.getOsFamily());
    EnvironmentVariablesData envData = TerminalProjectOptionsProvider.getInstance(project).getEffectiveEnvData();
    if (envData.isPassParentEnvs()) {
      var parentEnvs = processType == TerminalProcessType.SHELL
                       ? TerminalStartupKt.fetchMinimalEnvironmentVariablesBlocking(eelDescriptor)
                       : TerminalStartupKt.fetchDefaultEnvironmentVariablesBlocking(eelDescriptor);
      envs.putAll(parentEnvs);
      EnvironmentRestorer.restoreOverriddenVars(envs);
      if (envs.isEmpty()) {
        LOG.warn("Empty parent environment for process type %s, shell command %s on (%s)"
                   .formatted(processType, shellCommand, eelDescriptor.getName()));
      }
      if (LOG.isDebugEnabled()) {
        LOG.debug("Parent environment for process type %s, shell command %s on (%s): %s"
                    .formatted(processType, shellCommand, eelDescriptor.getName(), envs));
      }
    }
    else {
      LOG.info("No parent environment passed");
    }

    for (String name : removedEnvs) {
      envs.remove(name);
    }
    envs.putAll(baseEnvs);
    if (!isWindows) {
      envs.put("TERM", "xterm-256color");
    }
    envs.put("COLORTERM", "truecolor");
    envs.put(TERMINAL_EMULATOR, "JetBrains-JediTerm");
    envs.put(TERM_SESSION_ID, UUID.randomUUID().toString());

    TerminalEnvironment.INSTANCE.setCharacterEncoding(platform, envs);

    // user-defined envs are already trust-filtered (IJPL-111912) and macro-expanded by getEffectiveEnvData()
    envs.putAll(envData.getEnvs());
    TerminalEnvironment.setWslEnv(eelDescriptor, shellCommand, envData, envs);
    return envs;
  }

  private static @NotNull List<String> getInitialCommand(
    @NotNull ShellStartupOptions options,
    @NotNull Project project,
    @NotNull Path workingDir,
    boolean isRequestedWorkingDirectoryInvalid
  ) {
    List<String> shellCommand = fixShellCommand(options.getShellCommand(), isRequestedWorkingDirectoryInvalid);
    if (shellCommand != null) {
      return shellCommand;
    }
    String shellPath = fixShellPath(getShellPath(project), workingDir);
    return LocalTerminalStartCommandBuilder.convertShellPathToCommand(shellPath, workingDir);
  }

  private static @Nullable List<String> fixShellCommand(
    @Nullable List<String> shellCommand,
    boolean isRequestedWorkingDirectoryInvalid
  ) {
    if (OS.CURRENT == OS.Windows && !TerminalStartupKt.shouldUseEelApi() &&
        isUnixPath(ContainerUtil.getFirstItem(shellCommand))) {
      return null; // use the default shell path
    }
    if (isRequestedWorkingDirectoryInvalid && isUnixPath(ContainerUtil.getFirstItem(shellCommand))) {
      // When switching between Host and DevContainer projects,
      // terminal tabs are stored in the same place (unfortunately).
      // Let's use the default shell path instead of the invalid stored shell path in such a case.
      return null;
    }
    return shellCommand;
  }

  private static @NotNull String fixShellPath(@NotNull String shellPath, @NotNull Path workingDirectory) {
    if (OS.CURRENT == OS.Windows && !TerminalStartupKt.shouldUseEelApi() && isUnixPath(shellPath)) {
      WslPath wslPath = WslPath.parseWindowsUncPath(workingDirectory.toString());
      if (wslPath != null) {
        return "wsl.exe --distribution " + wslPath.getDistributionId();
      }
    }
    return shellPath;
  }

  private static boolean isUnixPath(@Nullable String path) {
    return path != null && path.startsWith("/") && !path.startsWith("//") /* UNC path */;
  }

  private static @NotNull String getShellPath(@NotNull Project project) {
    return TerminalProjectOptionsProvider.getInstance(project).getShellPath();
  }
}
