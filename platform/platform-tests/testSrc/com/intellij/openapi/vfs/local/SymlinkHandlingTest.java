// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vfs.local;

import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.util.SystemInfo;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VFileProperty;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VirtualFileVisitor;
import com.intellij.testFramework.VfsTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static com.intellij.openapi.util.io.IoTestUtil.assumeSymLinkCreationIsSupported;
import static com.intellij.openapi.util.io.IoTestUtil.createSymLink;
import static com.intellij.openapi.util.io.IoTestUtil.createTestDir;
import static com.intellij.openapi.util.io.IoTestUtil.createTestFile;
import static com.intellij.testFramework.PlatformTestUtil.assertPathsEqual;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.vfsDeletedTempPathFixture;
import static com.intellij.testFramework.utils.io.NioPathUtilKt.createDirectory;
import static com.intellij.testFramework.utils.io.NioPathUtilKt.createFile;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class SymlinkHandlingTest {
  private final TestFixture<Path> tempDirFixture = vfsDeletedTempPathFixture();

  private Path tempDir() {
    return tempDirFixture.get();
  }

  @BeforeEach
  public void setUp() {
    assumeSymLinkCreationIsSupported();
  }

  @AfterEach
  public void tearDown() {
    VirtualFile root = refreshAndFind(tempDir().toFile());
    // purge VFS to avoid persisting these specific file names through to the next launch
    VfsTestUtil.deleteFile(root);
  }

  @Test
  public void testMissingLink() {
    File missingFile = new File(tempDir().toFile(), "missing_file");
    assertTrue(!missingFile.exists() || missingFile.delete(), missingFile.getPath());
    File missingLinkFile = createSymLink(missingFile.getPath(), tempDir().toFile() + "/missing_link", false);
    VirtualFile missingLinkVFile = refreshAndFind(missingLinkFile);
    assertNotNull(missingLinkVFile);
    assertBrokenLink(missingLinkVFile);
    assertVisitedPaths(missingLinkVFile.getPath());
  }

  @Test
  public void testSelfLink() {
    String target = new File(tempDir().toFile(), "self_link").getPath();
    File selfLinkFile = createSymLink(target, target, false);
    VirtualFile selfLinkVFile = refreshAndFind(selfLinkFile);
    assertNotNull(selfLinkVFile);
    assertBrokenLink(selfLinkVFile);
    assertVisitedPaths(selfLinkVFile.getPath());
  }

  @Test
  public void testDotLink() {
    File dotLinkFile = createSymLink(".", tempDir().toFile() + "/dot_link");
    VirtualFile dotLinkVFile = refreshAndFind(dotLinkFile);
    assertNotNull(dotLinkVFile);
    assertTrue(dotLinkVFile.is(VFileProperty.SYMLINK));
    assertTrue(dotLinkVFile.isDirectory());
    assertPathsEqual(tempDir().toFile().getPath(), dotLinkVFile.getCanonicalPath());
    assertVisitedPaths(dotLinkVFile.getPath());
  }

  @Test
  public void testCircularLink() {
    File upDir = createDirectory(tempDir(), "sub").toFile();
    File upLinkFile = createSymLink(upDir.getPath(), upDir.getPath() + "/up_link");
    VirtualFile upLinkVFile = refreshAndFind(upLinkFile);
    assertNotNull(upLinkVFile);
    assertTrue(upLinkVFile.is(VFileProperty.SYMLINK));
    assertTrue(upLinkVFile.isDirectory());
    assertPathsEqual(upDir.getPath(), upLinkVFile.getCanonicalPath());
    assertVisitedPaths(upDir.getPath(), upLinkVFile.getPath());

    File repeatedLinksFile = new File(upDir.getPath() + StringUtil.repeat(File.separator + upLinkFile.getName(), 4));
    assertTrue(repeatedLinksFile.isDirectory(), repeatedLinksFile.getPath());
    VirtualFile repeatedLinksVFile = refreshAndFind(repeatedLinksFile);
    assertNotNull(repeatedLinksVFile, repeatedLinksFile.getPath());
    assertTrue(repeatedLinksVFile.is(VFileProperty.SYMLINK));
    assertTrue(repeatedLinksVFile.isDirectory());
    assertPathsEqual(upDir.getPath(), repeatedLinksVFile.getCanonicalPath());
    assertEquals(upLinkVFile.getCanonicalFile(), repeatedLinksVFile.getCanonicalFile());
  }

  @Test
  public void testMutualRecursiveLinks() {
    File circularDir1 = createDirectory(tempDir(), "dir1").toFile();
    File circularDir2 = createDirectory(tempDir(), "dir2").toFile();
    File circularLink1 = createSymLink(circularDir2.getPath(), circularDir1 + "/link1");
    File circularLink2 = createSymLink(circularDir1.getPath(), circularDir2 + "/link2");
    VirtualFile circularLink1VFile = refreshAndFind(circularLink1);
    VirtualFile circularLink2VFile = refreshAndFind(circularLink2);
    assertNotNull(circularLink1VFile);
    assertNotNull(circularLink2VFile);
    assertVisitedPaths(circularDir1.getPath(), circularLink1.getPath(), circularLink1.getPath() + "/" + circularLink2.getName(),
                       circularDir2.getPath(), circularLink2.getPath(), circularLink2.getPath() + "/" + circularLink1.getName());
  }

  @Test
  public void testDuplicateLinks() {
    File targetDir = createDirectory(tempDir(), "target").toFile();
    File link1 = createSymLink(targetDir.getPath(), tempDir().toFile() + "/link1");
    File link2 = createSymLink(targetDir.getPath(), tempDir().toFile() + "/link2");
    assertVisitedPaths(targetDir.getPath(), link1.getPath(), link2.getPath());
  }

  @Test
  public void testSidewaysRecursiveLink() {
    File a = createDirectory(tempDir(), "a").toFile();
    File b = createTestDir(a, "b");
    File link1 = createSymLink(SystemInfo.isWindows ? a.getPath() : "../../" + a.getName(), b.getPath() + "/link1");
    File project = createDirectory(tempDir(), "project").toFile();
    File c = createTestDir(project, "c");
    File d = createTestDir(c, "d");
    File link2 = createSymLink(SystemInfo.isWindows ? a.getPath() : "../../../" + a.getName(), d.getPath() + "/link2");
    assertVisitedPaths(project,
                       c.getPath(), d.getPath(), link2.getPath(), link2.getPath() + "/" + b.getName(),
                       link2.getPath() + "/" + b.getName() + "/" + link1.getName());
  }

  @Test
  public void testVisitAllNonRecursiveLinks() {
    File target = createDirectory(tempDir(), "target").toFile();
    File child = createTestDir(target, "child");
    File link1 = createSymLink(target.getPath(), tempDir().toFile() + "/link1");
    File link2 = createSymLink(target.getPath(), tempDir().toFile() + "/link2");
    assertVisitedPaths(target.getPath(), child.getPath(),
                       link1.getPath(), link1.getPath() + "/child",
                       link2.getPath(), link2.getPath() + "/child");
  }

  @Test
  public void testTargetIsWritable() {
    File targetFile = createFile(tempDir(), "target.txt").toFile();
    File linkFile = createSymLink(targetFile.getPath(), tempDir().toFile() + "/link");
    VirtualFile linkVFile = refreshAndFind(linkFile);
    assertTrue(linkVFile != null && !linkVFile.isDirectory() &&
               linkVFile.is(VFileProperty.SYMLINK), "link=" + linkFile + ", vLink=" + linkVFile);

    setWritableAndCheck(targetFile, true);
    refresh(tempDir().toFile());
    assertTrue(linkVFile.isWritable(), linkVFile.getPath());
    setWritableAndCheck(targetFile, false);
    refresh(tempDir().toFile());
    assertFalse(linkVFile.isWritable(), linkVFile.getPath());

    File targetDir = createDirectory(tempDir(), "target").toFile();
    File linkDir = createSymLink(targetDir.getPath(), tempDir().toFile() + "/linkDir");
    VirtualFile linkVDir = refreshAndFind(linkDir);
    assertTrue(linkVDir != null && linkVDir.isDirectory() && linkVDir.is(VFileProperty.SYMLINK), "link=" + linkDir + ", vLink=" + linkVDir);

    if (!SystemInfo.isWindows) {
      setWritableAndCheck(targetDir, true);
      refresh(tempDir().toFile());
      assertTrue(linkVDir.isWritable(), linkVDir.getPath());
      setWritableAndCheck(targetDir, false);
      refresh(tempDir().toFile());
      assertTrue(linkVDir.isWritable(), linkVDir.getPath());
    }
    else {
      assertEquals(targetDir.canWrite(), linkVDir.isWritable(), linkVDir.getPath());
    }
  }

  private static void setWritableAndCheck(File file, boolean writable) {
    assertTrue(file.setWritable(writable, false), file.getPath());
    assertEquals(writable, file.canWrite(), file.getPath());
  }

  @Test
  public void testLinkDeleteIsSafe() throws Exception {
    File targetFile = createFile(tempDir(), "target").toFile();
    File linkFile = createSymLink(targetFile.getPath(), tempDir().toFile() + "/link");
    VirtualFile linkVFile = refreshAndFind(linkFile);
    assertTrue(linkVFile != null && !linkVFile.isDirectory() && linkVFile.is(VFileProperty.SYMLINK),
               "link=" + linkFile + ", vLink=" + linkVFile);

    WriteAction.runAndWait(() -> linkVFile.delete(this));
    assertFalse(linkVFile.isValid(), linkVFile.toString());
    assertFalse(linkFile.exists());
    assertTrue(targetFile.exists());

    File targetDir = createDirectory(tempDir(), "targetDir").toFile();
    File childFile = new File(targetDir, "child.txt");
    assertTrue(childFile.exists() || childFile.createNewFile(), childFile.getPath());
    File linkDir = createSymLink(targetDir.getPath(), tempDir().toFile() + "/linkDir");
    VirtualFile linkVDir = refreshAndFind(linkDir);
    assertTrue(linkVDir != null && linkVDir.isDirectory() && linkVDir.is(VFileProperty.SYMLINK) && linkVDir.getChildren().length == 1,
               "link=" + linkDir + ", vLink=" + linkVDir);

    WriteAction.runAndWait(() -> linkVDir.delete(this));
    assertFalse(linkVDir.isValid(), linkVDir.toString());
    assertFalse(linkDir.exists());
    assertTrue(targetDir.exists());
    assertTrue(childFile.exists());
  }

  @Test
  public void testTransGenderRefresh() throws Exception {
    File targetFile = createFile(tempDir(), "target").toFile();
    File targetDir = createDirectory(tempDir(), "targetDir").toFile();

    // file link
    File link = createSymLink(targetFile.getPath(), tempDir().toFile() + "/link");
    VirtualFile vFile1 = refreshAndFind(link);
    assertTrue(vFile1 != null && !vFile1.isDirectory() && vFile1.is(VFileProperty.SYMLINK),
               "link=" + link + ", vLink=" + vFile1);

    // file link => dir
    assertTrue(link.delete() && link.mkdir() && link.isDirectory(), link.getPath());
    VirtualFile vFile2 = refreshAndFind(link);
    assertTrue(!vFile1.isValid() && vFile2 != null && vFile2.isDirectory() && !vFile2.is(VFileProperty.SYMLINK),
               "link=" + link + ", vLink=" + vFile2);

    // dir => dir link
    assertTrue(link.delete(), link.getPath());
    link = createSymLink(targetDir.getPath(), tempDir().toFile() + "/link");
    refresh(tempDir().toFile());
    vFile1 = refreshAndFind(link);
    assertTrue(!vFile2.isValid() && vFile1 != null && vFile1.isDirectory() && vFile1.is(VFileProperty.SYMLINK),
               "link=" + link + ", vLink=" + vFile1);

    // dir link => file
    assertTrue(link.delete() && link.createNewFile() && link.isFile(), link.getPath());
    refresh(tempDir().toFile());
    vFile2 = refreshAndFind(link);
    assertTrue(!vFile1.isValid() && vFile2 != null && !vFile2.isDirectory() && !vFile2.is(VFileProperty.SYMLINK),
               "link=" + link + ", vLink=" + vFile1);

    // file => file link
    assertTrue(link.delete(), link.getPath());
    link = createSymLink(targetFile.getPath(), tempDir().toFile() + "/link");
    refresh(tempDir().toFile());
    vFile1 = refreshAndFind(link);
    assertTrue(!vFile2.isValid() && vFile1 != null && !vFile1.isDirectory() && vFile1.is(VFileProperty.SYMLINK),
               "link=" + link + ", vLink=" + vFile1);
  }

  @Test
  public void testDirLinkSwitch() throws Exception {
    Path target1Child = Files.write(createFile(tempDir(), "target1/child1.txt"), "text".getBytes(StandardCharsets.UTF_8)).toFile().toPath();
    Path target2Child = Files.write(createFile(tempDir(), "target2/child1.txt"), "longer text".getBytes(StandardCharsets.UTF_8)).toFile().toPath();
    createFile(tempDir(), "target2/child2.txt").toFile();
    Path target1 = target1Child.getParent(), target2 = target2Child.getParent();
    Path link = tempDir().toFile().toPath().resolve("link");
    Files.createSymbolicLink(link, target1);
    VirtualFile vLink = refreshAndFind(link.toFile());
    assertTrue(vLink != null && vLink.isDirectory() && vLink.is(VFileProperty.SYMLINK), "link=" + link + ", vLink=" + vLink);
    vLink.setCharset(StandardCharsets.UTF_8);
    assertEquals(1, vLink.getChildren().length);
    assertPathsEqual(target1.toString(), vLink.getCanonicalPath());
    assertEquals(Files.readString(target1Child), VfsUtilCore.loadText(vLink.findChild("child1.txt")));

    Files.delete(link);
    Files.createSymbolicLink(link, target2);
    refresh(tempDir().toFile());
    assertTrue(vLink.isValid(), "vLink=" + vLink);
    assertEquals(2, vLink.getChildren().length);
    assertEquals(Files.readString(target2Child), VfsUtilCore.loadText(vLink.findChild("child1.txt")));
    assertPathsEqual(target2.toString(), vLink.getCanonicalPath());
  }

  @Test
  public void testFileLinkSwitch() throws Exception {
    Path target1 = Files.write(createFile(tempDir(), "target1.txt"), "text".getBytes(StandardCharsets.UTF_8)).toFile().toPath();
    Path target2 = Files.write(createFile(tempDir(), "target2.txt"), "longer text".getBytes(StandardCharsets.UTF_8)).toFile().toPath();
    Path link = tempDir().toFile().toPath().resolve("link");
    Files.createSymbolicLink(link, target1);
    VirtualFile vLink = refreshAndFind(link.toFile());
    assertTrue(vLink != null && !vLink.isDirectory() && vLink.is(VFileProperty.SYMLINK), "link=" + link + ", vLink=" + vLink);
    vLink.setCharset(StandardCharsets.UTF_8);
    assertEquals(Files.readString(target1), VfsUtilCore.loadText(vLink));
    assertPathsEqual(target1.toString(), vLink.getCanonicalPath());

    Files.delete(link);
    Files.createSymbolicLink(link, target2);
    refresh(tempDir().toFile());
    assertTrue(vLink.isValid(), "vLink=" + vLink);
    assertEquals(Files.readString(target2), VfsUtilCore.loadText(vLink));
    assertPathsEqual(target2.toString(), vLink.getCanonicalPath());
  }

  @Test
  public void testTraversePathBehindLink() {
    File topDir = createDirectory(tempDir(), "top").toFile();
    File subDir1 = createTestDir(topDir, "sub1");
    File link = createSymLink(subDir1.getPath(), tempDir().toFile() + "/link");
    VirtualFile vLink = refreshAndFind(link);
    assertNotNull(vLink, link.getPath());

    File subDir2 = createTestDir(topDir, "sub2");
    File subChild = createTestFile(subDir2, "subChild.txt");
    VirtualFile vSubChild = refreshAndFind(subChild);
    assertNotNull(vSubChild, subChild.getPath());

    String relPath = "../" + subDir2.getName() + "/" + subChild.getName();
    VirtualFile vSubChildRel = vLink.findFileByRelativePath(relPath);
    assertEquals(vSubChild, vSubChildRel);
    vSubChildRel = LocalFileSystem.getInstance().findFileByPath(vLink.getPath() + "/" + relPath);
    assertEquals(vSubChild, vSubChildRel);
  }

  @Test
  public void testCircularSymlinksMustBeDetected() {
    File top = createDirectory(tempDir(), "top").toFile();
    File sub1 = createTestDir(top, "sub1");
    File link = createSymLink(top.getPath(), sub1.getPath() + "/link");
    VirtualFile vLink = refreshAndFind(link);
    assertNotNull(vLink, link.getPath());

    String path = sub1.getPath() + StringUtil.repeat("/" + link.getName() + "/" + sub1.getName(), 10);
    VirtualFile f = LocalFileSystem.getInstance().findFileByPath(path);
    assertNotNull(f);
    while (!VfsUtilCore.pathEqualsTo(f, sub1.getPath())) {
      if (f.getName().equals(link.getName())) {
        assertTrue(f.is(VFileProperty.SYMLINK),f.getPath());
        assertTrue(f.isRecursiveOrCircularSymlink(), f.getPath());
      }
      else {
        assertEquals(sub1.getName(), f.getName(), f.getPath());
        assertFalse(f.is(VFileProperty.SYMLINK),f.getPath());
        assertFalse(f.isRecursiveOrCircularSymlink());
      }
      f = f.getParent();
    }
  }

  @Test
  public void testCircularSymlinksMustBeDetectedEvenForAsideLinks() {
    File top = createDirectory(tempDir(), "top").toFile();
    File sub1 = createTestDir(top, "s1");
    File ss1 = createTestDir(sub1, "ss1");
    File link1 = createSymLink(sub1.getPath(), ss1.getPath() + "/l1");
    File sub2 = createTestDir(top, "s2");
    File ss2 = createTestDir(sub2, "ss2");
    File link2 = createSymLink(sub1.getPath(), ss2.getPath() + "/l2");

    VirtualFile vl1 = refreshAndFind(link1);
    assertNotNull(vl1, link1.getPath());
    VirtualFile vl2 = refreshAndFind(link2);
    assertNotNull(vl2, link2.getPath());

    String path = link2.getPath() +"/"+ss1.getName()+"/"+link1.getName()+ "/" + ss1.getName()+"/"+link1.getName();
    VirtualFile f = LocalFileSystem.getInstance().findFileByPath(path);
    assertNotNull(f);

    assertEquals(link1.getName(), f.getName());
    assertTrue(f.is(VFileProperty.SYMLINK), f.getPath());
    assertTrue(f.isRecursiveOrCircularSymlink(), f.getPath());
    f = f.getParent();
    assertEquals(ss1.getName(), f.getName());
    assertFalse(f.is(VFileProperty.SYMLINK), f.getPath());
    assertFalse(f.isRecursiveOrCircularSymlink(), f.getPath());
    f = f.getParent();
    assertEquals(link1.getName(), f.getName());
    assertTrue(f.is(VFileProperty.SYMLINK), f.getPath());
    assertTrue(f.isRecursiveOrCircularSymlink(), f.getPath());
  }

  //<editor-fold desc="Helpers.">
  private @Nullable static VirtualFile refreshAndFind(File ioFile) {
    return LocalFileSystem.getInstance().refreshAndFindFileByIoFile(ioFile);
  }

  private static void refresh(File root) {
    VirtualFile tempDir = LocalFileSystem.getInstance().refreshAndFindFileByIoFile(root);
    assertNotNull(tempDir, root.getPath());

    tempDir.getChildren();
    tempDir.refresh(false, true);
    VfsUtilCore.visitChildrenRecursively(tempDir, new VirtualFileVisitor<Void>() { });
  }

  private static void assertBrokenLink(@NotNull VirtualFile link) {
    assertTrue(link.is(VFileProperty.SYMLINK));
    assertEquals(0, link.getLength());
    assertNull(link.getCanonicalPath(), link.getCanonicalPath());
  }

  private void assertVisitedPaths(String... expected) {
    assertVisitedPaths(tempDir().toFile(), expected);
  }

  private static void assertVisitedPaths(File from, String... expected) {
    VirtualFile vDir = refreshAndFind(from);
    assertNotNull(vDir);

    Set<String> expectedSet = Stream.concat(Stream.of(expected).map(FileUtil::toSystemIndependentName), Stream.of(vDir.getPath()))
      .collect(Collectors.toSet());

    Set<String> actualSet = new HashSet<>();
    VfsUtilCore.visitChildrenRecursively(vDir, new VirtualFileVisitor<Void>() {
      @Override
      public boolean visitFile(@NotNull VirtualFile file) {
        if (!actualSet.add(file.getPath())) {
          throw new AssertionError(file + " already visited");
        }
        return true;
      }
    });

    List<String> exp = new ArrayList<>(expectedSet);
    Collections.sort(exp);
    List<String> act = new ArrayList<>(actualSet);
    Collections.sort(act);

    assertEquals(StringUtil.join(exp, "\n"), StringUtil.join(act, "\n"));
  }
  //</editor-fold>
}
