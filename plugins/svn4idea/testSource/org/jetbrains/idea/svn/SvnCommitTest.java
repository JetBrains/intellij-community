// Copyright 2000-2018 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package org.jetbrains.idea.svn;

import com.intellij.openapi.vcs.FilePath;
import com.intellij.openapi.vcs.FileStatus;
import com.intellij.openapi.vcs.VcsConfiguration;
import com.intellij.openapi.vcs.changes.Change;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.ThrowableRunnable;
import com.intellij.vcsUtil.VcsUtil;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static com.intellij.openapi.util.text.StringUtil.join;
import static com.intellij.util.containers.ContainerUtil.map2Array;
import static org.jetbrains.idea.svn.SvnFixture.svnFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

@TestApplication
public class SvnCommitTest {
  private final TestFixture<SvnFixture> svnFixture = svnFixture();

  @BeforeEach
  public void before() throws Exception {
    SvnFixture fixture = svnFixture.get();
    fixture.enableSilentOperation(VcsConfiguration.StandardConfirmation.ADD);
  }

  @Test
  public void testSimpleCommit() {
    SvnFixture fixture = svnFixture.get();
    final VirtualFile file = fixture.createFileInCommand(fixture.getWorkingCopyDir(), "a.txt", "123");
    fixture.refreshChanges();

    assertCommit(file, FileStatus.ADDED);
  }

  @Test
  public void testCommitRename() {
    SvnFixture fixture = svnFixture.get();
    final VirtualFile file = fixture.createFileInCommand(fixture.getWorkingCopyDir(), "a.txt", "123");
    fixture.refreshChanges();

    assertCommit(file, FileStatus.ADDED);

    fixture.renameFileInCommand(file, "aRenamed.txt");
    fixture.refreshChanges();

    assertCommit(file, FileStatus.MODIFIED);
  }

  @Test
  public void testRenameReplace() {
    SvnFixture fixture = svnFixture.get();
    final VirtualFile file = fixture.createFileInCommand(fixture.getWorkingCopyDir(), "a.txt", "123");
    final VirtualFile file2 = fixture.createFileInCommand(fixture.getWorkingCopyDir(), "aRenamed.txt", "1235");
    fixture.refreshChanges();

    assertCommit(file, file2);

    fixture.renameFileInCommand(file, file.getName() + "7.txt");
    fixture.renameFileInCommand(file2, "a.txt");
    fixture.refreshChanges();

    assertCommit(file, file2);
  }

  @Test
  public void testRenameFolder() {
    SvnFixture fixture = svnFixture.get();
    final VirtualFile dir = fixture.createDirInCommand(fixture.getWorkingCopyDir(), "f");
    final VirtualFile file = fixture.createFileInCommand(dir, "a.txt", "123");
    final VirtualFile file2 = fixture.createFileInCommand(dir, "b.txt", "1235");
    fixture.refreshChanges();

    assertCommit(dir, file, file2);

    fixture.renameFileInCommand(dir, dir.getName() + "dd");
    fixture.refreshChanges();

    assertCommit(dir, file, file2);
  }

  @Test
  public void testCommitDeletion() {
    SvnFixture fixture = svnFixture.get();
    fixture.enableSilentOperation(VcsConfiguration.StandardConfirmation.REMOVE);

    final VirtualFile dir = fixture.createDirInCommand(fixture.getWorkingCopyDir(), "f");
    final VirtualFile file = fixture.createFileInCommand(dir, "a.txt", "123");
    final VirtualFile file2 = fixture.createFileInCommand(dir, "b.txt", "1235");
    fixture.refreshChanges();

    assertCommit(dir, file, file2);

    final FilePath dirPath = VcsUtil.getFilePath(dir.getPath(), true);
    fixture.deleteFileInCommand(dir);
    fixture.refreshChanges();

    assertCommit(dirPath);
  }

  @Test
  public void testSameRepoPlusInnerCopyCommit() throws Exception {
    SvnFixture fixture = svnFixture.get();
    assertCommitToOtherWorkingCopy(() -> fixture.prepareInnerCopy(false), "source/s1.txt", "source/inner1/inner2/inner/t11.txt");
  }

  @Test
  public void testAnotherRepoPlusInnerCopyCommit() throws Exception {
    SvnFixture fixture = svnFixture.get();
    assertCommitToOtherWorkingCopy(() -> fixture.prepareInnerCopy(true), "source/s1.txt", "source/inner1/inner2/inner/t11.txt");
  }

  @Test
  public void testPlusExternalCopyCommit() throws Exception {
    SvnFixture fixture = svnFixture.get();
    assertCommitToOtherWorkingCopy(() -> fixture.prepareExternal(), "source/s1.txt", "source/external/t11.txt");
  }

  private void assertCommitToOtherWorkingCopy(@NotNull ThrowableRunnable<Exception> workingCopyBuilder,
                                              @NotNull String path1,
                                              @NotNull String path2) throws Exception {
    SvnFixture fixture = svnFixture.get();
    fixture.enableSilentOperation(VcsConfiguration.StandardConfirmation.REMOVE);

    workingCopyBuilder.run();

    final VirtualFile vf1 = fixture.getWorkingCopyDir().findFileByRelativePath(path1);
    final VirtualFile vf2 = fixture.getWorkingCopyDir().findFileByRelativePath(path2);
    assertNotNull(vf1);
    assertNotNull(vf2);

    fixture.editFileInCommand(vf1, "2317468732ghdwwe7y348rf");
    fixture.editFileInCommand(vf2, "2317468732ghdwwe7y348rf csdjcjksw");
    fixture.refreshChanges();

    Set<String> strings = assertCommit(vf1, vf2);
    assertEquals(1, strings.size(), join(strings, "\n"));
  }

  private void assertCommit(VirtualFile file, FileStatus status) {
    SvnFixture fixture = svnFixture.get();
    final Change change = fixture.getChangeListManager().getChange(file);
    assertNotNull(change);
    assertEquals(status, change.getFileStatus());

    assertCommit(file);
  }

  private Set<String> assertCommit(VirtualFile... files) {
    return assertCommit(map2Array(files, FilePath.class, (VirtualFile file) -> VcsUtil.getFilePath(file)));
  }

  private Set<String> assertCommit(FilePath... files) {
    SvnFixture fixture = svnFixture.get();
    final List<Change> changes = new ArrayList<>();
    for (FilePath file : files) {
      final Change change = fixture.getChangeListManager().getChange(file);
      assertNotNull(change);
      changes.add(change);
    }
    Set<String> feedback = fixture.commit(changes, "test comment list");
    fixture.refreshChanges();

    for (FilePath file : files) {
      assertNull(fixture.getChangeListManager().getChange(file));
    }

    return feedback;
  }
}
