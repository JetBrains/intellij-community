// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.openapi.vcs.changes.committed;

import com.intellij.ide.impl.OpenProjectTask;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vcs.ProjectLevelVcsManager;
import com.intellij.openapi.vcs.impl.ProjectLevelVcsManagerImpl;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VirtualFileManager;
import com.intellij.testFramework.PsiTestUtil;
import com.intellij.testFramework.VfsTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import static com.intellij.testFramework.junit5.fixture.FixturesKt.moduleFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.tempPathFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class VcsExcludedFileProcessingTest {
  @SuppressWarnings("deprecation")
  private final TestFixture<Project> projectFixture = projectFixture(tempPathFixture(), OpenProjectTask.build(), true);
  private final TestFixture<Module> moduleFixture = moduleFixture(projectFixture, "module");
  private final TestFixture<Path> rootFixture = tempPathFixture();

  private ProjectLevelVcsManagerImpl myVcsManager;
  private MockAbstractVcs myVcs;

  @BeforeEach
  void setUp() {
    Project project = projectFixture.get();
    myVcs = new MockAbstractVcs(project);
    myVcsManager = (ProjectLevelVcsManagerImpl)ProjectLevelVcsManager.getInstance(project);
    myVcsManager.registerVcs(myVcs);
    myVcsManager.waitForInitialized();
  }

  @Test
  public void testFileUnderExcludedRoot() {
    Module module = moduleFixture.get();
    VirtualFile root = Objects.requireNonNull(VirtualFileManager.getInstance().refreshAndFindFileByNioPath(rootFixture.get()));
    myVcsManager.setDirectoryMapping(root.getPath(), myVcs.getName());
    PsiTestUtil.addContentRoot(module, root);
    VirtualFile excludedDir = VfsTestUtil.createDir(root, "excluded");
    VirtualFile excludedFile = VfsTestUtil.createFile(excludedDir, "a.txt");
    PsiTestUtil.addExcludedRoot(module, excludedDir);

    assertEquals(root, myVcsManager.getVcsRootFor(excludedFile));

    List<VirtualFile> processed = new ArrayList<>();
    myVcsManager.iterateVcsRoot(root, path -> {
      processed.add(path.getVirtualFile());
      return true;
    });
    assertTrue(processed.contains(excludedFile));
  }
}
