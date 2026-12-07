// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vfs;

import com.intellij.ide.impl.OpenProjectTask;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.pointers.VirtualFilePointerManager;
import com.intellij.testFramework.PerformanceUnitTest;
import com.intellij.testFramework.junit5.StressTestApplication;
import com.intellij.testFramework.junit5.TestDisposable;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.tools.ide.metrics.benchmark.Benchmark;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Objects;

import static com.intellij.testFramework.junit5.fixture.FixturesKt.moduleFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.tempPathFixture;

@PerformanceUnitTest
@StressTestApplication
public class RootsChangedPerformanceTest {
  @SuppressWarnings("deprecation")
  private final TestFixture<Project> projectFixture = projectFixture(tempPathFixture(), OpenProjectTask.build(), true);
  @SuppressWarnings("unused")
  private final TestFixture<Module> moduleFixture = moduleFixture(projectFixture);
  private final TestFixture<Path> tempDirFixture = tempPathFixture();

  @Test
  public void testRootsChangedPerformanceInPresenceOfManyVirtualFilePointers(@TestDisposable Disposable testRootDisposable) throws IOException {
    VirtualFile temp = Objects.requireNonNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(tempDirFixture.get()));
    String dirName = "xxx";
    VirtualFilePointerManager virtualFilePointerManager = VirtualFilePointerManager.getInstance();
    for (int i = 0; i < 10_000; i++) {
      virtualFilePointerManager.create(temp.getUrl() + "/" + dirName + "/" + i, testRootDisposable, null);
    }

    VirtualFile xxx = WriteAction.computeAndWait(() -> temp.createChildDirectory(temp, dirName));

    Benchmark.newBenchmark("time wasted in ProjectRootManagerComponent.before/afterValidityChanged()", ()->{
      for (int i = 0; i < 100; i++) {
        rename(xxx, "yyy");
        rename(xxx, dirName);
      }
    }).start();
  }

  private static void rename(VirtualFile file, String newName) {
    try {
      WriteCommandAction.writeCommandAction(null).run(() -> file.rename(file, newName));
    }
    catch (IOException e) {
      throw new RuntimeException(e);
    }
  }
}
