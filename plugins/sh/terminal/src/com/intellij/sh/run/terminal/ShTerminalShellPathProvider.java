package com.intellij.sh.run.terminal;

import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.SystemInfo;
import com.intellij.openapi.util.io.NioFiles;
import com.intellij.sh.run.ShDefaultShellPathProvider;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.plugins.terminal.runner.LocalTerminalStartCommandBuilder;
import org.jetbrains.plugins.terminal.settings.TerminalWorkspaceOptionsProvider;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static com.intellij.openapi.progress.CoroutinesKt.runBlockingMaybeCancellable;

final class ShTerminalShellPathProvider implements ShDefaultShellPathProvider {
  private final Project myProject;

  ShTerminalShellPathProvider(Project project) {
    myProject = project;
  }

  @Override
  public @NotNull String getDefaultShell() {
    TerminalWorkspaceOptionsProvider options = TerminalWorkspaceOptionsProvider.getInstance(myProject);
    String shellPath = runBlockingMaybeCancellable((scope, continuation) -> options.getShellCommandLine(continuation));
    if (shellPath != null) {
      return shellPath;
    }
    return findDefaultShellPath();
  }

  @Override
  public @Nullable String getDefaultShellExecutable() {
    List<String> shellCommand = LocalTerminalStartCommandBuilder.convertShellPathToCommand(getDefaultShell());
    return shellCommand.isEmpty() ? null : shellCommand.get(0);
  }

  private static @NotNull String findDefaultShellPath() {
    if (SystemInfo.isWindows) {
      return "powershell.exe";
    }
    String shell = System.getenv("SHELL");
    Path shellPath = shell != null ? NioFiles.toPath(shell) : null;
    if (shellPath != null && Files.exists(shellPath)) {
      return shell;
    }
    Path bashPath = NioFiles.toPath("/bin/bash");
    if (bashPath != null && Files.exists(bashPath)) {
      return bashPath.toString();
    }
    return "/bin/sh";
  }

}
