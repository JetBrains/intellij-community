// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.openapi.vfs;

import com.intellij.JavaTestUtil;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.SystemInfo;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.util.io.IoTestUtil;
import com.intellij.openapi.vfs.StandardFileSystems;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VirtualFileManager;
import com.intellij.openapi.vfs.impl.jrt.JrtFileSystemImpl;
import com.intellij.openapi.vfs.jrt.JrtFileSystem;
import com.intellij.openapi.vfs.newvfs.events.VFileEvent;
import com.intellij.openapi.vfs.newvfs.impl.VfsRootAccess;
import com.intellij.openapi.vfs.pointers.VirtualFilePointer;
import com.intellij.openapi.vfs.pointers.VirtualFilePointerManager;
import com.intellij.testFramework.VfsTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.UriUtil;
import com.intellij.util.containers.ContainerUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.List;

import static com.intellij.testFramework.junit5.fixture.FixturesKt.tempPathFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class JrtFileSystemTest {
  private final TestFixture<Path> tempDir = tempPathFixture();

  private final Disposable myDisposable = Disposer.newDisposable();
  private Path myTestData;
  private Path myJrtPath;
  private VirtualFile myRoot; // in jrt:// FS

  @BeforeEach
  public void setUp() throws IOException {
    myTestData = Paths.get(JavaTestUtil.getJavaTestDataPath(), "jrt");
    myJrtPath = Files.createDirectory(tempDir.get().resolve("jrt"));

    setupJrtFileSystem();
    myRoot = findRoot(myJrtPath.toString());
    assertNotNull(myRoot);
    assertTrue(JrtFileSystem.isRoot(myRoot));
  }

  @AfterEach
  public void tearDown() {
    Disposer.dispose(myDisposable);
    releaseJrtFileSystem();
    myRoot = null;
  }

  private void setupJrtFileSystem() throws IOException {
    Files.createDirectories(myJrtPath);
    Files.writeString(myJrtPath.resolve("release"), "JAVA_VERSION=9\n");
    Path lib = Files.createDirectory(myJrtPath.resolve("lib"));
    Files.copy(myTestData.resolve("jrt-fs.jar"), lib.resolve("jrt-fs.jar"));
    Files.copy(myTestData.resolve("image1"), lib.resolve("modules"));
    StandardFileSystems.local().refreshAndFindFileByPath(myJrtPath.toString());
  }

  @SuppressWarnings("CallToSystemGC")
  private void releaseJrtFileSystem() {
    ((JrtFileSystemImpl)myRoot.getFileSystem()).release(FileUtil.toSystemIndependentName(myJrtPath.toString()));
    System.gc();
  }

  @Test
  public void nonRoot() {
    VirtualFile root = findRoot(JavaTestUtil.getJavaTestDataPath());
    assertNull(root);
  }

  @Test
  public void basicOps() throws IOException {
    assertThat(childNames(myRoot)).containsExactlyInAnyOrder("java.base", "test.a");

    VirtualFile moduleRoot = myRoot.findChild("test.a");
    assertThat(moduleRoot).isNotNull();
    assertThat(JrtFileSystem.isModuleRoot(moduleRoot)).isTrue();
    assertThat(childNames(moduleRoot)).containsExactlyInAnyOrder("pkg_a", "module-info.class");

    VirtualFile classFile = moduleRoot.findFileByRelativePath("pkg_a/A.class");
    assertThat(classFile).isNotNull();

    byte[] bytes = classFile.contentsToByteArray();
    assertThat(bytes.length).isGreaterThan(10);
    assertThat(ByteBuffer.wrap(bytes).getInt()).isEqualTo(0xCAFEBABE);
  }

  @Test
  public void refresh() throws IOException {
    assertThat(childNames(myRoot)).containsExactlyInAnyOrder("java.base", "test.a");
    VirtualFile local = StandardFileSystems.local().refreshAndFindFileByPath(myJrtPath.toString());
    assertThat(local).isNotNull();

    Path modules = myJrtPath.resolve("lib/modules");
    Files.move(modules, myJrtPath.resolve("lib/modules.bak"), StandardCopyOption.ATOMIC_MOVE);
    Files.copy(myTestData.resolve("image2"), modules);
    Files.writeString(myJrtPath.resolve("release"), "JAVA_VERSION=9.0.1\n");
    List<VFileEvent> events = VfsTestUtil.getEvents(() -> local.refresh(false, true));
    assertThat(childNames(myRoot)).describedAs("events=" + events).containsExactlyInAnyOrder("java.base", "test.a", "test.b");

    if (SystemInfo.isUnix) {
      FileUtil.delete(myJrtPath);
      events = VfsTestUtil.getEvents(() -> local.refresh(false, true));
      assertThat(myRoot.isValid()).describedAs("events=" + events).isFalse();
    }
  }

  @Test
  public void filePointers() throws IOException {
    VirtualFile local = StandardFileSystems.local().refreshAndFindFileByPath(myJrtPath.toString());
    assertThat(local).isNotNull();
    VirtualFilePointerManager manager = VirtualFilePointerManager.getInstance();
    VirtualFilePointer[] pointers = {manager.create(local, myDisposable, null), manager.create(myRoot, myDisposable, null)};
    assertPointers(pointers, true);

    if (SystemInfo.isUnix) {
      VirtualFile testRoot = local.getParent();

      FileUtil.delete(myJrtPath);
      testRoot.refresh(false, true);
      assertPointers(pointers, false);

      setupJrtFileSystem();
      testRoot.refresh(false, true);
      assertPointers(pointers, true);
    }
  }

  private static VirtualFile findRoot(String path) {
    String url = VirtualFileManager.constructUrl(JrtFileSystem.PROTOCOL, path + JrtFileSystem.SEPARATOR);
    return VirtualFileManager.getInstance().findFileByUrl(url);
  }

  private static List<String> childNames(VirtualFile dir) {
    return ContainerUtil.map(dir.getChildren(), VirtualFile::getName);
  }

  private static void assertPointers(VirtualFilePointer[] pointers, boolean valid) {
    assertThat(pointers).allMatch(p -> p.isValid() == valid);
    assertThat(pointers).allMatch(p -> p.getFile() == null || p.getFile().isValid());
  }

  @Test
  public void testJDKInstalledIntoDiskRootUnderWindowsDoesntCauseHorribleThings() {
    IoTestUtil.assumeWindows();

    IoTestUtil.performTestOnWindowsSubst(myJrtPath.toString(), substRoot -> {
      VfsRootAccess.allowRootAccess(myDisposable, substRoot.getPath());

      String substitutedUrl = "jrt://" + UriUtil.trimTrailingSlashes(FileUtil.toSystemIndependentName(substRoot.getPath())) + "/!/java.base";
      VirtualFilePointer pointer = VirtualFilePointerManager.getInstance().create(substitutedUrl, myDisposable, null);
      assertTrue(pointer.isValid());
      VirtualFile file = pointer.getFile();
      assertNotNull(file);
      assertTrue(file.getFileSystem() instanceof JrtFileSystem);
    });
  }
}
