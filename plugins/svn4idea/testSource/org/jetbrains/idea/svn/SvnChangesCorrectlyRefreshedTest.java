// Copyright 2000-2018 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package org.jetbrains.idea.svn;

import com.intellij.openapi.fileEditor.impl.LoadTextUtil;
import com.intellij.openapi.vcs.VcsConfiguration;
import com.intellij.openapi.vcs.VcsException;
import com.intellij.openapi.vcs.VcsTestUtil;
import com.intellij.openapi.vcs.changes.Change;
import com.intellij.openapi.vcs.changes.ui.RollbackWorker;
import com.intellij.openapi.vfs.StandardFileSystems;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.idea.svn.SvnFixture.SubTree;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;

import static com.intellij.openapi.vfs.VfsUtilCore.toVirtualFileArray;
import static com.intellij.openapi.vfs.VfsUtilCore.virtualToIoFile;
import static com.intellij.testFramework.vcs.DuringChangeListManagerUpdateTestScheme.checkDeletedFilesAreInList;
import static com.intellij.testFramework.vcs.DuringChangeListManagerUpdateTestScheme.checkFilesAreInList;
import static org.jetbrains.idea.svn.SvnFixture.svnFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class SvnChangesCorrectlyRefreshedTest {
  private final TestFixture<SvnFixture> svnFixture = svnFixture();

  @BeforeEach
  public void before() throws Exception {
    SvnFixture fixture = svnFixture.get();
    fixture.enableSilentOperation(VcsConfiguration.StandardConfirmation.ADD);
    fixture.enableSilentOperation(VcsConfiguration.StandardConfirmation.REMOVE);
  }

  @Test
  public void testModificationAndAfterRevert() throws Exception {
    SvnFixture fixture = svnFixture.get();
    final SubTree subTree = fixture.new SubTree(fixture.getWorkingCopyDir());
    fixture.checkin();

    VcsTestUtil.editFileInCommand(fixture.getProject(), subTree.myS1File, "new content");

    final CharSequence text1 = LoadTextUtil.loadText(subTree.myS1File);
    assertEquals("new content", text1.toString());

    StandardFileSystems.local().refreshAndFindFileByPath(virtualToIoFile(subTree.myS1File).getAbsolutePath());
    fixture.refreshChanges();
    final VcsException updateException = fixture.getChangeListManager().getUpdateException();
    if (updateException != null) {
      updateException.printStackTrace();
    }
    if (!RepeatSvnActionThroughBusy.ourBusyExceptionProcessor.process(updateException)) {
      assertNull(updateException, updateException == null ? null : updateException.getMessage());
    }

    checkFilesAreInList(new VirtualFile[]{subTree.myS1File}, fixture.getChangeListManager().getDefaultListName(), fixture.getChangeListManager());

    final Collection<Change> changes = fixture.getChangeListManager().getDefaultChangeList().getChanges();
    final RollbackWorker worker = new RollbackWorker(fixture.getProject());
    worker.doRollback(changes, false);

    final CharSequence text = LoadTextUtil.loadText(subTree.myS1File);
    assertEquals(SubTree.ourS1Contents, text.toString());

    fixture.refreshChanges();
    checkFilesAreInList(VirtualFile.EMPTY_ARRAY, fixture.getChangeListManager().getDefaultListName(), fixture.getChangeListManager());
  }

  @Test
  public void testRenameFileAndAfterRevert() throws Throwable {
    SvnFixture fixture = svnFixture.get();
    final SubTree subTree = fixture.new SubTree(fixture.getWorkingCopyDir());
    fixture.checkin();

    final String newName = "newName";
    fixture.renameFileInCommand(subTree.myS1File, newName);

    assertVF(subTree.mySourceDir, newName);

    fixture.refreshChanges();
    checkFilesAreInList(new VirtualFile[]{subTree.myS1File}, fixture.getChangeListManager().getDefaultListName(), fixture.getChangeListManager());

    final Collection<Change> changes = fixture.getChangeListManager().getDefaultChangeList().getChanges();
    final RollbackWorker worker = new RollbackWorker(fixture.getProject());
    worker.doRollback(changes, false);

    assertVF(subTree.mySourceDir, "s1.txt");

    fixture.getChangeListManager().ensureUpToDate();
    checkFilesAreInList(VirtualFile.EMPTY_ARRAY, fixture.getChangeListManager().getDefaultListName(), fixture.getChangeListManager());
  }

  @Test
  public void testMoveFileAndAfterRevert() throws Throwable {
    SvnFixture fixture = svnFixture.get();
    final SubTree subTree = fixture.new SubTree(fixture.getWorkingCopyDir());
    fixture.checkin();

    fixture.moveFileInCommand(subTree.myS1File, subTree.myTargetDir);

    assertVF(subTree.myTargetDir, "s1.txt");

    fixture.refreshChanges();
    checkFilesAreInList(new VirtualFile[]{subTree.myS1File}, fixture.getChangeListManager().getDefaultListName(), fixture.getChangeListManager());

    final Collection<Change> changes = fixture.getChangeListManager().getDefaultChangeList().getChanges();
    final RollbackWorker worker = new RollbackWorker(fixture.getProject());
    worker.doRollback(changes, false);

    assertVF(subTree.mySourceDir, "s1.txt");

    fixture.getChangeListManager().ensureUpToDate();
    checkFilesAreInList(VirtualFile.EMPTY_ARRAY, fixture.getChangeListManager().getDefaultListName(), fixture.getChangeListManager());
  }

  @Test
  public void testRenameDirAndAfterRevert() throws Throwable {
    SvnFixture fixture = svnFixture.get();
    final SubTree subTree = fixture.new SubTree(fixture.getWorkingCopyDir());
    fixture.checkin();

    final String newName = "newName";
    fixture.renameFileInCommand(subTree.mySourceDir, newName);

    assertVF(subTree.myRootDir, newName);
    assertVF(subTree.mySourceDir, "s1.txt");
    assertVF(subTree.mySourceDir, "s2.txt");

    fixture.refreshChanges();
    checkFilesAreInList(new VirtualFile[]{subTree.mySourceDir, subTree.myS1File, subTree.myS2File}, fixture.getChangeListManager().getDefaultListName(),
                        fixture.getChangeListManager());

    final Collection<Change> changes = fixture.getChangeListManager().getDefaultChangeList().getChanges();
    final RollbackWorker worker = new RollbackWorker(fixture.getProject());
    worker.doRollback(changes, false);

    subTree.mySourceDir = assertVF(subTree.myRootDir, "source");
    assertTrue(subTree.mySourceDir.getPath().endsWith("/root/source"));
    assertVF(subTree.mySourceDir, "s1.txt");
    assertVF(subTree.mySourceDir, "s2.txt");

    fixture.getChangeListManager().ensureUpToDate();
    checkFilesAreInList(VirtualFile.EMPTY_ARRAY, fixture.getChangeListManager().getDefaultListName(), fixture.getChangeListManager());
  }

  @Test
  public void testMoveDirEditFileAndAfterRevert() throws Throwable {
    SvnFixture fixture = svnFixture.get();
    final SubTree subTree = fixture.new SubTree(fixture.getWorkingCopyDir());
    fixture.checkin();

    fixture.moveFileInCommand(subTree.mySourceDir, subTree.myTargetDir);
    assertTrue(subTree.mySourceDir.getPath().endsWith("/target/source"));
    assertVF(subTree.myTargetDir, "source");

    VcsTestUtil.editFileInCommand(fixture.getProject(), subTree.myS1File, "new");
    final CharSequence text1 = LoadTextUtil.loadText(subTree.myS1File);
    assertEquals("new", text1.toString());

    fixture.refreshChanges();
    checkFilesAreInList(new VirtualFile[]{subTree.mySourceDir, subTree.myS1File, subTree.myS2File}, fixture.getChangeListManager().getDefaultListName(),
                        fixture.getChangeListManager());

    final Collection<Change> changes = fixture.getChangeListManager().getDefaultChangeList().getChanges();
    final RollbackWorker worker = new RollbackWorker(fixture.getProject());
    worker.doRollback(changes, false);

    subTree.mySourceDir = assertVF(subTree.myRootDir, "source");
    assertTrue(subTree.mySourceDir.getPath().endsWith("/root/source"));
    
    subTree.myS1File = assertVF(subTree.mySourceDir, "s1.txt");
    subTree.myS2File = assertVF(subTree.mySourceDir, "s2.txt");
    final CharSequence text = LoadTextUtil.loadText(subTree.myS1File);
    assertEquals(SubTree.ourS1Contents, text.toString());

    fixture.getChangeListManager().ensureUpToDate();
    checkFilesAreInList(VirtualFile.EMPTY_ARRAY, fixture.getChangeListManager().getDefaultListName(), fixture.getChangeListManager());
  }
  
  @Test
  public void testAddDirEditFileAndAfterRevert() {
    SvnFixture fixture = svnFixture.get();
    final SubTree subTree = fixture.new SubTree(fixture.getWorkingCopyDir());

    fixture.refreshChanges();
    final List<VirtualFile> files = getAllFiles(subTree);

    checkFilesAreInList(toVirtualFileArray(files), fixture.getChangeListManager().getDefaultListName(), fixture.getChangeListManager());

    final Collection<Change> changes = fixture.getChangeListManager().getDefaultChangeList().getChanges();
    final RollbackWorker worker = new RollbackWorker(fixture.getProject());
    worker.doRollback(changes, false);

    assertVF(subTree.myRootDir, "source");
    assertVF(subTree.mySourceDir, "s1.txt");
    assertVF(subTree.myRootDir, "target");

    fixture.getChangeListManager().ensureUpToDate();
    checkFilesAreInList(VirtualFile.EMPTY_ARRAY, fixture.getChangeListManager().getDefaultListName(), fixture.getChangeListManager());

    for (VirtualFile file : files) {
      assertTrue(fixture.getChangeListManager().isUnversioned(file), file.getPath());
    }
  }

  private List<VirtualFile> getAllFiles(final SubTree subTree) {
    final List<VirtualFile> files = new ArrayList<>();
    files.addAll(Arrays.asList(subTree.myRootDir, subTree.mySourceDir, subTree.myS2File, subTree.myS1File, subTree.myTargetDir));
    files.addAll(subTree.myTargetFiles);
    return files;
  }

  @Test
  public void testDeleteDirEditFileAndAfterRevert() throws Throwable {
    SvnFixture fixture = svnFixture.get();
    final SubTree subTree = fixture.new SubTree(fixture.getWorkingCopyDir());
    fixture.checkin();

    fixture.deleteFileInCommand(subTree.myRootDir);

    fixture.refreshChanges();
    final List<VirtualFile> files = getAllFiles(subTree);
    checkDeletedFilesAreInList(toVirtualFileArray(files), fixture.getChangeListManager().getDefaultListName(), fixture.getChangeListManager());

    final Collection<Change> changes = fixture.getChangeListManager().getDefaultChangeList().getChanges();
    final RollbackWorker worker = new RollbackWorker(fixture.getProject());
    worker.doRollback(changes, false);

    // VirtualFile instances are invalid after deletion above - find them again after rollback
    subTree.refresh(false);

    assertVF(subTree.myRootDir, "source");
    assertVF(subTree.mySourceDir, "s1.txt");
    assertVF(subTree.myRootDir, "target");

    assertVF(subTree.myTargetDir, "t10.txt");
    assertVF(subTree.myTargetDir, "t11.txt");

    fixture.getChangeListManager().ensureUpToDate();
    checkFilesAreInList(VirtualFile.EMPTY_ARRAY, fixture.getChangeListManager().getDefaultListName(), fixture.getChangeListManager());
  }
  
  @Nullable
  private static VirtualFile assertVF(final VirtualFile parent, final String name) {
    final VirtualFile[] files = parent.getChildren();
    for (VirtualFile file : files) {
      if (name.equals(file.getName())) return file;
    }
    System.out.println("not found as child");
    assertNotNull(StandardFileSystems.local().findFileByPath(new File(parent.getPath(), name).getAbsolutePath()));
    return null;
  }
}
