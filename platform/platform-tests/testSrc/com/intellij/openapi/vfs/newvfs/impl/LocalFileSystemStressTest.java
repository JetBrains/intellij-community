// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vfs.newvfs.impl;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VirtualFileManager;
import com.intellij.openapi.vfs.ex.temp.TempFileSystem;
import com.intellij.openapi.vfs.newvfs.persistent.PersistentFS;
import com.intellij.openapi.vfs.newvfs.persistent.PersistentFSImpl;
import com.intellij.testFramework.PerformanceUnitTest;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.junit5.StressTestApplication;
import com.intellij.tools.ide.metrics.benchmark.Benchmark;
import com.intellij.util.ui.UIUtil;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

import java.io.IOException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

@StressTestApplication
public class LocalFileSystemStressTest {
  @PerformanceUnitTest
  @Test
  public void getPathForVeryDeepFileMustNotFailWithStackOverflowError_Performance(TestInfo testInfo) throws IOException {
    String testMethodName = testInfo.getTestMethod().orElseThrow().getName();
    VirtualFile tmpRoot = VirtualFileManager.getInstance().findFileByUrl("temp:///");
    assertNotNull(tmpRoot);
    assertThat(tmpRoot.getFileSystem()).isInstanceOf(TempFileSystem.class);
    VirtualFile testDir = WriteAction.computeAndWait(() -> tmpRoot.createChildDirectory(this, PlatformTestUtil.getTestName(testMethodName, true)));
    int N_LEVELS = 1_000_000;
    Benchmark.newBenchmark(PlatformTestUtil.getTestName(testMethodName, false), () -> {
      UIUtil.pump();
      StringBuilder expectedPath = new StringBuilder(N_LEVELS*4+100);
      expectedPath.append(testDir.getPath());
      VfsData[] vfsDataHolder = new VfsData[1];
      VirtualFile nested = WriteAction.computeAndWait(() -> {
        VirtualFile v = testDir;
        VfsData vfsData = new VfsData(ApplicationManager.getApplication(), (PersistentFSImpl)PersistentFS.getInstance());
        vfsDataHolder[0] = vfsData;
        VfsData.Segment segment = new VfsData.Segment(0, vfsData);
        VfsData.DirectoryData directoryData = new VfsData.DirectoryData();
        for (int i = 1; i < N_LEVELS; i++) {
          // create VirtualDirectory manually instead of calling "createChildDirectory" to avoid filling persistence with garbage, which is slow and harmful for other tests
          v = new VirtualDirectoryImpl(i, segment, directoryData, (VirtualDirectoryImpl)v, TempFileSystem.getInstance()){
            @Override
            public @NotNull String getName() {
              return "dir";
            }
          };
          expectedPath.append("/").append(v.getName());
        }
        return v;
      });

      try {
        assertEquals(expectedPath.toString(), nested.getPath());
      }
      finally {
        VfsData vfsData = vfsDataHolder[0];
        if (vfsData != null) {
          vfsData.close();
        }
        WriteAction.runAndWait(() -> testDir.delete(this));
      }
    }).attempts(1).start();
  }
}
