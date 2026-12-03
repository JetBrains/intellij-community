// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.history.integration;

import com.intellij.history.core.Paths;
import com.intellij.history.core.changes.ChangeSet;
import com.intellij.openapi.command.CommandProcessor;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.vfs.StandardFileSystems;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VirtualFileEvent;
import com.intellij.openapi.vfs.VirtualFileListener;
import com.intellij.openapi.vfs.VirtualFileManager;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

import static com.intellij.history.integration.IntegrationFixture.FILTERED_DIR_NAME;
import static com.intellij.history.integration.IntegrationFixture.addFileListenerDuring;
import static com.intellij.history.integration.IntegrationFixture.createChildDirectory;
import static com.intellij.history.integration.IntegrationFixture.delete;
import static com.intellij.history.integration.IntegrationFixture.setContentExternally;
import static com.intellij.history.integration.IntegrationFixtureKt.integrationFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class ExternalChangesAndRefreshingTest {
  private final TestFixture<IntegrationFixture> integrationFixture = integrationFixture();

  @TempDir
  Path tempDir;

  @Test
  public void testRefreshingSynchronously() throws IOException {
    doTestRefreshing(false);
  }

  @Test
  public void testRefreshingAsynchronously() throws IOException {
    doTestRefreshing(true);
  }

  private void doTestRefreshing(boolean async) throws IOException {
    IntegrationFixture fixture = integrationFixture.get();
    int before = fixture.getChangesFor(fixture.getRoot()).size();

    fixture.createFileExternally("f1.txt");
    fixture.createFileExternally("f2.txt");

    assertEquals(before, fixture.getChangesFor(fixture.getRoot()).size());

    refreshVFS(async);

    assertEquals(before + 1, fixture.getChangesFor(fixture.getRoot()).size());
  }

  @Test
  public void testChangeSetName() throws IOException {
    IntegrationFixture fixture = integrationFixture.get();
    fixture.createFileExternally("f.txt");
    refreshVFS();
    ChangeSet change = fixture.getChangesFor(fixture.getRoot()).get(0);
    assertEquals("External change", change.getName());
  }

  @Test
  public void testRefreshDuringCommand() {
    IntegrationFixture fixture = integrationFixture.get();
    // shouldn't throw
    EdtTestUtil.runInEdtAndWait(
      () -> CommandProcessor.getInstance().executeCommand(fixture.getProject(), ExternalChangesAndRefreshingTest::refreshVFS, "", null));
  }

  @Test
  public void testCommandDuringRefresh() throws IOException {
    IntegrationFixture fixture = integrationFixture.get();
    fixture.createFileExternally("f.txt");

    VirtualFileListener l = new VirtualFileListener() {
      @Override
      public void fileCreated(@NotNull VirtualFileEvent e) {
        executeSomeCommand();
      }
    };

    // shouldn't throw
    addFileListenerDuring(l, ExternalChangesAndRefreshingTest::refreshVFS);
  }

  private void executeSomeCommand() {
    IntegrationFixture fixture = integrationFixture.get();
    CommandProcessor.getInstance().executeCommand(fixture.getProject(), () -> {
    }, "", null);
  }

  @Test
  public void testFileCreationDuringRefresh() throws Exception {
    IntegrationFixture fixture = integrationFixture.get();
    String path = fixture.createFileExternally("f.txt");
    setContentExternally(path, "content");

    String[] content = new String[1];
    VirtualFileListener l = new VirtualFileListener() {
      @Override
      public void fileCreated(@NotNull VirtualFileEvent e) {
        try {
          if (!e.getFile().getPath().equals(path)) {
            return;
          }
          content[0] = new String(e.getFile().contentsToByteArray(), StandardCharsets.UTF_8);
        }
        catch (IOException ex) {
          throw new RuntimeException(ex);
        }
      }
    };

    addFileListenerDuring(l, ExternalChangesAndRefreshingTest::refreshVFS);
    assertEquals("content", content[0]);
  }

  @Test
  public void testDeletionOfFilteredDirectoryExternallyDoesNotThrowExceptionDuringRefresh() {
    IntegrationFixture fixture = integrationFixture.get();
    int before = fixture.getChangesFor(fixture.getRoot()).size();

    createChildDirectory(fixture.getRoot(), FILTERED_DIR_NAME);
    String path = Paths.appended(fixture.getRoot().getPath(), FILTERED_DIR_NAME);

    FileUtil.delete(new File(path));
    assertEquals(before, fixture.getChangesFor(fixture.getRoot()).size());

    refreshVFS();

    assertEquals(before, fixture.getChangesFor(fixture.getRoot()).size());
  }

  @Test
  public void testCreationOfExcludedDirWithFilesDuringRefreshShouldNotThrowException() throws Exception {
    IntegrationFixture fixture = integrationFixture.get();
    // there was a problem with the DirectoryIndex - the files that were created during the refresh
    // were not correctly excluded, thereby causing the LocalHistory to fail during addition of
    // files under the excluded dir.

    File targetDir = createTargetDir();
    FileUtil.copyDir(targetDir, new File(fixture.getRoot().getPath(), "target"));
    EdtTestUtil.runInEdtAndWait(() -> VirtualFileManager.getInstance().syncRefresh());

    String classesPath = fixture.getRoot().getPath() + "/target/classes";
    fixture.addExcludedDir(classesPath);
    final VirtualFile classesDir = StandardFileSystems.local().findFileByPath(classesPath);
    assertNotNull(classesDir);
    delete(classesDir.getParent());

    FileUtil.copyDir(targetDir, new File(fixture.getRoot().getPath(), "target"));
    EdtTestUtil.runInEdtAndWait(() -> VirtualFileManager.getInstance().syncRefresh()); // shouldn't throw
  }

  private File createTargetDir() throws IOException {
    File result = Files.createTempDirectory(tempDir, "").toFile();
    File classes = new File(result, "classes");
    assertTrue(classes.mkdir());
    assertTrue(new File(classes, "bak.txt").createNewFile());
    return result;
  }

  private static void refreshVFS() {
    refreshVFS(false);
  }

  private static void refreshVFS(boolean async) {
    try {
      final Semaphore s = new Semaphore(1);
      s.acquire();

      VirtualFileManager fm = VirtualFileManager.getInstance();
      if (async) {
        fm.asyncRefresh(s::release);
      }
      else {
        try {
          EdtTestUtil.runInEdtAndWait(() -> fm.syncRefresh());
        }
        finally {
          s.release();
        }
      }

      assertTrue(s.tryAcquire(1, TimeUnit.MINUTES));
    }
    catch (InterruptedException e) {
      throw new RuntimeException(e);
    }
  }
}
