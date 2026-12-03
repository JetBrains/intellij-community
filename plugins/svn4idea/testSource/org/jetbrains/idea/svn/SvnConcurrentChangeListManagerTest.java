// Copyright 2000-2018 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package org.jetbrains.idea.svn;

import com.intellij.openapi.vcs.FileStatus;
import com.intellij.openapi.vcs.VcsConfiguration;
import com.intellij.openapi.vcs.changes.Change;
import com.intellij.openapi.vcs.changes.LocalChangeList;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.testFramework.vcs.DuringChangeListManagerUpdateTestScheme;
import com.intellij.util.containers.ContainerUtil;
import org.jetbrains.idea.svn.SvnFixture.SubTree;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;

import static org.jetbrains.idea.svn.SvnFixture.svnFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class SvnConcurrentChangeListManagerTest {
  private final TestFixture<SvnFixture> svnFixture = svnFixture();

  private DuringChangeListManagerUpdateTestScheme myScheme;
  private String myDefaulListName;

  @BeforeEach
  public void before() throws Exception {
    SvnFixture fixture = svnFixture.get();
    myDefaulListName = LocalChangeList.getDefaultName();
    myScheme = new DuringChangeListManagerUpdateTestScheme(fixture.getProject(), fixture.getTempDirFixture().getTempDirPath());
  }

  @Test
  public void testRenameList() {
    SvnFixture fixture = svnFixture.get();
    fixture.enableSilentOperation(VcsConfiguration.StandardConfirmation.ADD);

    final VirtualFile file = fixture.createFileInCommand("a.txt", "old content");
    fixture.getChangeListManager().ensureUpToDate();

    final LocalChangeList list = fixture.getChangeListManager().addChangeList("test", null);
    fixture.getChangeListManager().moveChangesTo(list, fixture.getChangeListManager().getChange(file));

    final String newName = "renamed";

    myScheme.doTest(() -> {
      fixture.getChangeListManager().editName(list.getName(), newName);
      checkFilesAreInList(newName, file);
    });

    checkFilesAreInList(newName, file);

    fixture.getChangeListManager().ensureUpToDate();
    checkFilesAreInList(newName, file);
  }

  @Test
  public void testSwitchedFileAndFolder() throws Exception {
    SvnFixture fixture = svnFixture.get();
    final String branchUrl = fixture.prepareBranchesStructure();
    final SubTree tree = fixture.new SubTree(fixture.getWorkingCopyDir());

    fixture.runInAndVerifyIgnoreOutput("switch", branchUrl + "/root/source/s1.txt", tree.myS1File.getPath());
    fixture.runInAndVerifyIgnoreOutput("switch", branchUrl + "/root/target", tree.myTargetDir.getPath());

    fixture.refreshChanges();

    final Runnable check = () -> {
      assertEquals(FileStatus.SWITCHED, fixture.getChangeListManager().getStatus(tree.myS1File));
      assertEquals(FileStatus.NOT_CHANGED, fixture.getChangeListManager().getStatus(tree.myS2File));
      assertEquals(FileStatus.NOT_CHANGED, fixture.getChangeListManager().getStatus(tree.mySourceDir));
      assertEquals(FileStatus.SWITCHED, fixture.getChangeListManager().getStatus(tree.myTargetDir));
      assertEquals(FileStatus.SWITCHED, fixture.getChangeListManager().getStatus(tree.myTargetFiles.get(1)));
    };
    // do before refresh check
    check.run();
    myScheme.doTest(check);

    fixture.getChangeListManager().ensureUpToDate();
    check.run();

    fixture.editFileInCommand(tree.myS1File, "1234543534543 3543 ");
    fixture.refreshChanges();

    final Runnable check2 = () -> {
      assertEquals(FileStatus.MODIFIED, fixture.getChangeListManager().getStatus(tree.myS1File));
      assertEquals(FileStatus.NOT_CHANGED, fixture.getChangeListManager().getStatus(tree.myS2File));
      assertEquals(FileStatus.NOT_CHANGED, fixture.getChangeListManager().getStatus(tree.mySourceDir));
      assertEquals(FileStatus.SWITCHED, fixture.getChangeListManager().getStatus(tree.myTargetDir));
      assertEquals(FileStatus.SWITCHED, fixture.getChangeListManager().getStatus(tree.myTargetFiles.get(1)));
    };
    myScheme.doTest(check2);

    fixture.getChangeListManager().ensureUpToDate();
    check2.run();
  }

  @Test
  public void testEditComment() {
    SvnFixture fixture = svnFixture.get();
    fixture.enableSilentOperation(VcsConfiguration.StandardConfirmation.ADD);

    final VirtualFile file = fixture.createFileInCommand("a.txt", "old content");
    fixture.getChangeListManager().ensureUpToDate();

    final String listName = "test";
    final LocalChangeList list = fixture.getChangeListManager().addChangeList(listName, null);
    fixture.getChangeListManager().moveChangesTo(list, fixture.getChangeListManager().getChange(file));

    final String finalText = "final text";

    myScheme.doTest(() -> {
      final String intermediate = "intermediate text";
      fixture.getChangeListManager().editComment(list.getName(), intermediate);
      assertHasChangeList(listName);
      LocalChangeList list1 = fixture.getChangeListManager().findChangeList(listName);
      assertEquals(intermediate, list1.getComment());

      fixture.getChangeListManager().editComment(list1.getName(), finalText);
      list1 = fixture.getChangeListManager().findChangeList(listName);
      assertEquals(finalText, list1.getComment());
    });

    LocalChangeList changedList = fixture.getChangeListManager().findChangeList(listName);
    assertEquals(finalText, changedList.getComment());

    fixture.getChangeListManager().ensureUpToDate();
    changedList = fixture.getChangeListManager().findChangeList(listName);
    assertEquals(finalText, changedList.getComment());
  }

  @Test
  public void testMove() {
    SvnFixture fixture = svnFixture.get();
    fixture.enableSilentOperation(VcsConfiguration.StandardConfirmation.ADD);

    final VirtualFile file = fixture.createFileInCommand("a.txt", "old content");
    fixture.getChangeListManager().ensureUpToDate();

    final LocalChangeList list = fixture.getChangeListManager().addChangeList("test", null);
    final LocalChangeList target = fixture.getChangeListManager().addChangeList("target", null);
    fixture.getChangeListManager().moveChangesTo(list, fixture.getChangeListManager().getChange(file));

    myScheme.doTest(() -> {
      fixture.getChangeListManager().moveChangesTo(target, fixture.getChangeListManager().getChange(file));
      checkFilesAreInList(target.getName(), file);
    });

    checkFilesAreInList(target.getName(), file);

    fixture.getChangeListManager().ensureUpToDate();
    checkFilesAreInList(target.getName(), file);
  }

  @Test
  public void testSetActive() {
    SvnFixture fixture = svnFixture.get();
    fixture.enableSilentOperation(VcsConfiguration.StandardConfirmation.ADD);

    final VirtualFile file = fixture.createFileInCommand("a.txt", "old content");
    fixture.getChangeListManager().ensureUpToDate();

    final LocalChangeList list = fixture.getChangeListManager().addChangeList("test", null);
    final LocalChangeList target = fixture.getChangeListManager().addChangeList("target", null);
    fixture.getChangeListManager().moveChangesTo(list, fixture.getChangeListManager().getChange(file));

    myScheme.doTest(() -> {
      fixture.getChangeListManager().setDefaultChangeList(target);
      assertIsDefaultChangeList(target.getName());
    });

    assertIsDefaultChangeList(target.getName());

    fixture.getChangeListManager().ensureUpToDate();
    assertIsDefaultChangeList(target.getName());
  }

  @Test
  public void testRemove() {
    SvnFixture fixture = svnFixture.get();
    fixture.enableSilentOperation(VcsConfiguration.StandardConfirmation.ADD);

    final VirtualFile file = fixture.createFileInCommand("a.txt", "old content");
    final VirtualFile fileB = fixture.createFileInCommand("b.txt", "old content");
    fixture.getChangeListManager().ensureUpToDate();

    final LocalChangeList list = fixture.getChangeListManager().addChangeList("test", null);
    fixture.getChangeListManager().moveChangesTo(list, fixture.getChangeListManager().getChange(file));

    myScheme.doTest(() -> {
      fixture.getChangeListManager().removeChangeList(list.getName());
      assertNoChangeList(list.getName());
      checkFilesAreInList(myDefaulListName, file, fileB);
    });

    assertNoChangeList(list.getName());
    checkFilesAreInList(myDefaulListName, file, fileB);

    fixture.getChangeListManager().ensureUpToDate();
    assertNoChangeList(list.getName());
    checkFilesAreInList(myDefaulListName, file, fileB);
  }

  @Test
  public void testDoubleMove() {
    SvnFixture fixture = svnFixture.get();
    fixture.enableSilentOperation(VcsConfiguration.StandardConfirmation.ADD);

    final VirtualFile file = fixture.createFileInCommand("a.txt", "old content");
    fixture.getChangeListManager().ensureUpToDate();

    final LocalChangeList list = fixture.getChangeListManager().addChangeList("test", null);
    final LocalChangeList target = fixture.getChangeListManager().addChangeList("target", null);
    final LocalChangeList target2 = fixture.getChangeListManager().addChangeList("target2", null);
    fixture.getChangeListManager().moveChangesTo(list, fixture.getChangeListManager().getChange(file));

    myScheme.doTest(() -> {
      fixture.getChangeListManager().moveChangesTo(target, fixture.getChangeListManager().getChange(file));
      checkFilesAreInList(target.getName(), file);
      fixture.getChangeListManager().moveChangesTo(target2, fixture.getChangeListManager().getChange(file));
      checkFilesAreInList(target2.getName(), file);
    });

    checkFilesAreInList(target2.getName(), file);

    fixture.getChangeListManager().ensureUpToDate();
    checkFilesAreInList(target2.getName(), file);
  }

  @Test
  public void testDoubleMoveBack() {
    SvnFixture fixture = svnFixture.get();
    fixture.enableSilentOperation(VcsConfiguration.StandardConfirmation.ADD);

    final VirtualFile file = fixture.createFileInCommand("a.txt", "old content");
    fixture.getChangeListManager().ensureUpToDate();

    final LocalChangeList list = fixture.getChangeListManager().addChangeList("test", null);
    final LocalChangeList target = fixture.getChangeListManager().addChangeList("target", null);
    fixture.getChangeListManager().moveChangesTo(list, fixture.getChangeListManager().getChange(file));

    myScheme.doTest(() -> {
      fixture.getChangeListManager().moveChangesTo(target, fixture.getChangeListManager().getChange(file));
      checkFilesAreInList(target.getName(), file);
      fixture.getChangeListManager().moveChangesTo(list, fixture.getChangeListManager().getChange(file));
      checkFilesAreInList(list.getName(), file);
    });

    checkFilesAreInList(list.getName(), file);

    fixture.getChangeListManager().ensureUpToDate();
    checkFilesAreInList(list.getName(), file);
  }

  @Test
  public void testAddPlusMove() {
    SvnFixture fixture = svnFixture.get();
    fixture.enableSilentOperation(VcsConfiguration.StandardConfirmation.ADD);

    final VirtualFile file = fixture.createFileInCommand("a.txt", "old content");
    fixture.getChangeListManager().ensureUpToDate();

    final LocalChangeList list = fixture.getChangeListManager().addChangeList("test", null);
    fixture.getChangeListManager().moveChangesTo(list, fixture.getChangeListManager().getChange(file));

    final String targetName = "target";

    myScheme.doTest(() -> {
      final LocalChangeList target = fixture.getChangeListManager().addChangeList(targetName, null);
      fixture.getChangeListManager().moveChangesTo(target, fixture.getChangeListManager().getChange(file));
      checkFilesAreInList(targetName, file);
    });

    checkFilesAreInList(targetName, file);

    fixture.getChangeListManager().ensureUpToDate();
    checkFilesAreInList(targetName, file);
  }

  @Test
  public void testAddListBySvn() throws Exception {
    SvnFixture fixture = svnFixture.get();
    fixture.enableSilentOperation(VcsConfiguration.StandardConfirmation.ADD);

    final VirtualFile file = fixture.createFileInCommand("a.txt", "old content");
    final String targetName = "target";
    // not parralel, just test of correct detection
    fixture.runInAndVerifyIgnoreOutput("changelist", targetName, file.getPath());

    fixture.refreshChanges();
    checkFilesAreInList(targetName, file);
  }

  @Test
  public void testComplex() {
    SvnFixture fixture = svnFixture.get();
    fixture.enableSilentOperation(VcsConfiguration.StandardConfirmation.ADD);

    final VirtualFile file = fixture.createFileInCommand("a.txt", "old content");
    final VirtualFile fileB = fixture.createFileInCommand("b.txt", "old content");
    final VirtualFile fileC = fixture.createFileInCommand("c.txt", "old content");
    final VirtualFile fileD = fixture.createFileInCommand("d.txt", "old content");

    final LocalChangeList list = fixture.getChangeListManager().addChangeList("test", null);
    final LocalChangeList toBeDeletedList = fixture.getChangeListManager().addChangeList("toBeDeletedList", null);
    fixture.getChangeListManager().moveChangesTo(list, fixture.getChangeListManager().getChange(file), fixture.getChangeListManager().getChange(fileB));
    fixture.getChangeListManager().moveChangesTo(toBeDeletedList, fixture.getChangeListManager().getChange(fileC), fixture.getChangeListManager().getChange(fileD));
    fixture.getChangeListManager().ensureUpToDate();

    final String targetName = "target";
    final String finalName = "final list name";

    myScheme.doTest(() -> {
      final LocalChangeList target = fixture.getChangeListManager().addChangeList(targetName, null);
      fixture.getChangeListManager().moveChangesTo(target, fixture.getChangeListManager().getChange(file), fixture.getChangeListManager().getChange(fileB));
      checkFilesAreInList(targetName, file, fileB);
      fixture.getChangeListManager().editName(targetName, finalName);
      checkFilesAreInList(finalName, file, fileB);
      fixture.getChangeListManager().removeChangeList(toBeDeletedList.getName());
      checkFilesAreInList(myDefaulListName, fileC, fileD);
      fixture.getChangeListManager().moveChangesTo(LocalChangeList.createEmptyChangeList(fixture.getProject(), finalName), fixture.getChangeListManager().getChange(fileC));
      checkFilesAreInList(finalName, file, fileB, fileC);
      checkFilesAreInList(myDefaulListName, fileD);
    });

    checkFilesAreInList(finalName, file, fileB, fileC);
    checkFilesAreInList(myDefaulListName, fileD);

    fixture.getChangeListManager().ensureUpToDate();
    checkFilesAreInList(finalName, file, fileB, fileC);
    checkFilesAreInList(myDefaulListName, fileD);
  }

  private void checkFilesAreInList(final String listName, VirtualFile... files) {
    SvnFixture fixture = svnFixture.get();
    System.out.println("Checking files for list: " + listName);
    assertNotNull(fixture.getChangeListManager().findChangeList(listName));
    final Collection<Change> changes = fixture.getChangeListManager().findChangeList(listName).getChanges();
    assertEquals(changes.size(), files.length, fixture.getChangeListManager().getChangeLists().toString());

    List<Path> expectedPaths = Arrays.stream(files).map(VirtualFile::toNioPath).toList();
    for (Change change : changes) {
      assertNotNull(change.getAfterRevision(), "afterRevision is null for " + change);
      Path changePath = Path.of(change.getAfterRevision().getFile().getPath());
      assertTrue(ContainerUtil.exists(expectedPaths, p -> p.equals(changePath)), "Change path " + changePath + " not found in " + expectedPaths);
    }
  }

  private void assertHasChangeList(String changeListName) {
    SvnFixture fixture = svnFixture.get();
    assertNotNull(fixture.getChangeListManager().findChangeList(changeListName), "Changelist '" + changeListName + "' is not found in " + fixture.getChangeListManager().getChangeLists());
  }

  private void assertNoChangeList(String changeListName) {
    SvnFixture fixture = svnFixture.get();
    assertNull(fixture.getChangeListManager().findChangeList(changeListName), "Changelist '" + changeListName + "' is found in " + fixture.getChangeListManager().getChangeLists());
  }

  private void assertIsDefaultChangeList(String changeListName) {
    SvnFixture fixture = svnFixture.get();
    LocalChangeList defaultChangeList = fixture.getChangeListManager().getDefaultChangeList();

    assertEquals(defaultChangeList.getName(), changeListName, "Default changelist is '" + defaultChangeList.getName() + "' in " + fixture.getChangeListManager().getChangeLists());
  }
}
