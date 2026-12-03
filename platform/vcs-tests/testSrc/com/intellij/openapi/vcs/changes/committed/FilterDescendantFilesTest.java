// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.openapi.vcs.changes.committed;

import com.intellij.openapi.vcs.FilterDescendantVirtualFiles;
import com.intellij.openapi.vfs.StandardFileSystems;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VirtualFileSystem;
import com.intellij.testFramework.VfsTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

@TestApplication
public class FilterDescendantFilesTest {
  @TempDir
  Path tempDir;

  @BeforeEach
  void setUp() throws IOException {
    tempDir = tempDir.toRealPath();
  }

  @Test
  public void testSecondModuleSameLevelAsProject() {
    File tmpDir = createDir(tempDir.toFile(), "tmpDir");
    File child1 = createDir(tmpDir, "child1");
    File child2 = createDir(tmpDir, "child2");
    syncRefresh();

    final List<VirtualFile> list = convert(new File[]{child2, child2, child1});
    assertEquals(3, list.size());
    FilterDescendantVirtualFiles.filter(list);
    assertEquals(2, list.size());
  }

  @Test
  public void testUsual() {
    File tmp = tempDir.toFile();
    File tmpDir = createDir(tmp, "tmpDir");
    File child1 = createDir(tmpDir, "child1");
    File child2 = createDir(tmp, "child2");
    syncRefresh();

    final List<VirtualFile> list = convert(new File[]{tmpDir, child2, child1});
    assertEquals(3, list.size());
    FilterDescendantVirtualFiles.filter(list);
    assertEquals(2, list.size());
  }

  private static List<VirtualFile> convert(final File[] files) {
    final List<VirtualFile> result = new ArrayList<>();
    final VirtualFileSystem lfs = StandardFileSystems.local();
    for (File file : files) {
      VirtualFile vf = lfs.findFileByPath(file.getAbsolutePath());
      if (vf == null) {
        vf = lfs.refreshAndFindFileByPath(file.getAbsolutePath());
      }
      if (vf != null) {
        result.add(vf);
      }
    }
    return result;
  }

  private static File createDir(@NotNull File parent, @NotNull String name) {
    final File result = new File(parent, name);
    for (int i = 0; i < 100; i++) {
      if (result.mkdirs()) {
        break;
      }
    }
    return result;
  }

  private static void syncRefresh() {
    VfsTestUtil.syncRefresh();
  }
}
