// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.psi;

import com.intellij.ide.impl.OpenProjectTask;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.impl.PsiManagerEx;
import com.intellij.psi.impl.PsiModificationTrackerImpl;
import com.intellij.testFramework.IndexingTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.TestDisposable;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;

import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.tempPathFixture;
import static org.junit.jupiter.api.Assertions.assertFalse;

@TestApplication
public class PsiModificationTrackerTreeChangesUpdatesTest {
  @SuppressWarnings("deprecation")
  private final TestFixture<Project> projectFixture = projectFixture(tempPathFixture(), OpenProjectTask.build(), true);

  private PsiModificationTrackerImpl myTracker;

  @BeforeEach
  void setUp(@TestDisposable Disposable testRootDisposable) {
    IndexingTestUtil.waitUntilIndexesAreReady(projectFixture.get());
    // since we want to test PsiModificationTrackerImpl in isolation, we create a separate instance:
    // The existing PsiModificationTrackerImpl is affected by various components.
    myTracker = new PsiModificationTrackerImpl(projectFixture.get());
    PsiManagerEx.getInstanceEx(projectFixture.get()).addTreeChangePreprocessor(myTracker, testRootDisposable);
  }

  @AfterEach
  void tearDown() {
    myTracker = null;
  }

  @Test
  public void testMoveFile() throws IOException {
    WriteAction.runAndWait(() -> {
      final VirtualFile dir1 = PlatformTestUtil.getOrCreateProjectBaseDir(projectFixture.get()).createChildDirectory(this, "dir1");
      final VirtualFile dir2 = PlatformTestUtil.getOrCreateProjectBaseDir(projectFixture.get()).createChildDirectory(this, "dir2");
      VirtualFile child = dir1.createChildData(this, "child");

      long outOfCodeBlockCount = myTracker.getModificationCount();
      child.move(this, dir2);
      assertFalse(myTracker.getModificationCount() == outOfCodeBlockCount);

      outOfCodeBlockCount = myTracker.getModificationCount();
      child.move(this, dir1);
      assertFalse(myTracker.getModificationCount() == outOfCodeBlockCount);
    });
  }

  @Test
  public void testMoveDir() throws IOException {
    WriteAction.runAndWait(() -> {
      final VirtualFile dir1 = PlatformTestUtil.getOrCreateProjectBaseDir(projectFixture.get()).createChildDirectory(this, "dir1");
      final VirtualFile dir2 = PlatformTestUtil.getOrCreateProjectBaseDir(projectFixture.get()).createChildDirectory(this, "dir2");
      VirtualFile child = dir1.createChildDirectory(this, "child");

      long outOfCodeBlockCount = myTracker.getModificationCount();
      child.move(this, dir2);
      assertFalse(myTracker.getModificationCount() == outOfCodeBlockCount);

      outOfCodeBlockCount = myTracker.getModificationCount();
      child.move(this, dir1);
      assertFalse(myTracker.getModificationCount() == outOfCodeBlockCount);
    });
  }
}
