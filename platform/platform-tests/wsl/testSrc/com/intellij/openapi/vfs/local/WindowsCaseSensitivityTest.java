// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vfs.local;

import com.intellij.execution.configurations.PathEnvironmentVariableUtil;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.util.io.FileAttributes;
import com.intellij.openapi.util.io.IoTestUtil;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VfsUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VirtualFileManager;
import com.intellij.openapi.vfs.newvfs.BulkFileListener;
import com.intellij.openapi.vfs.newvfs.events.VFileEvent;
import com.intellij.openapi.vfs.newvfs.events.VFilePropertyChangeEvent;
import com.intellij.openapi.vfs.newvfs.impl.VirtualDirectoryImpl;
import com.intellij.openapi.vfs.newvfs.impl.VirtualFileSystemEntry;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.TestDisposable;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.concurrency.Semaphore;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.util.io.SuperUserStatus;
import com.intellij.util.ui.UIUtil;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static com.intellij.openapi.util.io.IoTestUtil.assumeWindows;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.vfsDeletedTempPathFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

@TestApplication
public class WindowsCaseSensitivityTest {
  private final TestFixture<Path> myTempDir = vfsDeletedTempPathFixture();
  private VirtualFile myVirtualTempRoot;

  @BeforeAll
  public static void setUp() {
    assumeWindows();
    assumeTrue(SuperUserStatus.isSuperUser(), "'fsutil.exe' needs elevated privileges to work");
    assumeTrue(PathEnvironmentVariableUtil.findFirst("fsutil.exe") != null, "'fsutil.exe' not found in %Path%");
    assumeTrue(PathEnvironmentVariableUtil.findFirst("wsl.exe") != null, "'wsl.exe' not found in %Path% (needed for 'setCaseSensitiveInfo')");
  }

  @Test
  public void testCaseSensitiveDirectoryUnderWindowsMustBeDetected() throws Exception {
    File dir = newTempDirectory().toFile();
    VirtualFile vDir = LocalFileSystem.getInstance().refreshAndFindFileByIoFile(dir);
    assertNotNull(vDir);
    assertFalse(vDir.isCaseSensitive());
    IoTestUtil.setCaseSensitivity(dir, true);
    VirtualFile readme = createChildData(vDir, "readme.txt");
    assertTrue(readme.isCaseSensitive());
  }

  @Test
  public void testFSUtilWorks_tempTest() throws Exception {
    File dir = newTempDirectory().toFile();
    VirtualFile vDir = LocalFileSystem.getInstance().refreshAndFindFileByIoFile(dir);
    assertNotNull(vDir);
    assertFalse(vDir.isCaseSensitive());
    IoTestUtil.setCaseSensitivity(dir, true);
    VirtualFile readme = createChildData(vDir, "readme.txt");
    VirtualFile README = createChildData(vDir, "README.TXT");
    assertNotEquals(((VirtualFileSystemEntry)readme).getId(), ((VirtualFileSystemEntry)README).getId());
    assertTrue(readme.isCaseSensitive());
    assertTrue(README.isCaseSensitive());
  }

  @Test
  public void testChangeCSAndCreateNewFileMustLeadToImmediateCSFlagUpdate() throws Exception {
    File dir = newTempDirectory().toFile();
    VirtualDirectoryImpl vDir = (VirtualDirectoryImpl)LocalFileSystem.getInstance().refreshAndFindFileByIoFile(dir);
    assertNotNull(vDir);
    assertEquals(FileAttributes.CaseSensitivity.UNKNOWN, vDir.getChildrenCaseSensitivity());

    IoTestUtil.setCaseSensitivity(dir, true);

    VirtualFile readme = createChildData(vDir, "readme.txt");
    VirtualFile README = createChildData(vDir, "README.TXT");
    assertTrue(vDir.isCaseSensitive());
    assertNotEquals(readme, README, "Should be different files");
  }

  @Test
  public void vfsEventMustBeFiredOnCaseSensitivityChange(@TestDisposable Disposable testRootDisposable) throws IOException {
    File dir = newTempDirectory("xxx").toFile();
    assertTrue(dir.exists());
    VirtualDirectoryImpl vDir = (VirtualDirectoryImpl)LocalFileSystem.getInstance().refreshAndFindFileByIoFile(dir);
    Semaphore eventFound = new Semaphore(1);
    ApplicationManager.getApplication().getMessageBus().connect(testRootDisposable).subscribe(VirtualFileManager.VFS_CHANGES, new BulkFileListener(){
      @Override
      public void after(@NotNull List<? extends @NotNull VFileEvent> events) {
        VFileEvent changeEvent = ContainerUtil.find(events, event -> event instanceof VFilePropertyChangeEvent
                                                                     && ((VFilePropertyChangeEvent)event).getPropertyName().equals(VirtualFile.PROP_CHILDREN_CASE_SENSITIVITY)
                                                                     && vDir.equals(event.getFile())
                                                                     && ((VFilePropertyChangeEvent)event).getNewValue() == FileAttributes.CaseSensitivity.SENSITIVE);
        if (changeEvent != null) {
          eventFound.up();
        }
      }
    });

    IoTestUtil.setCaseSensitivity(dir, true);

    assertEquals(FileAttributes.CaseSensitivity.SENSITIVE, vDir.getChildrenCaseSensitivity());
    UIUtil.pump();
    eventFound.waitFor();
  }

  @Test
  @Disabled("Can't change case-sensitivity on non-empty folder")
  public void testChangeCaseSensitivityMidWayMustNotLeadToCollisions() throws Exception {
    File dir = newTempDirectory().toFile();
    VirtualFile vDir = LocalFileSystem.getInstance().refreshAndFindFileByIoFile(dir);
    assertNotNull(vDir);
    assertFalse(vDir.isCaseSensitive());
    VirtualFile readme = createChildData(vDir, "readme.txt");

    //TODO RC: can't change case-sensitivity on non-empty folder -- but without it the test is meaningless
    IoTestUtil.setCaseSensitivity(dir, true);

    vDir.refresh(false, true);
    VirtualFile README = createChildData(vDir, "README.TXT");  // must not fail with "already exists" exception
    assertTrue(vDir.isCaseSensitive());
    assertNotEquals(readme, README);
  }

  @Test
  @Disabled("Can't change case-sensitivity on non-empty folder")
  public void testChangeCSInDirectoryWithManyChildrenMustLeadToChildrenResort() throws Exception {
    File dir = newTempDirectory().toFile();
    assertTrue(new File(dir, "xt_esp.h").createNewFile());
    assertTrue(new File(dir, "xt_LED.h").createNewFile());
    VirtualDirectoryImpl root = (VirtualDirectoryImpl)virtualTempRoot();
    root.getCachedChildren().getFirst().getChildren();
    VirtualDirectoryImpl vDir = (VirtualDirectoryImpl)LocalFileSystem.getInstance().refreshAndFindFileByIoFile(dir);
    assertNotNull(vDir);
    assertEquals(2, vDir.getCachedChildren().size());
    assertEquals(FileAttributes.CaseSensitivity.UNKNOWN, vDir.getChildrenCaseSensitivity());

    //TODO RC: can't change case-sensitivity on non-empty folder, but without it the test is meaningless
    IoTestUtil.setCaseSensitivity(dir, true);

    createChildData(vDir, "xt_MARK.h");
    // no assertion "child wrongly placed before blah blah"
    assertTrue(vDir.isCaseSensitive());
  }

  private static VirtualFile createChildData(VirtualFile dir, String name) throws IOException {
    return WriteAction.computeAndWait(() -> dir.createChildData(null, name));
  }

  private @NotNull Path newTempDirectory(@NotNull String relativePath) {
    try {
      return Files.createDirectories(myTempDir.get().resolve(relativePath));
    }
    catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private @NotNull Path newTempDirectory() {
    try {
      return Files.createTempDirectory(myTempDir.get(), "dir");
    }
    catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private @NotNull VirtualFile virtualTempRoot() {
    if (myVirtualTempRoot == null) {
      var root = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(myTempDir.get());
      if (root == null) throw new IllegalStateException("Cannot find virtual file by " + myTempDir.get());
      VfsUtil.markDirtyAndRefresh(false, true, true, root);
      myVirtualTempRoot = root;
    }
    return myVirtualTempRoot;
  }
}
