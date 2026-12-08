// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package git4idea.roots;

import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vcs.VcsKey;
import com.intellij.openapi.vcs.VcsRootChecker;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.platform.eel.EelDescriptor;
import com.intellij.platform.eel.provider.EelMachineProviderUtil;
import com.intellij.platform.eel.provider.EelProviderUtil;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.vcsUtil.VcsUtil;
import git4idea.GitUtil;
import git4idea.GitVcs;
import git4idea.commands.Git;
import git4idea.commands.GitCommand;
import git4idea.commands.GitLineHandler;
import git4idea.repo.GitModulesFileReader;
import git4idea.repo.GitRepositoryFiles;
import git4idea.repo.GitSubmoduleInfo;
import org.jetbrains.annotations.NotNull;

import java.nio.file.Path;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CancellationException;

final class GitRootChecker extends VcsRootChecker {
  @Override
  public boolean isRoot(@NotNull VirtualFile path) {
    VirtualFile child = path.findChild(GitUtil.DOT_GIT);
    return child != null && child.isValid() && // fast check without refreshing the VFS
           GitUtil.isGitRoot(path.toNioPath());
  }

  @Override
  public boolean validateRoot(@NotNull Project project, @NotNull VirtualFile file) {
    // A registered mapping outside the project's own Eel target can never start a Git process there (IJPL-263161).
    return belongsToProjectTarget(project, file) && validateRoot(file);
  }

  @Override
  public boolean validateRoot(@NotNull VirtualFile file) {
    return GitUtil.isGitRoot(file.toNioPath());
  }

  @Override
  public @NotNull VcsKey getSupportedVcs() {
    return GitVcs.getKey();
  }

  @Override
  public boolean isVcsDir(@NotNull String dirName) {
    return dirName.equalsIgnoreCase(GitUtil.DOT_GIT);
  }

  @Override
  public boolean isIgnored(@NotNull Project project, VirtualFile root, @NotNull VirtualFile checkForIgnore) {
    if (!belongsToProjectTarget(project, root)) {
      // Git cannot start with a working directory from another Eel target (IJPL-263161).
      // Treat the candidate as ignored so the caller does not register it as a VCS root.
      return true;
    }

    // check-ignore was introduced in 1.8.2,
    // executing the command for older Gits will fail with exit code 1, which we'll treat as "not ignored" for simplicity
    GitLineHandler handler = new GitLineHandler(project, root, GitCommand.CHECK_IGNORE);
    handler.addParameters("--quiet"); // Don't output anything, just set exit status: 0 if ignored
    handler.addRelativeFiles(Collections.singletonList(checkForIgnore));
    return Git.getInstance().runCommand(handler).success();
  }

  private static boolean belongsToProjectTarget(@NotNull Project project, @NotNull VirtualFile root) {
    EelDescriptor projectDescriptor = EelProviderUtil.getEelDescriptor(project);
    EelDescriptor rootDescriptor = EelProviderUtil.getEelDescriptor(root.toNioPath());
    return belongsToSameTarget(projectDescriptor, rootDescriptor);
  }

  private static boolean belongsToSameTarget(@NotNull EelDescriptor projectDescriptor, @NotNull EelDescriptor rootDescriptor) {
    return EelMachineProviderUtil.equalsMayBeUsingMachine(rootDescriptor, projectDescriptor);
  }

  @Override
  public @NotNull List<VirtualFile> suggestDependentRoots(@NotNull VirtualFile vcsRoot) {
    try {
      Path submoduleFile = vcsRoot.toNioPath().resolve(GitRepositoryFiles.SUBMODULES_FILE);
      Collection<GitSubmoduleInfo> submoduleInfos = new GitModulesFileReader().read(submoduleFile);

      return ContainerUtil.mapNotNull(submoduleInfos, info -> {
        return VcsUtil.getFilePath(vcsRoot, info.getPath()).getVirtualFile();
      });
    }
    catch (CancellationException e) {
      throw e;
    }
    catch (Exception e) {
      Logger.getInstance(GitRootChecker.class).warn(e);
      return Collections.emptyList();
    }
  }
}
