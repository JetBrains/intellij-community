// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package org.jetbrains.idea.svn;

import com.intellij.openapi.vcs.FileStatus;
import com.intellij.openapi.vcs.VcsConfiguration;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.idea.svn.SvnFixture.SubTree;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.util.List;
import java.util.Objects;

import static com.intellij.util.containers.ContainerUtil.ar;
import static com.intellij.util.containers.ContainerUtil.map;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.jetbrains.idea.svn.SvnFixture.svnFixture;
import static org.jetbrains.idea.svn.SvnUtil.parseUrl;
import static org.junit.jupiter.api.Assertions.assertEquals;

@TestApplication
public class SvnExternalCommitNoticedTest {
  private final TestFixture<SvnFixture> svnFixture = svnFixture();

  @BeforeEach
  public void before() throws Exception {
    SvnFixture fixture = svnFixture.get();
    fixture.enableSilentOperation(VcsConfiguration.StandardConfirmation.ADD);
    fixture.enableSilentOperation(VcsConfiguration.StandardConfirmation.REMOVE);
  }

  @Test
  public void testSimpleCommit() throws Exception {
    SvnFixture fixture = svnFixture.get();
    final SubTree tree = fixture.new SubTree(fixture.getWorkingCopyDir());
    fixture.checkin();

    fixture.editFileInCommand(tree.myS1File, "test1");
    fixture.editFileInCommand(tree.myS2File, "test2");
    fixture.editFileInCommand(tree.myTargetFiles.get(1), "target1");
    fixture.refreshChanges();
    assertChanges(3);

    fixture.checkin();
    fixture.refreshVfs();
    fixture.getChangeListManager().ensureUpToDate();
    assertNoChanges();
  }

  @Test
  public void testRenameDirCommit() throws Exception {
    SvnFixture fixture = svnFixture.get();
    final SubTree tree = fixture.new SubTree(fixture.getWorkingCopyDir());
    fixture.checkin();

    fixture.renameFileInCommand(tree.myTargetDir, "aabbcc");
    fixture.refreshChanges();
    assertChanges(tree.myTargetFiles.size() + 1);

    fixture.checkin();

    fixture.refreshVfs();
    fixture.getChangeListManager().ensureUpToDate();
    assertNoChanges();
  }

  @Test
  public void testExternalSwitch() throws Exception {
    SvnFixture fixture = svnFixture.get();
    final String branchUrl = fixture.prepareBranchesStructure();
    final SubTree tree = fixture.new SubTree(fixture.getWorkingCopyDir());

    fixture.runInAndVerifyIgnoreOutput("switch", branchUrl + "/root/source/s1.txt", tree.myS1File.getPath());
    fixture.runInAndVerifyIgnoreOutput("switch", branchUrl + "/root/target", tree.myTargetDir.getPath());

    fixture.refreshVfs();
    fixture.getChangeListManager().ensureUpToDate();
    assertStatus(tree.myS1File, FileStatus.SWITCHED);
    assertStatus(tree.myS2File, FileStatus.NOT_CHANGED);
    assertStatus(tree.mySourceDir, FileStatus.NOT_CHANGED);
    assertStatus(tree.myTargetDir, FileStatus.SWITCHED);
    assertStatus(tree.myTargetFiles.get(1), FileStatus.SWITCHED);
  }

  @Test
  public void testExternalRootSwitch() throws Exception {
    SvnFixture fixture = svnFixture.get();
    final String branchUrl = fixture.prepareBranchesStructure();
    fixture.new SubTree(fixture.getWorkingCopyDir());
    fixture.refreshSvnMappingsSynchronously();
    List<RootUrlInfo> infos = fixture.getVcs().getSvnFileUrlMapping().getAllWcInfos();
    assertThat(map(infos, RootUrlInfo::getUrl), containsInAnyOrder(ar(parseUrl(fixture.getRepoUrl() + "/trunk", false))));

    fixture.runInAndVerifyIgnoreOutput("switch", branchUrl, fixture.getWorkingCopyDir().getPath());

    fixture.refreshVfs();
    fixture.getChangeListManager().ensureUpToDate();
    fixture.refreshSvnMappingsSynchronously();
    infos = fixture.getVcs().getSvnFileUrlMapping().getAllWcInfos();
    assertThat(map(infos, RootUrlInfo::getUrl), containsInAnyOrder(ar(parseUrl(branchUrl, false))));
  }

  @Test
  public void testExternalCommitInExternals() throws Exception {
    SvnFixture fixture = svnFixture.get();
    fixture.prepareExternal();
    final File sourceDir = new File(fixture.getWorkingCopyDir().getPath(), "source");
    final File externalDir = new File(fixture.getWorkingCopyDir().getPath(), "source/external");
    final VirtualFile vf = Objects.requireNonNull(fixture.getWorkingCopyDir().findFileByRelativePath("source/external/t11.txt"));
    final VirtualFile vfMain = Objects.requireNonNull(fixture.getWorkingCopyDir().findFileByRelativePath("source/s1.txt"));
    fixture.renameFileInCommand(vf, "tt11.txt");
    fixture.renameFileInCommand(vfMain, "ss11.txt");
    fixture.refreshChanges();
    assertChanges(2);

    fixture.runInAndVerifyIgnoreOutput("ci", "-m", "test", sourceDir.getPath());
    fixture.runInAndVerifyIgnoreOutput("ci", "-m", "test", externalDir.getPath());

    fixture.refreshVfs();
    fixture.getChangeListManager().ensureUpToDate();
    assertNoChanges();
  }

  private void assertNoChanges() {
    SvnFixture fixture = svnFixture.get();
    assertThat(fixture.getChangeListManager().getChangesIn(fixture.getWorkingCopyDir()), is(empty()));
  }

  private void assertChanges(int count) {
    SvnFixture fixture = svnFixture.get();
    assertThat(fixture.getChangeListManager().getChangesIn(fixture.getWorkingCopyDir()), hasSize(count));
  }

  private void assertStatus(@NotNull VirtualFile file, @NotNull FileStatus status) {
    SvnFixture fixture = svnFixture.get();
    assertEquals(status, fixture.getChangeListManager().getStatus(file));
  }
}
