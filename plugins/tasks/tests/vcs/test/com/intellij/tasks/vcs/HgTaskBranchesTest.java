// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.tasks.vcs;

import com.intellij.dvcs.repo.Repository;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vcs.ProjectLevelVcsManager;
import com.intellij.openapi.vcs.impl.ProjectLevelVcsManagerImpl;
import com.intellij.openapi.vfs.StandardFileSystems;
import com.intellij.testFramework.junit5.TestApplication;
import hg4idea.test.HgExecutor;
import hg4idea.test.HgPlatformTestContext;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.io.TempDir;
import org.zmlx.hg4idea.HgGlobalSettings;
import org.zmlx.hg4idea.HgVcs;
import org.zmlx.hg4idea.repo.HgRepository;
import org.zmlx.hg4idea.util.HgUtil;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Objects;

import static com.intellij.openapi.vcs.Executor.cd;
import static com.intellij.openapi.vcs.Executor.touch;
import static hg4idea.test.HgExecutor.hg;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.zmlx.hg4idea.util.HgUtil.DOT_HG;

@TestApplication
public class HgTaskBranchesTest extends TaskBranchesTest {
  @TempDir
  Path myTempDir;

  @BeforeEach
  void setUp() throws IOException {
    myTempDir = myTempDir.toRealPath();
    HgVcs hgVcs = Objects.requireNonNull(HgVcs.getInstance(getProject()));
    hgVcs.getProjectSettings().setCheckIncomingOutgoing(false);
    HgGlobalSettings.getInstance().setHgExecutable(HgExecutor.getHgExecutable());
  }

  @NotNull
  @Override
  protected Repository initRepository(@NotNull String name) {
    String tempDirectory = myTempDir.toString();
    String root = tempDirectory + "/" + name;
    assertTrue(new File(root).mkdirs());
    HgPlatformTestContext.initRepo(root);
    touch("a.txt");
    hg("add a.txt");
    hg("commit -m another -u abc");
    hg("up -r 0");
    Project project = getProject();
    ProjectLevelVcsManagerImpl vcsManager = (ProjectLevelVcsManagerImpl)ProjectLevelVcsManager.getInstance(project);
    HgVcs hgVcs = HgVcs.getInstance(project);
    assert hgVcs != null;
    vcsManager.setDirectoryMapping(root, HgVcs.VCS_NAME);
    assertNotNull(StandardFileSystems.local().refreshAndFindFileByPath(new File(root, DOT_HG).getAbsolutePath()));

    HgRepository repository =
      HgUtil.getRepositoryManager(project).getRepositoryForRoot(StandardFileSystems.local().findFileByPath(new File(root).getAbsolutePath()));
    assertNotNull(repository, "Couldn't find repository for root " + root);
    return repository;
  }

  @Override
  protected void createAndCommitChanges(@NotNull Repository repository) {
    cd(repository.getRoot());
    touch("foo.txt");
    hg("add foo.txt");
    hg("commit -m another -u abc");
    repository.update();
  }

  @NotNull
  @Override
  protected String getDefaultBranchName() {
    return "default";
  }

  @Override
  protected int getNumberOfBranches(@NotNull Repository repository) {
    if (!(repository instanceof HgRepository)) return 0;
    return ((HgRepository)repository).getOpenedBranches().size() +
           ((HgRepository)repository).getBookmarks().size();
  }
}

