// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vcs.changes.committed;

import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.vcs.FilePath;
import com.intellij.openapi.vcs.changes.ChangeListManagerGate;
import com.intellij.openapi.vcs.changes.ChangelistBuilder;
import com.intellij.openapi.vcs.changes.VcsDirtyScope;
import com.intellij.openapi.vcs.changes.ChangeProvider;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VirtualFileManager;
import com.intellij.platform.testFramework.junit5.eel.params.api.EelHolder;
import com.intellij.platform.testFramework.junit5.eel.params.api.TestApplicationWithEel;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.Processor;
import com.intellij.vcs.test.EelsForVcs;
import com.intellij.vcs.test.VcsPlatformTestContext;
import com.intellij.vcs.test.VcsPlatformTestContextKt;
import com.intellij.vcsUtil.VcsUtil;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.params.ParameterizedClass;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;

import static com.intellij.openapi.vcs.changes.ChangeListManagerExtensionsKt.getUnversionedFiles;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplicationWithEel(osesMayNotHaveRemoteEels = {OS.WINDOWS, OS.LINUX, OS.MAC})
@ParameterizedClass
@EelsForVcs
public class ExternalChangesDetectionVcsTest {
  private final TestFixture<VcsPlatformTestContext> myFixture =
    VcsPlatformTestContextKt.vcsPlatformContextFixture(VcsPlatformTestContextKt.vcsTestProjectPathFixture());
  private MockAbstractVcs myVcs;

  public ExternalChangesDetectionVcsTest(@SuppressWarnings("unused") @NotNull EelHolder eelHolder) {
  }

  @BeforeEach
  public void setUp() {
    VcsPlatformTestContext context = myFixture.get();
    myVcs = new MockAbstractVcs(context.getProject());
    myVcs.setChangeProvider(new MyMockChangeProvider());
    context.getVcsManager().registerVcs(myVcs);
    context.getVcsManager().setDirectoryMapping(context.getProjectPath(), myVcs.getName());
    context.getVcsManager().waitForInitialized();
  }

  @AfterEach
  public void tearDown() {
    if (myVcs != null) {
      myFixture.get().getVcsManager().unregisterVcs(myVcs);
      myVcs = null;
    }
  }

  @Test
  public void testDeletion() throws Exception {
    VcsPlatformTestContext context = myFixture.get();
    Path f = Files.createFile(context.getProjectNioRoot().resolve("f.txt"));
    VirtualFile vf = VirtualFileManager.getInstance().refreshAndFindFileByNioPath(f);
    assertNotNull(vf);
    context.getChangeListManager().ensureUpToDate();
    assertTrue(getUnversionedFiles(context.getChangeListManager()).contains(vf));
    Files.delete(f);
    context.getProjectRoot().refresh(false, true);
    context.getChangeListManager().ensureUpToDate();
    assertTrue(getUnversionedFiles(context.getChangeListManager()).isEmpty());
  }

  @Test
  public void testGeneration() throws Exception {
    VcsPlatformTestContext context = myFixture.get();
    for (int i = 0; i < 100; i++) {
      Files.createFile(context.getProjectNioRoot().resolve("f" + i + ".txt"));
    }
    context.getProjectRoot().refresh(false, true);
    context.getChangeListManager().ensureUpToDate();
    List<VirtualFile> unversionedFiles = getUnversionedFiles(context.getChangeListManager());
    Pattern pattern = Pattern.compile("f([0-9])+\\.txt");
    int cnt = 0;
    for (VirtualFile unversionedFile : unversionedFiles) {
      if (VfsUtilCore.isAncestor(context.getProjectRoot(), unversionedFile, true)) {
        ++cnt;
        assertTrue(pattern.matcher(unversionedFile.getName()).matches());
      }
    }
    assertEquals(100, cnt);
  }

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
        VirtualFile vf = dir.getVirtualFile();
        if (vf != null) {
          VfsUtilCore.processFilesRecursively(vf, processor);
        }
      }
    }

    @Override
    public boolean isModifiedDocumentTrackingRequired() {
      return false;
    }
  }
}
