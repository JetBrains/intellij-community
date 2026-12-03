// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.idea.svn;

import com.intellij.openapi.Disposable;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.util.Condition;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.vcs.FilePath;
import com.intellij.openapi.vcs.FileStatus;
import com.intellij.openapi.vcs.VcsConfiguration;
import com.intellij.openapi.vcs.VcsException;
import com.intellij.openapi.vcs.changes.Change;
import com.intellij.openapi.vcs.changes.LocalChangeList;
import com.intellij.openapi.vcs.changes.LocallyDeletedChange;
import com.intellij.openapi.vcs.changes.SimpleContentRevision;
import com.intellij.openapi.vcs.rollback.RollbackProgressListener;
import com.intellij.openapi.vfs.StandardFileSystems;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.newvfs.RefreshSession;
import com.intellij.testFramework.TestLoggerFactory;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.containers.ContainerUtil;
import org.jetbrains.idea.svn.SvnFixture.SubTree;
import org.jetbrains.idea.svn.api.Depth;
import org.jetbrains.idea.svn.api.Target;
import org.jetbrains.idea.svn.commandLine.SvnBindException;
import org.jetbrains.idea.svn.ignore.FileGroupInfo;
import org.jetbrains.idea.svn.ignore.SvnPropertyService;
import org.jetbrains.idea.svn.properties.PropertyValue;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static com.intellij.openapi.util.io.FileUtil.filesEqual;
import static com.intellij.openapi.vfs.VfsUtilCore.virtualToIoFile;
import static com.intellij.util.containers.ContainerUtil.isEmpty;
import static com.intellij.util.lang.CompoundRuntimeException.throwIfNotEmpty;
import static com.intellij.vcsUtil.VcsUtil.getFilePath;
import static java.util.Arrays.asList;
import static java.util.Collections.emptyList;
import static java.util.Collections.singletonList;
import static org.assertj.core.api.Assertions.assertThat;
import static org.jetbrains.idea.svn.SvnFixture.svnFixture;
import static org.jetbrains.idea.svn.api.Revision.WORKING;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class SvnRollbackTest {
  private final TestFixture<SvnFixture> svnFixture = svnFixture();

  private Disposable testRootDisposable = null;

  @BeforeEach
  public void before() throws Exception {
    SvnFixture fixture = svnFixture.get();
    fixture.enableSilentOperation(VcsConfiguration.StandardConfirmation.ADD);
    fixture.enableSilentOperation(VcsConfiguration.StandardConfirmation.REMOVE);

    testRootDisposable = Disposer.newDisposable("SvnRollbackTest");
    TestLoggerFactory.enableDebugLogging(testRootDisposable, RefreshSession.class);
  }

  @AfterEach
  public void after() {
    Disposer.dispose(testRootDisposable);
    testRootDisposable = null;
  }

  @Test
  public void testSimpleRollback() throws Exception {
    SvnFixture fixture = svnFixture.get();
    final VirtualFile a = fixture.createFileInCommand("a.txt", "test");
    fixture.checkin();

    fixture.editFileInCommand(a, "tset");
    fixture.refreshChanges();

    final Change change = fixture.getChangeListManager().getChange(a);
    assertNotNull(change);

    assertRollback(singletonList(change), emptyList());
  }

  @Test
  public void testRollbackMoveDir() throws Exception {
    SvnFixture fixture = svnFixture.get();
    final SubTree tree = fixture.new SubTree(fixture.getWorkingCopyDir());
    fixture.checkin();

    fixture.moveFileInCommand(tree.mySourceDir, tree.myTargetDir);
    fixture.refreshChanges();

    final Change change = assertMove(tree.mySourceDir);
    assertMove(tree.myS1File);
    assertMove(tree.myS2File);

    assertRollback(singletonList(change), emptyList());
  }

  @Test
  public void testRollbackMOveDirVariant() throws Exception {
    SvnFixture fixture = svnFixture.get();
    final SubTree tree = fixture.new SubTree(fixture.getWorkingCopyDir());
    fixture.checkin();

    fixture.disableSilentOperation(VcsConfiguration.StandardConfirmation.ADD);

    final VirtualFile unv = fixture.createFileInCommand(tree.mySourceDir, "unv.txt", "***");
    final File wasUnversioned = virtualToIoFile(unv);
    fixture.moveFileInCommand(tree.mySourceDir, tree.myTargetDir);
    fixture.refreshChanges();

    final Change change = assertMove(tree.mySourceDir);
    assertMove(tree.myS1File);
    final Change s2Change = assertMove(tree.myS2File);
    assertTrue(unv.isValid());
    assertTrue(!filesEqual(virtualToIoFile(unv), wasUnversioned));
    assertThat(wasUnversioned).doesNotExist();

    assertRollback(asList(change, s2Change), emptyList());

    assertThat(wasUnversioned).exists();
  }

  //IDEA-39943
  @Test
  public void testRollbackWithDeepUnversioned() throws Exception {
    SvnFixture fixture = svnFixture.get();
    final SubTree tree = fixture.new SubTree(fixture.getWorkingCopyDir());
    fixture.checkin();

    final VirtualFile inner = fixture.createDirInCommand(tree.mySourceDir, "inner");
    final VirtualFile innerFile = fixture.createFileInCommand(inner, "inInner.txt", "kdfjsdisdjiuewjfew wefn w");

    fixture.disableSilentOperation(VcsConfiguration.StandardConfirmation.ADD);

    final VirtualFile deepUnverioned = fixture.createFileInCommand(inner, "deepUnverioned.txt", "deepUnverioned");
    final File was = virtualToIoFile(deepUnverioned);

    fixture.checkin();
    fixture.runAndVerifyStatus("? root/source/inner/" + deepUnverioned.getName());
    fixture.update();

    fixture.renameFileInCommand(tree.mySourceDir, "newName");
    fixture.refreshChanges();
    Assumptions.assumeTrue(tree.mySourceDir.isValid(), "Suspecting blinking IDEA-182560. Test aborted.");

    final Change change = assertRename(tree.mySourceDir);
    assertMove(tree.myS1File);
    assertMove(tree.myS2File);
    assertMove(inner);
    assertMove(innerFile);

    assertTrue(!filesEqual(virtualToIoFile(deepUnverioned), was));
    assertThat(was).doesNotExist();

    assertRollback(singletonList(change), emptyList());

    assertThat(was).exists();
  }

  @Test
  public void testRollbackDeepEdit() throws Exception {
    SvnFixture fixture = svnFixture.get();
    final SubTree tree = fixture.new SubTree(fixture.getWorkingCopyDir());
    fixture.checkin();

    final VirtualFile inner = fixture.createDirInCommand(tree.mySourceDir, "inner");
    final VirtualFile innerFile = fixture.createFileInCommand(inner, "inInner.txt", "kdfjsdisdjiuewjfew wefn w");
    fixture.checkin();
    fixture.runAndVerifyStatus();
    fixture.update();

    fixture.editFileInCommand(innerFile, "some content");
    fixture.renameFileInCommand(tree.mySourceDir, "newName");
    fixture.refreshChanges();
    Assumptions.assumeTrue(tree.mySourceDir.isValid(), "Suspecting blinking IDEA-182560. Test aborted.");

    final Change change = assertRename(tree.mySourceDir);
    assertMove(tree.myS1File);
    assertMove(tree.myS2File);
    assertMove(inner);
    final Change innerChange = assertMove(innerFile);

    assertRollback(singletonList(change),
                   singletonList(new Change(innerChange.getBeforeRevision(), innerChange.getBeforeRevision(), FileStatus.MODIFIED)));
  }

  @Test
  public void testRollbackDirRenameWithDeepRenamesAndUnverioned() throws Exception {
    SvnFixture fixture = svnFixture.get();
    final SubTree tree = fixture.new SubTree(fixture.getWorkingCopyDir());
    fixture.checkin();

    final VirtualFile inner = fixture.createDirInCommand(tree.mySourceDir, "inner");
    final VirtualFile inner1 = fixture.createDirInCommand(inner, "inner1");
    final VirtualFile inner2 = fixture.createDirInCommand(inner1, "inner2");
    fixture.createFileInCommand(inner1, "inInner38432.txt", "kdfjsdisdjiuewjfew wefn w");
    final VirtualFile inner3 = fixture.createDirInCommand(inner2, "inner3");
    final VirtualFile innerFile = fixture.createFileInCommand(inner3, "inInner.txt", "kdfjsdisdjiuewjfew wefn w");
    final VirtualFile innerFile1 = fixture.createFileInCommand(inner3, "inInner1.txt", "kdfjsdisdjiuewjfew wefn w");

    fixture.disableSilentOperation(VcsConfiguration.StandardConfirmation.ADD);

    final VirtualFile deepUNversioned = fixture.createFileInCommand(inner3, "deep.txt", "deep");
    final File wasU = virtualToIoFile(deepUNversioned);
    final File wasLowestDir = virtualToIoFile(inner3);
    final File wasInnerFile1 = virtualToIoFile(innerFile1);
    final File wasInnerFile = virtualToIoFile(innerFile);
    fixture.checkin();
    fixture.runAndVerifyStatus("? root/source/inner/inner1/inner2/inner3/deep.txt");
    fixture.update();

    fixture.editFileInCommand(innerFile, "some content");
    final File inner2Before = virtualToIoFile(inner2);
    fixture.renameFileInCommand(inner2, "newName2");
    final File wasU2 = virtualToIoFile(deepUNversioned);
    final File inner2After = virtualToIoFile(inner2);
    final File wasInnerFileAfter = virtualToIoFile(innerFile);
    final File wasInnerFile1After = virtualToIoFile(innerFile1);
    final File wasLowestDirAfter = virtualToIoFile(inner3);

    fixture.renameFileInCommand(tree.mySourceDir, "newNameSource");
    assertThat(wasU).doesNotExist();
    assertThat(wasU2).doesNotExist();
    fixture.refreshChanges();
    Assumptions.assumeTrue(inner2.isValid(), "Suspecting blinking IDEA-182560. Test aborted.");
    Assumptions.assumeTrue(tree.mySourceDir.isValid(), "Suspecting blinking IDEA-182560. Test aborted.");

    final Change change = assertRename(tree.mySourceDir);
    assertMove(tree.myS1File);
    assertMove(tree.myS2File);
    assertMove(inner2);
    assertMove(inner);
    assertMove(innerFile);

    final Change fantomDelete1 = new Change(new SimpleContentRevision("1", getFilePath(wasLowestDir, true), "2"),
                                            new SimpleContentRevision("1", getFilePath(wasLowestDirAfter, true), "2"));
    final Change fantomDelete2 = new Change(new SimpleContentRevision("1", getFilePath(wasInnerFile1, false), "2"),
                                            new SimpleContentRevision("1", getFilePath(wasInnerFile1After, false), WORKING.toString()));

    assertRollback(
      singletonList(change),
      asList(new Change(new SimpleContentRevision("1", getFilePath(wasInnerFile, false), "2"),
                        new SimpleContentRevision("1", getFilePath(wasInnerFileAfter, false), WORKING.toString())),
             new Change(new SimpleContentRevision("1", getFilePath(inner2Before, true), "2"),
                        new SimpleContentRevision("1", getFilePath(inner2After, true), WORKING.toString())), fantomDelete1, fantomDelete2)
    );

    assertThat(wasU2).exists();
  }

  @Test
  public void testKeepDeepProperty() throws Exception {
    SvnFixture fixture = svnFixture.get();
    final SubTree tree = fixture.new SubTree(fixture.getWorkingCopyDir());
    fixture.checkin();

    final VirtualFile inner = fixture.createDirInCommand(tree.mySourceDir, "inner");
    final VirtualFile innerFile = fixture.createFileInCommand(inner, "inInner.txt", "kdfjsdisdjiuewjfew wefn w");
    fixture.checkin();
    fixture.runAndVerifyStatus();
    fixture.update();

    final File fileBefore = virtualToIoFile(innerFile);
    setProperty(fileBefore, "abc", "cde");
    assertEquals("cde", getProperty(virtualToIoFile(innerFile), "abc"));
    final File innerBefore = virtualToIoFile(inner);
    fixture.renameFileInCommand(inner, "innerNew");
    final File innerAfter = virtualToIoFile(inner);
    final File fileAfter = virtualToIoFile(innerFile);
    fixture.renameFileInCommand(tree.mySourceDir, "newName");
    fixture.refreshChanges();
    Assumptions.assumeTrue(inner.isValid(), "Suspecting blinking IDEA-182560. Test aborted.");
    Assumptions.assumeTrue(tree.mySourceDir.isValid(), "Suspecting blinking IDEA-182560. Test aborted.");

    final Change change = assertRename(tree.mySourceDir);
    assertMove(tree.myS1File);
    assertMove(tree.myS2File);
    assertMove(inner);
    assertMove(innerFile);
    assertEquals("cde", getProperty(virtualToIoFile(innerFile), "abc"));

    assertRollback(
      singletonList(change),
      asList(new Change(new SimpleContentRevision("1", getFilePath(innerBefore, true), "2"),
                        new SimpleContentRevision("1", getFilePath(innerAfter, true), WORKING.toString())),
             new Change(new SimpleContentRevision("1", getFilePath(fileBefore, false), "2"),
                        new SimpleContentRevision("1", getFilePath(fileAfter, false), WORKING.toString())))
    );

    assertEquals("cde", getProperty(fileAfter, "abc"));
  }

  private String getProperty(File file, String name) throws SvnBindException {
    SvnFixture fixture = svnFixture.get();
    PropertyValue value = fixture.getVcs().getFactory(file).createPropertyClient().getProperty(Target.on(file), name, false, WORKING);

    return PropertyValue.toString(value);
  }

  private void setProperty(final File file, final String name, final String value) throws SvnBindException {
    SvnFixture fixture = svnFixture.get();
    fixture.getVcs().getFactory(file).createPropertyClient().setProperty(file, name, PropertyValue.create(value), Depth.EMPTY, true);
  }

  @Test
  public void testRollbackDelete() throws Exception {
    SvnFixture fixture = svnFixture.get();
    final SubTree tree = fixture.new SubTree(fixture.getWorkingCopyDir());
    fixture.checkin();

    final FilePath fpSource = getFilePath(virtualToIoFile(tree.mySourceDir), true);
    final FilePath fpT11 = getFilePath(virtualToIoFile(tree.myTargetFiles.get(0)), false);
    fixture.deleteFileInCommand(tree.mySourceDir);
    fixture.deleteFileInCommand(tree.myTargetFiles.get(0));
    fixture.refreshChanges();

    final Change change = assertDelete(fpSource);
    final Change t11Change = assertDelete(fpT11);

    assertRollback(asList(change, t11Change), emptyList());
  }

  @Test
  public void testRollbackAdd() throws Exception {
    SvnFixture fixture = svnFixture.get();
    final SubTree tree = fixture.new SubTree(fixture.getWorkingCopyDir());
    fixture.checkin();

    final VirtualFile newDir = fixture.createDirInCommand(tree.mySourceDir, "newDir");
    final VirtualFile inNewDir = fixture.createFileInCommand(newDir, "f.txt", "12345");
    final VirtualFile inSource = fixture.createFileInCommand(tree.myTargetDir, "newF.txt", "54321");
    assertTrue(newDir != null && inNewDir != null && inSource != null);
    fixture.refreshChanges();

    final Change change = assertAdd(newDir);
    assertAdd(inNewDir);
    final Change inSourceChange = assertAdd(inSource);

    assertRollback(asList(change, inSourceChange), emptyList());
  }

  // move directory with unversioned dir + check edit
  @Test
  public void testRollbackRenameDirWithUnversionedDir() throws Exception {
    SvnFixture fixture = svnFixture.get();
    final SubTree tree = fixture.new SubTree(fixture.getWorkingCopyDir());
    fixture.checkin();

    final String editedText = "s1 edited";
    fixture.editFileInCommand(tree.myS1File, editedText);

    fixture.disableSilentOperation(VcsConfiguration.StandardConfirmation.ADD);

    final VirtualFile unverionedDir = fixture.createDirInCommand(tree.mySourceDir, "unverionedDir");
    final String unvText = "unv content";
    final VirtualFile unvFile = fixture.createFileInCommand(unverionedDir, "childFile", unvText);
    final File wasUnvDir = virtualToIoFile(unverionedDir);
    final File wasUnvFile = virtualToIoFile(unvFile);
    fixture.renameFileInCommand(tree.mySourceDir, "renamed");
    fixture.refreshChanges();
    Assumptions.assumeTrue(tree.mySourceDir.isValid(), "Suspecting blinking IDEA-182560. Test aborted.");

    final Change dirChange = assertRename(tree.mySourceDir);
    final Change s1Change = assertMove(tree.myS1File);
    assertEquals(FileStatus.UNKNOWN, fixture.getChangeListManager().getStatus(unverionedDir));
    assertThat(wasUnvDir).doesNotExist();
    assertEquals(FileStatus.UNKNOWN, fixture.getChangeListManager().getStatus(unvFile));
    assertThat(wasUnvFile).doesNotExist();

    assertRollback(singletonList(dirChange),
                   singletonList(new Change(s1Change.getBeforeRevision(), s1Change.getBeforeRevision(), FileStatus.MODIFIED)));

    assertThat(wasUnvDir).exists();
    assertThat(wasUnvFile).exists();
  }

  @Test
  public void testRollbackDirWithIgnored() throws Exception {
    SvnFixture fixture = svnFixture.get();
    final SubTree tree = fixture.new SubTree(fixture.getWorkingCopyDir());
    fixture.checkin();

    fixture.disableSilentOperation(VcsConfiguration.StandardConfirmation.ADD);

    VirtualFile ignored = fixture.createFileInCommand(tree.mySourceDir, "ign.txt", "ignored");
    final File wasIgnored = virtualToIoFile(ignored);
    final FileGroupInfo groupInfo = new FileGroupInfo();
    groupInfo.onFileEnabled(ignored);
    SvnPropertyService.doAddToIgnoreProperty(fixture.getVcs(), false, new VirtualFile[]{ignored}, groupInfo);
    fixture.refreshChanges();

    assertEquals(FileStatus.IGNORED, fixture.getChangeListManager().getStatus(ignored));

    fixture.renameFileInCommand(tree.mySourceDir, "renamed");
    fixture.refreshChanges();
    Assumptions.assumeTrue(tree.mySourceDir.isValid(), "Suspecting blinking IDEA-182560. Test aborted.");

    final Change dirChange = assertRename(tree.mySourceDir);
    assertMove(tree.myS1File);
    assertMove(tree.myS2File);
    assertThat(wasIgnored).doesNotExist();
    assertEquals(FileStatus.IGNORED, fixture.getChangeListManager().getStatus(ignored));

    assertRollback(singletonList(dirChange), emptyList());

    ignored = StandardFileSystems.local().refreshAndFindFileByPath(wasIgnored.getAbsolutePath());
    // ignored property was not committed
    assertEquals(FileStatus.UNKNOWN, fixture.getChangeListManager().getStatus(ignored));
    assertThat(wasIgnored).exists();
  }

  @Test
  public void testRollbackDirWithCommittedIgnored() throws Exception {
    SvnFixture fixture = svnFixture.get();
    final SubTree tree = fixture.new SubTree(fixture.getWorkingCopyDir());
    fixture.checkin();

    fixture.disableSilentOperation(VcsConfiguration.StandardConfirmation.ADD);

    VirtualFile ignored = fixture.createFileInCommand(tree.mySourceDir, "ign.txt", "ignored");
    final File wasIgnored = virtualToIoFile(ignored);
    final FileGroupInfo groupInfo = new FileGroupInfo();
    groupInfo.onFileEnabled(ignored);
    SvnPropertyService.doAddToIgnoreProperty(fixture.getVcs(), false, new VirtualFile[]{ignored}, groupInfo);
    fixture.checkin();
    fixture.refreshChanges();
    fixture.update();

    assertEquals(FileStatus.IGNORED, fixture.getChangeListManager().getStatus(ignored));

    fixture.renameFileInCommand(tree.mySourceDir, "renamed");
    fixture.refreshChanges();
    Assumptions.assumeTrue(tree.mySourceDir.isValid(), "Suspecting blinking IDEA-182560. Test aborted.");

    final Change dirChange = assertRename(tree.mySourceDir);
    assertMove(tree.myS1File);
    assertMove(tree.myS2File);
    assertThat(wasIgnored).doesNotExist();
    assertEquals(FileStatus.IGNORED, fixture.getChangeListManager().getStatus(ignored));

    assertRollback(singletonList(dirChange), emptyList());

    ignored = StandardFileSystems.local().refreshAndFindFileByPath(wasIgnored.getAbsolutePath());
    // ignored property was committed
    assertEquals(FileStatus.IGNORED, fixture.getChangeListManager().getStatus(ignored));
    assertThat(wasIgnored).exists();
  }

  @Test
  public void testListAllChangesForRevert() throws Exception {
    SvnFixture fixture = svnFixture.get();
    final SubTree tree = fixture.new SubTree(fixture.getWorkingCopyDir());
    fixture.checkin();

    final String editedText = "s1 edited";
    fixture.editFileInCommand(tree.myS1File, editedText);
    fixture.renameFileInCommand(tree.mySourceDir, "renamed");
    fixture.refreshChanges();
    Assumptions.assumeTrue(tree.mySourceDir.isValid(), "Suspecting blinking IDEA-182560. Test aborted.");

    final Change dirChange = assertRename(tree.mySourceDir);
    final Change s1Change = assertMove(tree.myS1File);
    final Change s2Change = assertMove(tree.myS2File);

    assertRollback(asList(dirChange, s1Change, s2Change), emptyList());
  }

  @Test
  public void testKeepOneUnderRenamed() throws Exception {
    SvnFixture fixture = svnFixture.get();
    final SubTree tree = fixture.new SubTree(fixture.getWorkingCopyDir());
    fixture.checkin();

    final File was2 = virtualToIoFile(tree.myS2File);
    fixture.editFileInCommand(tree.myS1File, "s1 edited");
    fixture.editFileInCommand(tree.myS2File, "s2 edited");
    fixture.renameFileInCommand(tree.mySourceDir, "renamed");
    fixture.refreshChanges();
    Assumptions.assumeTrue(tree.mySourceDir.isValid(), "Suspecting blinking IDEA-182560. Test aborted.");

    final Change dirChange = assertRename(tree.mySourceDir);
    final Change s1Change = assertMove(tree.myS1File);
    assertMove(tree.myS2File);

    final FilePath fp = getFilePath(was2, false);
    assertRollback(asList(dirChange, s1Change), singletonList(
      new Change(new SimpleContentRevision("1", fp, "1"), new SimpleContentRevision("1", fp, WORKING.toString()))));
  }

  @Test
  public void testRollbackLocallyDeletedSimple() throws Exception {
    SvnFixture fixture = svnFixture.get();
    final SubTree tree = fixture.new SubTree(fixture.getWorkingCopyDir());
    fixture.checkin();

    fixture.disableSilentOperation(VcsConfiguration.StandardConfirmation.REMOVE);

    final File wasFile = virtualToIoFile(tree.myS1File);
    fixture.deleteFileInCommand(tree.myS1File);
    fixture.refreshChanges();

    final List<LocallyDeletedChange> deletedFiles = fixture.getChangeListManager().getDeletedFiles();
    assertNotNull(deletedFiles);
    assertEquals(1, deletedFiles.size());
    assertEquals(wasFile, deletedFiles.get(0).getPath().getIOFile());

    assertRollbackLocallyDeleted(singletonList(deletedFiles.get(0).getPath()), emptyList());
  }

  @Test
  public void testRollbackLocallyDeletedSimpleDir() throws Exception {
    SvnFixture fixture = svnFixture.get();
    final SubTree tree = fixture.new SubTree(fixture.getWorkingCopyDir());
    fixture.checkin();

    fixture.disableSilentOperation(VcsConfiguration.StandardConfirmation.REMOVE);

    final File wasFile = virtualToIoFile(tree.mySourceDir);
    final File wasFileS1 = virtualToIoFile(tree.myS1File);
    final File wasFileS2 = virtualToIoFile(tree.myS2File);
    fixture.deleteFileInCommand(tree.mySourceDir);
    fixture.refreshChanges();

    final List<LocallyDeletedChange> deletedFiles = fixture.getChangeListManager().getDeletedFiles();
    assertNotNull(deletedFiles);
    assertEquals(3, deletedFiles.size());

    final Set<File> files = ContainerUtil.newHashSet(wasFile, wasFileS1, wasFileS2);
    for (LocallyDeletedChange file : deletedFiles) {
      files.remove(file.getPath().getIOFile());
    }
    assertTrue(files.isEmpty());

    assertRollbackLocallyDeleted(singletonList(getFilePath(wasFile, true)), emptyList());
  }

  @Test
  public void testRollbackAddedLocallyDeleted() throws Exception {
    SvnFixture fixture = svnFixture.get();
    final SubTree tree = fixture.new SubTree(fixture.getWorkingCopyDir());
    fixture.checkin();

    VirtualFile f1 = fixture.createFileInCommand(tree.mySourceDir, "f1", "4");
    VirtualFile dir = fixture.createDirInCommand(tree.mySourceDir, "dirrr");
    VirtualFile f2 = fixture.createFileInCommand(dir, "f2", "411");
    fixture.refreshChanges();

    assertAdd(f1);
    assertAdd(dir);
    assertAdd(f2);

    fixture.disableSilentOperation(VcsConfiguration.StandardConfirmation.REMOVE);

    final File wasFile1 = virtualToIoFile(f1);
    final File wasFile2 = virtualToIoFile(dir);
    final File wasFile3 = virtualToIoFile(f2);
    fixture.deleteFileInCommand(f1);
    fixture.deleteFileInCommand(dir);
    fixture.refreshChanges();

    final List<LocallyDeletedChange> deletedFiles = fixture.getChangeListManager().getDeletedFiles();
    assertNotNull(deletedFiles);
    assertEquals(3, deletedFiles.size());
    final Set<File> files = ContainerUtil.newHashSet(wasFile1, wasFile2, wasFile3);
    assertTrue(files.contains(deletedFiles.get(0).getPath().getIOFile()));
    assertTrue(files.contains(deletedFiles.get(1).getPath().getIOFile()));
    assertTrue(files.contains(deletedFiles.get(2).getPath().getIOFile()));

    assertRollbackLocallyDeleted(asList(getFilePath(wasFile2, true), getFilePath(wasFile1, false)), emptyList());
  }

  @Test
  public void testRollbackMovedDirectoryLocallyDeleted() throws Exception {
    SvnFixture fixture = svnFixture.get();
    final SubTree tree = fixture.new SubTree(fixture.getWorkingCopyDir());
    fixture.checkin();

    final File wasInitially = virtualToIoFile(tree.mySourceDir);
    assertThat(wasInitially).exists();
    fixture.moveFileInCommand(tree.mySourceDir, tree.myTargetDir);
    assertThat(wasInitially).doesNotExist();
    fixture.refreshChanges();

    assertMove(tree.mySourceDir);
    final File was = virtualToIoFile(tree.mySourceDir);
    assertNotSame(wasInitially, was);

    fixture.disableSilentOperation(VcsConfiguration.StandardConfirmation.REMOVE);

    fixture.deleteFileInCommand(tree.mySourceDir);
    fixture.runAndVerifyStatus(
      "D root/source",
      "> moved to root/target/source",
      "D root/source/s1.txt",
      "D root/source/s2.txt",
      "! root/target/source",
      "! root/target/source/s1.txt",
      "! root/target/source/s2.txt"
    );

    assertRollbackLocallyDeleted(singletonList(getFilePath(was, true)), emptyList());

    fixture.runAndVerifyStatusSorted("D root/source", "D root/source/s1.txt", "D root/source/s2.txt");
  }

  private void assertRollback(List<Change> changes, final List<Change> allowedAfter) throws VcsException {
    SvnFixture fixture = svnFixture.get();
    fixture.rollback(changes);
    fixture.refreshChanges();

    List<LocalChangeList> lists = fixture.getChangeListManager().getChangeLists();
    final HashSet<Change> afterCopy = new HashSet<>(allowedAfter);
    for (LocalChangeList list : lists) {
      for (Change change : list.getChanges()) {
        assertTrue(afterCopy.remove(change));
      }
    }
    assertTrue(afterCopy.isEmpty());
  }

  private void assertRollbackLocallyDeleted(final List<FilePath> locally, final List<FilePath> allowed) throws VcsException {
    SvnFixture fixture = svnFixture.get();
    final List<VcsException> exceptions = new ArrayList<>();
    fixture.getVcs().createRollbackEnvironment().rollbackMissingFileDeletion(locally, exceptions, RollbackProgressListener.EMPTY);
    throwIfNotEmpty(exceptions);
    fixture.refreshChanges();

    final List<LocallyDeletedChange> deletedFiles = fixture.getChangeListManager().getDeletedFiles();
    if (allowed == null || allowed.isEmpty()) {
      assertTrue(isEmpty(deletedFiles));
    }
    final ArrayList<FilePath> copy = new ArrayList<>(allowed);
    for (LocallyDeletedChange file : deletedFiles) {
      copy.remove(file.getPath());
    }
    assertTrue(copy.isEmpty());
  }

  private Change assertAdd(VirtualFile file) {
    return assertChangeFor(file, change -> change.getBeforeRevision() == null);
  }

  private Change assertDelete(FilePath fpSource) {
    return assertChangeFor(fpSource, change -> change.getAfterRevision() == null);
  }

  private Change assertMove(VirtualFile file) {
    return assertChangeFor(file, change -> change.isMoved());
  }

  private Change assertRename(VirtualFile file) {
    return assertChangeFor(file, change -> change.isRenamed());
  }

  private Change assertChangeFor(VirtualFile file, Condition<Change> check) {
    if (!file.isValid()) Logger.getInstance(SvnRollbackTest.class).warn("File is invalid: " + file);
    return assertChangeFor(getFilePath(file), check);
  }

  private Change assertChangeFor(final FilePath file, Condition<Change> check) {
    SvnFixture fixture = svnFixture.get();
    Change change = fixture.getChangeListManager().getChange(file);
    assertTrue(change != null && check.value(change), String.format("Wrong change: %s\nAll changes: %s", change, fixture.getChangeListManager().getAllChanges()));
    return change;
  }
}
