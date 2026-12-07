// Copyright 2000-2018 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.openapi.roots;

import com.intellij.ide.impl.OpenProjectTask;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.io.IoTestUtil;
import com.intellij.openapi.vfs.VfsUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.IndexingTestUtil;
import com.intellij.testFramework.PsiTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static com.intellij.testFramework.junit5.fixture.FixturesKt.moduleFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.tempPathFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class ProjectRootUtilSymlinkedFilesTest {
  @SuppressWarnings("deprecation")
  private final TestFixture<Project> projectFixture = projectFixture(tempPathFixture(), OpenProjectTask.build(), true);
  private final TestFixture<Module> moduleFixture = moduleFixture(projectFixture);

  @TempDir
  Path tempDir;

  private File myNonContentDir;
  private File myNonContentFile;
  private VirtualFile myNonContentVFile;
  
  private File myContentDir;
  private VirtualFile myContentVDir;
  private File myLibraryDir;

  @BeforeEach
  void setUp() throws IOException {
    IoTestUtil.assumeSymLinkCreationIsSupported();
    tempDir = tempDir.toRealPath();
    myNonContentDir = createTempDirectory("nonContent");
    myNonContentFile = new File(myNonContentDir, "foo.txt");
    assertTrue(myNonContentFile.createNewFile());

    myNonContentVFile = VfsUtil.findFileByIoFile(myNonContentFile, true);
    assertNotNull(myNonContentVFile);

    myContentDir = createTempDirectory("content");
    myContentVDir = VfsUtil.findFileByIoFile(myContentDir, true);
    assertNotNull(myContentVDir);
    PsiTestUtil.addContentRoot(moduleFixture.get(), myContentVDir);

    myLibraryDir = createTempDirectory("library");
    VirtualFile libraryVDir = VfsUtil.findFileByIoFile(myLibraryDir, true);
    assertNotNull(libraryVDir);
    PsiTestUtil.addLibrary(moduleFixture.get(), libraryVDir.getPath());
  }

  private File createTempDirectory(String prefix) throws IOException {
    return Files.createTempDirectory(tempDir, prefix).toFile();
  }

  private VirtualFile findSymlinkedFileInContent(VirtualFile forFile) {
    Project project = projectFixture.get();
    IndexingTestUtil.waitUntilIndexesAreReady(project);
    return ReadAction.computeBlocking(() -> ProjectRootUtil.findSymlinkedFileInContent(project, forFile));
  }

  @Test
  public void testNoFilesInContent() {
    assertEquals(myNonContentVFile, findSymlinkedFileInContent(myNonContentVFile));
  }

  @Test
  public void testLinkedDirInContent() {
    doTestLinkedDirInProjectRoots(true);
  }

  @Test
  public void testLinkedDirInLibrary() {
    doTestLinkedDirInProjectRoots(false);
  }

  private void doTestLinkedDirInProjectRoots(boolean content) {
    String linkedPath = (content ? myContentDir : myLibraryDir).getPath() + "/linked";
    IoTestUtil.createSymLink(myNonContentDir.getPath(), linkedPath, true);
    
    VirtualFile linkedVFile = VfsUtil.findFileByIoFile(new File(linkedPath, myNonContentFile.getName()), true);
    
    assertEquals(linkedVFile, findSymlinkedFileInContent(myNonContentVFile));
  }

  // not supported
  public void _testLinkedFileInSources() {
    String linkedPath = myContentDir.getPath() + "/linked.txt";
    IoTestUtil.createSymLink(myNonContentVFile.getPath(), linkedPath, true);
    
    VirtualFile linkedVFile = VfsUtil.findFileByIoFile(new File(linkedPath), true);
    assertEquals(linkedVFile, findSymlinkedFileInContent(myNonContentVFile));
  }
  
  @Test
  public void testFileWithTheSameNotButNotLinked() throws IOException {
    WriteAction.computeAndWait(() -> myContentVDir.createChildData(this, myNonContentFile.getName()));

    assertEquals(myNonContentVFile, findSymlinkedFileInContent(myNonContentVFile));
  }

  @Test
  public void testWhenSeveralLinkedAlwaysReturnTheSameFile() {
    String linkedPath1 = myContentDir.getPath() + "/linked1";
    IoTestUtil.createSymLink(myNonContentDir.getPath(), linkedPath1, true);
    VirtualFile linkedVFile1 = VfsUtil.findFileByIoFile(new File(linkedPath1, myNonContentFile.getName()), true);
    assertNotNull(linkedVFile1);

    String linkedPath2 = myContentDir.getPath() + "/linked2";
    IoTestUtil.createSymLink(myNonContentDir.getPath(), linkedPath2, true);
    VirtualFile linkedVFile2 = VfsUtil.findFileByIoFile(new File(linkedPath2, myNonContentFile.getName()), true);
    assertNotNull(linkedVFile2);

    VirtualFile found = findSymlinkedFileInContent(myNonContentVFile);
    assertTrue(found.equals(linkedVFile1) || found.equals(linkedVFile2));
    for(int i = 0; i  < 10; i++) {
      assertEquals(found, findSymlinkedFileInContent(myNonContentVFile), "try: " + i);
    }
  }

  @Test
  public void testLinkedAndCanonicalUnderContent() {
    doTestLinkedAndCanonicalUnderRoot(true);
  }
  
  @Test
  public void testLinkedAndCanonicalUnderLibraryRoot() {
    doTestLinkedAndCanonicalUnderRoot(false);
  }

  private void doTestLinkedAndCanonicalUnderRoot(boolean content) {
    String linkedPath = myContentDir.getPath() + "/linked";
    IoTestUtil.createSymLink(myNonContentDir.getPath(), linkedPath, true);

    VirtualFile linkedVFile = VfsUtil.findFileByIoFile(new File(linkedPath, myNonContentFile.getName()), true);
    assertEquals(linkedVFile, findSymlinkedFileInContent(myNonContentVFile));
    if(content) {
      PsiTestUtil.addContentRoot(moduleFixture.get(), myNonContentVFile.getParent());
    } else {
      PsiTestUtil.addLibrary(moduleFixture.get(), myNonContentVFile.getParent().getPath());
    }
    assertEquals(myNonContentVFile, findSymlinkedFileInContent(myNonContentVFile));
  }

  @Test
  public void testLinkedFileNotUnderTheContentRoot() throws Exception {
    File nonContentDir = createTempDirectory("nonContent2");
    String nonContentLinkedPath = nonContentDir + "/linked";

    IoTestUtil.createSymLink(myNonContentDir.getPath(), nonContentLinkedPath, true);
    VirtualFile nonContentLinkedVFile = VfsUtil.findFileByIoFile(new File(nonContentLinkedPath, myNonContentFile.getName()), true);
    
    assertEquals(nonContentLinkedVFile, findSymlinkedFileInContent(nonContentLinkedVFile));

    String contentLinkedPath = myContentDir + "/linked";
    IoTestUtil.createSymLink(myNonContentDir.getPath(), contentLinkedPath, true);
    VirtualFile contentLinkedVFile = VfsUtil.findFileByIoFile(new File(contentLinkedPath, myNonContentFile.getName()), true);
    
    assertEquals(contentLinkedVFile, findSymlinkedFileInContent(myNonContentVFile));
    assertEquals(contentLinkedVFile, findSymlinkedFileInContent(nonContentLinkedVFile));
    assertEquals(contentLinkedVFile, findSymlinkedFileInContent(contentLinkedVFile));
  }
}
