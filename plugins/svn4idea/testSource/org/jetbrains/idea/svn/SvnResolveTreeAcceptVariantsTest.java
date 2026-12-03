// Copyright 2000-2021 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package org.jetbrains.idea.svn;

import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vcs.FilePath;
import com.intellij.openapi.vcs.VcsConfiguration;
import com.intellij.openapi.vcs.changes.Change;
import com.intellij.openapi.vfs.VfsUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import one.util.streamex.StreamEx;
import org.jetbrains.idea.svn.TreeConflictData.DirToDir;
import org.jetbrains.idea.svn.TreeConflictData.DirToFile;
import org.jetbrains.idea.svn.TreeConflictData.FileToDir;
import org.jetbrains.idea.svn.TreeConflictData.FileToFile;
import org.jetbrains.idea.svn.info.Info;
import org.jetbrains.idea.svn.status.Status;
import org.jetbrains.idea.svn.treeConflict.SvnTreeConflictResolver;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Named;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.Parameter;
import org.junit.jupiter.params.ParameterizedClass;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Collection;
import java.util.stream.Stream;

import static com.intellij.openapi.util.io.FileUtil.toSystemIndependentName;
import static com.intellij.openapi.vfs.VfsUtilCore.getRelativePath;
import static com.intellij.openapi.vfs.VfsUtilCore.virtualToIoFile;
import static com.intellij.testFramework.EdtTestUtil.runInEdtAndWait;
import static com.intellij.vcsUtil.VcsUtil.getFilePath;
import static org.assertj.core.api.Assertions.assertThat;
import static org.jetbrains.idea.svn.SvnFixture.svnFixture;
import static org.jetbrains.idea.svn.SvnUtil.getRelativeUrl;
import static org.jetbrains.idea.svn.status.StatusType.STATUS_ADDED;
import static org.jetbrains.idea.svn.status.StatusType.STATUS_DELETED;
import static org.jetbrains.idea.svn.status.StatusType.STATUS_MODIFIED;
import static org.jetbrains.idea.svn.status.StatusType.STATUS_NORMAL;
import static org.jetbrains.idea.svn.status.StatusType.STATUS_REPLACED;
import static org.jetbrains.idea.svn.status.StatusType.STATUS_UNVERSIONED;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

@TestApplication
@ParameterizedClass(name = "{1}")
@MethodSource("data")
public class SvnResolveTreeAcceptVariantsTest {
  private final TestFixture<SvnFixture> svnFixture = svnFixture();

  private VirtualFile myTheirs;
  private SvnClientRunnerImpl mySvnClientRunner;

  @Parameter(0)
  public TreeConflictData.Data conflictData;
  @Parameter(1)
  public String conflictName;
  private FilePath conflictFile;
  private Change conflictChange;

  public static Collection<Object[]> data() {
    return StreamEx.of(FileToFile.class, DirToDir.class, DirToFile.class, FileToDir.class)
      .flatMap(aClass -> Stream.of(aClass.getDeclaredFields()))
      .filter(field -> Modifier.isStatic(field.getModifiers()))
      // DirToDir.MINE_EDIT_THEIRS_DELETE - no more a conflict since 1.7.7
      .filter(field -> getStaticFieldValue(field) != DirToDir.MINE_EDIT_THEIRS_DELETE)
      .map(field -> {
        String name = field.getDeclaringClass().getSimpleName() + "." + field.getName();
        return new Object[]{getStaticFieldValue(field), Named.of(name, name)};
      })
      .toList();
  }

  @BeforeEach
  public void before() throws Exception {
    SvnFixture fixture = svnFixture.get();
    fixture.disableSilentOperation(VcsConfiguration.StandardConfirmation.ADD);

    mySvnClientRunner = new SvnClientRunnerImpl(fixture.getRunner());
    fixture.setTraceClient(true);

    setUpConflict();
  }

  private void setUpConflict() throws Exception {
    SvnFixture fixture = svnFixture.get();
    myTheirs = fixture.getTempDirFixture().findOrCreateDir("theirs");
    mySvnClientRunner.checkout(fixture.getRepoUrl(), myTheirs);
    myTheirs.refresh(false, true);

    createSubTree();
    runInEdtAndWait(() -> new ConflictCreator(fixture.getVcs(), myTheirs, fixture.getWorkingCopyDir(), conflictData, mySvnClientRunner).create());
    fixture.refreshChanges();

    boolean isDirectory = conflictName.startsWith("DirTo");
    conflictFile = getFilePath(new File(fixture.getWorkingCopyDir().getPath(), conflictData.getConflictFile()), isDirectory);
    conflictChange = fixture.getChangeListManager().getChange(conflictFile);
    assertNotNull(conflictChange);
    assertTrue(conflictChange instanceof ConflictedSvnChange);
  }

  @Test
  public void testMineFull() throws Exception {
    SvnFixture fixture = svnFixture.get();
    new SvnTreeConflictResolver(fixture.getVcs(), conflictFile, null).resolveSelectMineFull();
    myTheirs.refresh(false, true);
    fixture.refreshVfs();

    checkStatusesAfterMineFullResolve();
    checkFileContents();
  }

  @Test
  public void testTheirsFull() throws Exception {
    SvnFixture fixture = svnFixture.get();
    FilePath beforePath = conflictChange.isMoved() || conflictChange.isRenamed() ? conflictChange.getBeforeRevision().getFile() : null;

    new SvnTreeConflictResolver(fixture.getVcs(), conflictFile, beforePath).resolveSelectTheirsFull();
    myTheirs.refresh(false, true);
    fixture.refreshVfs();

    VfsUtil.processFileRecursivelyWithoutIgnored(myTheirs, file -> {
      final String relative = getRelativePath(file, myTheirs, File.separatorChar);
      File workingFile = new File(fixture.getWorkingCopyDir().getPath(), relative);
      boolean exists = workingFile.exists();
      if (!exists) {
        if (conflictData.isExcludedFromToTheirsCheck(toSystemIndependentName(relative))) return true;

        fail(createTestFailedComment(relative));
      }
      final File theirsFile = virtualToIoFile(file);
      Info theirsInfo = fixture.getVcs().getInfo(theirsFile);
      Info thisInfo = fixture.getVcs().getInfo(workingFile);
      if (theirsInfo != null) {
        assertEquals(theirsInfo.getRevision().getNumber(), thisInfo.getRevision().getNumber(), createTestFailedComment(relative) + ", theirs: " + theirsInfo.getRevision().getNumber() + ", mine: "
                     + thisInfo.getRevision().getNumber());
        if (!theirsFile.isDirectory()) {
          try {
            assertEquals(FileUtil.loadFile(theirsFile), FileUtil.loadFile(workingFile));
          }
          catch (IOException e) {
            fail(e.getMessage());
          }
        }
      }
      return true;
    });
  }

  private void checkFileContents() throws IOException {
    SvnFixture fixture = svnFixture.get();
    for (TreeConflictData.FileData leftFile : conflictData.getLeftFiles()) {
      if (!leftFile.myIsDir && !StringUtil.isEmpty(leftFile.myContents)) {
        final File ioFile = new File(fixture.getWorkingCopyDir().getPath(), leftFile.myRelativePath);
        assertThat(ioFile).exists();
        assertEquals(leftFile.myContents, FileUtil.loadFile(ioFile));
      }
    }
  }

  private void checkStatusesAfterMineFullResolve() {
    SvnFixture fixture = svnFixture.get();
    assertNull(SvnUtil.getStatus(fixture.getVcs(), conflictFile.getIOFile()).getTreeConflict(), createTestFailedComment(conflictFile.getPath()) + " tree conflict resolved");
    for (TreeConflictData.FileData file : conflictData.getLeftFiles()) {
      File exFile = new File(fixture.getWorkingCopyDir().getPath(), file.myRelativePath);
      final Status status = SvnUtil.getStatus(fixture.getVcs(), exFile);
      boolean theirsExists = new File(myTheirs.getPath(), file.myRelativePath).exists();

      if (STATUS_UNVERSIONED.equals(file.myNodeStatus)) {
        assertTrue(exFile.exists(), createTestFailedComment(exFile.getPath()) + " (file exists)");
        if (theirsExists) {
          // should be deleted
          assertTrue(status == null || status.is(STATUS_DELETED), createTestFailedComment(exFile.getPath()) + " (unversioned)");
        } else {
          // unversioned
          assertTrue(status == null || status.is(STATUS_UNVERSIONED), createTestFailedComment(exFile.getPath()) + " (unversioned)");
        }
      }
      else if (STATUS_DELETED.equals(file.myNodeStatus)) {
        assertTrue(status != null && status.is(file.myNodeStatus), createTestFailedComment(exFile.getPath()) + " (deleted status)");
      }
      else if (STATUS_ADDED.equals(file.myNodeStatus)) {
        assertTrue(exFile.exists(), createTestFailedComment(exFile.getPath()) + " (file exists)");
        if (theirsExists) {
          assertTrue(status != null && status.is(STATUS_REPLACED), createTestFailedComment(exFile.getPath()) + " (added status)");
        } else {
          assertTrue(status != null && status.is(STATUS_ADDED), createTestFailedComment(exFile.getPath()) + " (added status)");
        }
      } else {
        if (status.is(STATUS_ADDED)) {
          // in theirs -> deleted
          assertFalse(theirsExists, createTestFailedComment(file.myRelativePath) + " check deleted in theirs");
        } else {
          if (theirsExists) {
            assertTrue(status != null && status.is(STATUS_REPLACED), createTestFailedComment(exFile.getPath()) + " (normal node status)");
          } else {
            assertTrue(status != null && status.is(STATUS_NORMAL, STATUS_MODIFIED), createTestFailedComment(exFile.getPath()) + " (normal node status)");
          }
        }
        if (file.myCopyFrom != null) {
          assertTrue(status != null && file.myCopyFrom.equals(getRelativeUrl(fixture.getRepositoryUrl(), status.getCopyFromUrl())), createTestFailedComment(exFile.getPath()) + " (copied status)");
        }
        else {
          assertTrue(status != null && status.is(file.myContentsStatus), createTestFailedComment(exFile.getPath()) + " (modified text status)");
        }
      }
    }
  }

  private String createTestFailedComment(final String path) {
    SvnFixture fixture = svnFixture.get();
    return "File: " + path + " in: " + fixture.getWorkingCopyDir().getPath();
  }

  private static Object getStaticFieldValue(Field field) {
    try {
      return field.get(null);
    }
    catch (IllegalAccessException e) {
      throw new RuntimeException(e);
    }
  }

  private void createSubTree() throws Exception {
    SvnFixture fixture = svnFixture.get();
    fixture.enableSilentOperation(VcsConfiguration.StandardConfirmation.ADD);
    fixture.enableSilentOperation(VcsConfiguration.StandardConfirmation.REMOVE);

    mySvnClientRunner.checkin(fixture.getWorkingCopyDir());
    fixture.new SubTree(fixture.getWorkingCopyDir());
    mySvnClientRunner.checkin(fixture.getWorkingCopyDir());
    mySvnClientRunner.update(myTheirs);
    mySvnClientRunner.update(fixture.getWorkingCopyDir());

    fixture.disableSilentOperation(VcsConfiguration.StandardConfirmation.ADD);
    fixture.disableSilentOperation(VcsConfiguration.StandardConfirmation.REMOVE);
  }
}
