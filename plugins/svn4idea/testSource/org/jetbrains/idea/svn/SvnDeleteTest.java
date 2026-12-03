// Copyright 2000-2021 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package org.jetbrains.idea.svn;

import com.intellij.openapi.vcs.VcsConfiguration;
import com.intellij.openapi.vcs.changes.Change;
import com.intellij.openapi.vcs.changes.LocalChangeList;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.vcsUtil.VcsUtil;
import org.jetbrains.idea.svn.integrate.AlienDirtyScope;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.util.Collection;
import java.util.List;

import static com.intellij.openapi.vfs.VfsUtilCore.virtualToIoFile;
import static org.assertj.core.api.Assertions.assertThat;
import static org.jetbrains.idea.svn.SvnFixture.svnFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;

@TestApplication
public class SvnDeleteTest {
  private final TestFixture<SvnFixture> svnFixture = svnFixture();

  // IDEADEV-16066
  @Test
  public void testDeletePackage() throws Exception {
    SvnFixture fixture = svnFixture.get();
    fixture.enableSilentOperation(VcsConfiguration.StandardConfirmation.ADD);
    fixture.enableSilentOperation(VcsConfiguration.StandardConfirmation.REMOVE);
    VirtualFile dir = fixture.createDirInCommand(fixture.getWorkingCopyDir(), "child");
    fixture.createFileInCommand(dir, "a.txt", "content");

    fixture.runAndVerifyStatusSorted("A child", "A child/a.txt");
    fixture.checkin();

    fixture.deleteFileInCommand(dir);
    fixture.runAndVerifyStatusSorted("D child", "D child/a.txt");

    fixture.refreshVfs();

    final AlienDirtyScope dirtyScope = new AlienDirtyScope(fixture.getVcs());
    dirtyScope.addDir(VcsUtil.getFilePath(fixture.getWorkingCopyDir()));
    final List<Change> changesManually = fixture.getChangesInScope(dirtyScope);
    assertEquals(2, changesManually.size());

    fixture.refreshChanges();
    final List<LocalChangeList> lists = fixture.getChangeListManager().getChangeLists();
    assertEquals(1, lists.size());
    final Collection<Change> changes = lists.get(0).getChanges();
    assertEquals(2, changes.size());
  }

  @Test
  public void testDeletePackageWhenVcsRemoveDisabled() throws Exception {
    SvnFixture fixture = svnFixture.get();
    fixture.enableSilentOperation(VcsConfiguration.StandardConfirmation.ADD);
    fixture.disableSilentOperation(VcsConfiguration.StandardConfirmation.REMOVE);
    VirtualFile dir = fixture.createDirInCommand(fixture.getWorkingCopyDir(), "child");
    fixture.createFileInCommand(dir, "a.txt", "content");

    fixture.runAndVerifyStatusSorted("A child", "A child/a.txt");
    fixture.checkin();

    final File wasFile = virtualToIoFile(dir);
    fixture.deleteFileInCommand(dir);
    fixture.runAndVerifyStatusSorted("! child", "! child/a.txt");
    assertThat(wasFile).doesNotExist();
  }
}
