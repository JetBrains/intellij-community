// Copyright 2000-2018 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package org.jetbrains.idea.svn;

import com.intellij.openapi.vcs.VcsConfiguration;
import com.intellij.openapi.vcs.VcsException;
import com.intellij.openapi.vcs.VcsTestUtil;
import com.intellij.openapi.vcs.changes.Change;
import com.intellij.openapi.vcs.changes.ContentRevision;
import com.intellij.openapi.vcs.changes.LocalChangeList;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.Collection;
import java.util.List;

import static org.jetbrains.idea.svn.SvnFixture.svnFixture;

@TestApplication
public class SvnNativeListsTest {
  private final TestFixture<SvnFixture> svnFixture = svnFixture();

  @AfterEach
  public void after() throws Exception {
    SvnFixture fixture = svnFixture.get();
    final List<LocalChangeList> changeListList = fixture.getChangeListManager().getChangeLists();
    for (LocalChangeList list : changeListList) {
      if (list.hasDefaultName()) continue;
      final Collection<Change> changes = list.getChanges();
      for (Change change : changes) {
        clearListForRevision(change.getBeforeRevision());
        clearListForRevision(change.getAfterRevision());
      }
    }
  }

  private void clearListForRevision(final ContentRevision revision) throws VcsException {
    SvnFixture fixture = svnFixture.get();
    if (revision == null) return;
    SvnChangelistListener.removeFromList(fixture.getVcs(), revision.getFile().getIOFile());
  }

  @Test
  public void testAdd() throws Throwable {
    SvnFixture fixture = svnFixture.get();
    final LocalChangeList newL = fixture.getChangeListManager().addChangeList("newOne", null);
    fixture.refreshChanges();

    fixture.getChangeListManager().setDefaultChangeList(newL);

    fixture.enableSilentOperation(VcsConfiguration.StandardConfirmation.ADD);
    final VirtualFile file = fixture.createFileInCommand("a.txt", "old content");
    fixture.refreshChanges();
    ensureAddedToNativeList();

    fixture.runAndVerifyStatus("","--- Changelist 'newOne':", "A a.txt");
  }

  private void ensureAddedToNativeList() {
    SvnFixture fixture = svnFixture.get();
    fixture.refreshChanges();  // first time new changes are detected and added to _IDEA_ changeslist
    fixture.getChangeListManager().ensureUpToDate();  // and on the same thread a request is put for files addition;
    // so stay here for 2nd cycle and wait for native addition completion
  }

  @Test
  public void testDeleted() throws Throwable {
    SvnFixture fixture = svnFixture.get();
    final LocalChangeList newL = fixture.getChangeListManager().addChangeList("newOne", null);
    fixture.refreshChanges();

    fixture.getChangeListManager().setDefaultChangeList(newL);

    fixture.enableSilentOperation(VcsConfiguration.StandardConfirmation.ADD);
    fixture.enableSilentOperation(VcsConfiguration.StandardConfirmation.REMOVE);
    final VirtualFile file = fixture.createFileInCommand("a.txt", "old content");
    fixture.refreshChanges();
    fixture.checkin();
    fixture.deleteFileInCommand(file);
    fixture.refreshChanges();
    ensureAddedToNativeList();

    fixture.runAndVerifyStatus("","--- Changelist 'newOne':", "D a.txt");
  }

  @Test
  public void testEdit() throws Throwable {
    SvnFixture fixture = svnFixture.get();
    final LocalChangeList newL = fixture.getChangeListManager().addChangeList("newOne", null);
    fixture.refreshChanges();

    fixture.getChangeListManager().setDefaultChangeList(newL);

    fixture.enableSilentOperation(VcsConfiguration.StandardConfirmation.ADD);
    final VirtualFile file = fixture.createFileInCommand("a.txt", "old content");
    fixture.refreshChanges();
    fixture.checkin();
    VcsTestUtil.editFileInCommand(fixture.getProject(), file, "111");
    fixture.refreshChanges();
    ensureAddedToNativeList();

    fixture.runAndVerifyStatus("", "--- Changelist 'newOne':", "M a.txt");
  }

  @Test
  public void testEditAndMove() throws Throwable {
    SvnFixture fixture = svnFixture.get();
    final LocalChangeList newL = fixture.getChangeListManager().addChangeList("newOne", null);
    fixture.refreshChanges();

    fixture.getChangeListManager().setDefaultChangeList(newL);

    fixture.enableSilentOperation(VcsConfiguration.StandardConfirmation.ADD);
    fixture.enableSilentOperation(VcsConfiguration.StandardConfirmation.REMOVE);
    final VirtualFile file = fixture.createFileInCommand("a.txt", "old content");
    fixture.refreshChanges();
    fixture.checkin();
    VcsTestUtil.editFileInCommand(fixture.getProject(), file, "111");
    fixture.refreshChanges();
    ensureAddedToNativeList();

    fixture.runAndVerifyStatus("", "--- Changelist 'newOne':", "M a.txt");

    fixture.renameFileInCommand(file, "b.txt");
    fixture.refreshChanges();
    assertRename("a.txt", "b.txt");

    ensureAddedToNativeList();
    assertRename("a.txt", "b.txt");
  }

  @Test
  public void testMove() throws Throwable {
    SvnFixture fixture = svnFixture.get();
    final LocalChangeList newL = fixture.getChangeListManager().addChangeList("newOne", null);
    fixture.refreshChanges();

    fixture.getChangeListManager().setDefaultChangeList(newL);

    fixture.enableSilentOperation(VcsConfiguration.StandardConfirmation.ADD);
    fixture.enableSilentOperation(VcsConfiguration.StandardConfirmation.REMOVE);
    final VirtualFile file = fixture.createFileInCommand("a.txt", "old content");
    fixture.refreshChanges();
    fixture.checkin();

    fixture.renameFileInCommand(file, "b.txt");
    fixture.refreshChanges();
    ensureAddedToNativeList();
    assertRename("a.txt", "b.txt");
  }

  @Test
  public void testMoveMove() throws Throwable {
    SvnFixture fixture = svnFixture.get();
    final LocalChangeList newL = fixture.getChangeListManager().addChangeList("newOne", null);
    fixture.refreshChanges();

    fixture.getChangeListManager().setDefaultChangeList(newL);

    fixture.enableSilentOperation(VcsConfiguration.StandardConfirmation.ADD);
    fixture.enableSilentOperation(VcsConfiguration.StandardConfirmation.REMOVE);
    final VirtualFile file = fixture.createFileInCommand("a.txt", "old content");
    fixture.refreshChanges();
    fixture.checkin();

    fixture.renameFileInCommand(file, "b.txt");
    fixture.refreshChanges();
    ensureAddedToNativeList();
    assertRename("a.txt", "b.txt");

    fixture.renameFileInCommand(file, "c.txt");
    fixture.refreshChanges();
    assertRename("a.txt", "c.txt");

    ensureAddedToNativeList();
    assertRename("a.txt", "c.txt");
  }

  private void assertRename(@NotNull String beforeName, @NotNull String afterName) throws IOException {
    SvnFixture fixture = svnFixture.get();
    fixture.runAndVerifyStatus("", "--- Changelist 'newOne':", "D " + beforeName, "> moved to " + afterName, "A + " + afterName,
                       "> moved from " + beforeName);
  }
}
