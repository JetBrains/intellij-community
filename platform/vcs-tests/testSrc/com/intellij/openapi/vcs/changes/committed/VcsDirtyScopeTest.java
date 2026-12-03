// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.openapi.vcs.changes.committed;

import com.intellij.ide.impl.OpenProjectTask;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.vcs.FilePath;
import com.intellij.openapi.vcs.ProjectLevelVcsManager;
import com.intellij.openapi.vcs.VcsDirectoryMapping;
import com.intellij.openapi.vcs.changes.VcsDirtyScopeImpl;
import com.intellij.openapi.vcs.impl.ProjectLevelVcsManagerImpl;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.ui.UIUtil;
import com.intellij.vcsUtil.VcsUtil;
import com.intellij.vfs.AsyncVfsEventsPostProcessorImpl;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.tempPathFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class VcsDirtyScopeTest {
  @SuppressWarnings("deprecation")
  private final TestFixture<Project> projectFixture = projectFixture(tempPathFixture(), OpenProjectTask.build(), true);

  private Project myProject;
  private MockAbstractVcs myVcs;
  private ProjectLevelVcsManagerImpl myVcsManager;

  @BeforeEach
  void before() {
    myProject = projectFixture.get();

    myVcs = new MockAbstractVcs(myProject);
    myVcsManager = (ProjectLevelVcsManagerImpl)ProjectLevelVcsManager.getInstance(myProject);
    myVcsManager.registerVcs(myVcs);
    myVcsManager.setDirectoryMapping(myProject.getBasePath(), myVcs.getName());
    myVcsManager.waitForInitialized();
  }

  @AfterEach
  void after() {
    AsyncVfsEventsPostProcessorImpl.waitEventsProcessed();
  }

  private static class Data {
    private VirtualFile baseDir;
    private VirtualFile dir1;
    private VirtualFile dir2;
  }

  @Test
  public void testVcsIterator() throws Exception {
    final Data data = createData();
    final MockAbstractVcs another = new MockAbstractVcs(myProject, "ANOTHER");
    myVcsManager.registerVcs(another);
    final List<VcsDirectoryMapping> mappings = new ArrayList<>(myVcsManager.getDirectoryMappings());
    mappings.add(new VcsDirectoryMapping(data.dir1.getPath(), another.getKeyInstanceMethod().getName()));
    myVcsManager.setDirectoryMappings(mappings);

    myVcsManager.iterateVcsRoot(PlatformTestUtil.getOrCreateProjectBaseDir(myProject), path -> {
      assertFalse(VfsUtilCore.isAncestor(data.dir1, path.getVirtualFile(), false),
                  String.format("data dir: %s - file: %s", data.dir1.getPath(), path.getVirtualFile().getPath()));
      assertEquals(myVcsManager.getVcsFor(path), myVcs);
      return true;
    });
  }

  @Test
  public void testRecursivelyDirtyDirectoriesUnderNonRecursively() throws Exception {
    final Data data = createData();

    final VcsDirtyScopeImpl scope = new VcsDirtyScopeImpl(new MockAbstractVcs(myProject));

    scope.addDirtyPathFast(data.baseDir, VcsUtil.getFilePath(data.dir1), true);
    scope.addDirtyPathFast(data.baseDir, VcsUtil.getFilePath(data.dir2), true);
    scope.addDirtyPathFast(data.baseDir, VcsUtil.getFilePath(data.baseDir), false);
    scope.pack();
    final Set<FilePath> dirtyDirs = scope.getRecursivelyDirtyDirectories();
    final Set<FilePath> dirtyFiles = scope.getDirtyFilesNoExpand();

    assertNotNull(dirtyDirs);
    assertNotNull(dirtyFiles);
    assertTrue(dirtyFiles.contains(VcsUtil.getFilePath(data.baseDir)), dirtyFiles.toString());
    assertTrue(dirtyDirs.contains(VcsUtil.getFilePath(data.dir1)), dirtyDirs.toString());
    assertTrue(dirtyDirs.contains(VcsUtil.getFilePath(data.dir2)), dirtyDirs.toString());
  }

  private Data createData() throws IOException {
    final Data data = new Data();
    data.baseDir = PlatformTestUtil.getOrCreateProjectBaseDir(myProject);
    final IOException[] exc = new IOException[1];
    final File ioFile = new File(data.baseDir.getPath());
    final File[] files = ioFile.listFiles();
    for (File file : files) {
      FileUtil.delete(file);
    }
    UIUtil.invokeAndWaitIfNeeded(new Runnable() {
      @Override
      public void run() {
        try {
          ApplicationManager.getApplication().runWriteAction(new Runnable() {
            @Override
            public void run() {
              try {
                data.dir1 = data.baseDir.createChildDirectory(this, "dir1");
                data.dir2 = data.baseDir.createChildDirectory(this, "dir2");
                //data.dir3 = data.baseDir.createChildDirectory(this, "dir3");
                //data.dir4 = data.baseDir.createChildDirectory(this, "dir4");
                //
                //data.innerDir1 = data.dir1.createChildDirectory(this, "innerDir1");
                //data.innerDir2 = data.dir2.createChildDirectory(this, "innerDir2");
                //
                //final VirtualFile[] virtualFiles = {data.dir1, data.dir2, data.dir3, data.dir4, data.innerDir1, data.innerDir2};
                //int i = 1;
                //data.files = new LinkedList<>();
                //for (VirtualFile vf : virtualFiles) {
                //  data.files.add(vf.createChildData(this, "f" + i + ".txt"));
                //  ++i;
                //}
              }
              catch (IOException e) {
                exc[0] = e;
              }
            }
          });
        }
        catch (Exception e) {
          throw new RuntimeException(e);
        }
      }
    });

    if (exc[0] != null) {
      throw exc[0];
    }
    return data;
  }
}
