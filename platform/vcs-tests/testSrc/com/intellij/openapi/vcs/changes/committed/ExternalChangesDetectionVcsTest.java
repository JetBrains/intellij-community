// Copyright 2000-2019 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.openapi.vcs.changes.committed;

import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.vcs.FilePath;
import com.intellij.openapi.vcs.ProjectLevelVcsManager;
import com.intellij.openapi.vcs.changes.ChangeListManagerGate;
import com.intellij.openapi.vcs.changes.ChangeListManagerImpl;
import com.intellij.openapi.vcs.changes.ChangeProvider;
import com.intellij.openapi.vcs.changes.ChangelistBuilder;
import com.intellij.openapi.vcs.changes.VcsDirtyScope;
import com.intellij.openapi.vcs.changes.VcsDirtyScopeManager;
import com.intellij.openapi.vcs.impl.ProjectLevelVcsManagerImpl;
import com.intellij.openapi.vfs.StandardFileSystems;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VirtualFileSystem;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.fixtures.IdeaTestFixtureFactory;
import com.intellij.testFramework.fixtures.TempDirTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.testFramework.vcs.VcsTestFixture;
import com.intellij.util.Processor;
import com.intellij.vcsUtil.VcsUtil;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.util.List;
import java.util.regex.Pattern;

import static com.intellij.openapi.vcs.changes.ChangeListManagerExtensionsKt.getUnversionedFiles;
import static com.intellij.testFramework.vcs.VcsTestFixturesKt.vcsTestFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class ExternalChangesDetectionVcsTest {
  private final TestFixture<VcsTestFixture> vcsFixture = vcsTestFixture();

  private MockAbstractVcs myVcs;
  private ProjectLevelVcsManagerImpl myVcsManager;
  private VirtualFileSystem myLFS;
  private ChangeListManagerImpl myChangeListManager;
  private VcsDirtyScopeManager myVcsDirtyScopeManager;
  private TempDirTestFixture myTempDirTestFixture;
  private File myClientRoot;

  @BeforeEach
  public void setUp() throws Exception {
    VcsTestFixture fixture = vcsFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      final IdeaTestFixtureFactory fixtureFactory = IdeaTestFixtureFactory.getFixtureFactory();
      myTempDirTestFixture = fixtureFactory.createTempDirTestFixture();
      myTempDirTestFixture.setUp();

      myClientRoot = new File(myTempDirTestFixture.getTempDirPath(), "clientroot");
      myClientRoot.mkdir();

      fixture.initProject(myClientRoot, fixture.getTestName());

      myVcs = new MockAbstractVcs(fixture.getProject());
      myVcs.setChangeProvider(new MyMockChangeProvider());
      myVcsManager = (ProjectLevelVcsManagerImpl)ProjectLevelVcsManager.getInstance(fixture.getProject());
      myVcsManager.registerVcs(myVcs);
      myVcsManager.setDirectoryMapping(myClientRoot.getPath(), myVcs.getName());

      myLFS = StandardFileSystems.local();
      myChangeListManager = ChangeListManagerImpl.getInstanceImpl(fixture.getProject());
      myVcsDirtyScopeManager = VcsDirtyScopeManager.getInstance(fixture.getProject());
    });
  }

  @AfterEach
  public void tearDown() throws Exception {
    VcsTestFixture fixture = vcsFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      myVcsManager.unregisterVcs(myVcs);
      myVcs = null;
      myVcsManager = null;
      myChangeListManager = null;
      myVcsDirtyScopeManager = null;
      fixture.tearDownProject();
      myTempDirTestFixture.tearDown();
      myTempDirTestFixture = null;
      FileUtil.delete(myClientRoot);
    });
  }

  @Test
  public void testDeletion() throws Exception {
    VcsTestFixture fixture = vcsFixture.get();
    final File f = new File(myClientRoot, "f.txt");
    f.createNewFile();
    final VirtualFile vf = myLFS.refreshAndFindFileByPath(f.getAbsolutePath());
    myChangeListManager.ensureUpToDate();
    assertTrue(getUnversionedFiles(myChangeListManager).contains(vf));
    FileUtil.delete(f);
    fixture.getWorkingCopyDir().refresh(false, true);
    myChangeListManager.ensureUpToDate();
    assertTrue(getUnversionedFiles(myChangeListManager).isEmpty());
  }

  @Test
  public void testGeneration() throws Exception {
    VcsTestFixture fixture = vcsFixture.get();
    for (int i = 0; i < 100; i++) {
      final File f = new File(myClientRoot, "f" + i + ".txt");
      f.createNewFile();
    }
    fixture.getWorkingCopyDir().refresh(false, true);
    myChangeListManager.ensureUpToDate();
    final List<VirtualFile> unversionedFiles = getUnversionedFiles(myChangeListManager);
    final Pattern pattern = Pattern.compile("f([0-9])+\\.txt");
    int cnt = 0;
    for (VirtualFile unversionedFile : unversionedFiles) {
      if (VfsUtilCore.isAncestor(fixture.getWorkingCopyDir(), unversionedFile, true)) {
        ++cnt;
        assertTrue(pattern.matcher(unversionedFile.getName()).matches());
      }
    }
    assertEquals(100, cnt);
  }

  /*@Test
  public void testMoveDir() throws Exception {
    final File root = new File(myClientRoot, "was");
    root.mkdir();
    for (int i = 0; i < 10; i++) {
      final File dir = new File(root, "dir" + i);
      dir.mkdir();
      for (int j = 0; j < 10; j++) {
        final File f = new File(dir, "f" + j + ".txt");
        f.createNewFile();
      }
    }
    myWorkingCopyDir.refresh(false, true);
    myChangeListManager.ensureUpToDate(false);
    List<VirtualFile> unversionedFiles = ((ChangeListManagerImpl)myChangeListManager).getUnversionedFiles();
    final Pattern pattern = Pattern.compile("f([0-9])+\\.txt");
    final Pattern patternDir = Pattern.compile("dir([0-9])+");
    int cnt = 0;
    for (VirtualFile unversionedFile : unversionedFiles) {
      if (VfsUtil.isAncestor(myWorkingCopyDir, unversionedFile, true) && (! "was".equals(unversionedFile.getName()))) {
        ++ cnt;
        Assert.assertTrue(pattern.matcher(unversionedFile.getName()).matches() || patternDir.matcher(unversionedFile.getName()).matches());
      }
    }
    Assert.assertEquals(110, cnt);
    final File renamedFile = new File(myClientRoot, "newName");
    FileUtil.copyDir(root, renamedFile);
    FileUtil.delete(root);

    myWorkingCopyDir.refresh(false, true);
    myChangeListManager.ensureUpToDate(false);
    unversionedFiles = ((ChangeListManagerImpl)myChangeListManager).getUnversionedFiles();

    cnt = 0;
    for (VirtualFile unversionedFile : unversionedFiles) {
      if (VfsUtil.isAncestor(myWorkingCopyDir, unversionedFile, true) && (! "newName".equals(unversionedFile.getName()))) {
        ++ cnt;
        Assert.assertTrue((pattern.matcher(unversionedFile.getName()).matches() || patternDir.matcher(unversionedFile.getName()).matches()));
        if (unversionedFile.getPath().indexOf("newName") == -1) {
          System.out.println("wrong " + unversionedFile.getPath());
        }
      }
    }
    Assert.assertEquals(110, cnt);
  }*/

  private static class MyMockChangeProvider implements ChangeProvider {
    @Override
    public void getChanges(@NotNull VcsDirtyScope dirtyScope,
                           @NotNull final ChangelistBuilder builder,
                           @NotNull ProgressIndicator progress,
                           @NotNull ChangeListManagerGate addGate) {
      for (FilePath path : dirtyScope.getDirtyFiles()) {
        builder.processUnversionedFile(path);
      }
      final Processor<VirtualFile> processor = vf -> {
        builder.processUnversionedFile(VcsUtil.getFilePath(vf));
        return true;
      };
      for (FilePath dir : dirtyScope.getRecursivelyDirtyDirectories()) {
        VfsUtilCore.processFilesRecursively(dir.getVirtualFile(), processor);
      }
    }

    @Override
    public boolean isModifiedDocumentTrackingRequired() {
      return false;
    }
  }
}
