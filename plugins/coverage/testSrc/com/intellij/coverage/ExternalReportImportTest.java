// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.coverage;

import com.intellij.coverage.actions.ExternalReportImportManager;
import com.intellij.ide.impl.OpenProjectTask;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.PluginPathManager;
import com.intellij.openapi.application.impl.TestOnlyThreading;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Ref;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.vfs.StandardFileSystems;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;

import static com.intellij.testFramework.junit5.fixture.FixturesKt.moduleFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.tempPathFixture;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class ExternalReportImportTest {
  @SuppressWarnings("deprecation")
  private static final TestFixture<Project> projectFixture = projectFixture(tempPathFixture(), OpenProjectTask.build(), true);
  private static final TestFixture<Module> moduleFixture = moduleFixture(projectFixture, tempPathFixture(), true);

  @Test
  public void testOpenSuiteFromFileOnEdtWithoutWriteIntentLock(@TempDir Path tempDir) throws Exception {
    File suiteFile = Files.createTempFile(tempDir, "coverage", ".ic").toFile();
    FileUtil.copy(new File(PluginPathManager.getPluginHomePath("coverage"), "testData/simple/simple$foo_in_simple.ic"), suiteFile);
    VirtualFile vFile = StandardFileSystems.local().refreshAndFindFileByPath(suiteFile.getAbsolutePath());
    assertNotNull(vFile);

    Ref<Boolean> opened = Ref.create(false);
    EdtTestUtil.runInEdtAndWait(() -> {
      TestOnlyThreading.releaseTheAcquiredWriteIntentLockThenExecuteActionAndTakeWriteIntentLockBack(() -> {
        assertFalse(ApplicationManager.getApplication().isWriteIntentLockAcquired());
        opened.set(ExternalReportImportManager.getInstance(projectFixture.get())
                     .openSuiteFromFile(vFile, ExternalReportImportManager.Source.ACTION));
      });
    });
    assertTrue(opened.get());
  }
}
