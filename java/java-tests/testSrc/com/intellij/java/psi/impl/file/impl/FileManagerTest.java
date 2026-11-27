// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.psi.impl.file.impl;

import com.intellij.JavaTestUtil;
import com.intellij.codeInsight.HeavyJavaCodeInsightFixture;
import com.intellij.ide.highlighter.JavaFileType;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.command.CommandProcessor;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.fileTypes.ExtensionFileNameMatcher;
import com.intellij.openapi.fileTypes.FileTypeManager;
import com.intellij.openapi.fileTypes.FileTypes;
import com.intellij.openapi.fileTypes.impl.FileTypeManagerImpl;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.roots.ModuleRootModificationUtil;
import com.intellij.openapi.util.Comparing;
import com.intellij.openapi.util.SystemInfo;
import com.intellij.openapi.vfs.JarFileSystem;
import com.intellij.openapi.vfs.StandardFileSystems;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VirtualFileManager;
import com.intellij.psi.PsiBinaryFile;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiCompiledElement;
import com.intellij.psi.PsiDirectory;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiJavaFile;
import com.intellij.psi.PsiPlainTextFile;
import com.intellij.psi.codeStyle.CodeStyleManager;
import com.intellij.psi.impl.JavaPsiFacadeEx;
import com.intellij.psi.impl.PsiManagerEx;
import com.intellij.psi.impl.file.impl.FileManagerEx;
import com.intellij.psi.impl.file.impl.JavaFileManager;
import com.intellij.psi.impl.source.PostprocessReformattingAspect;
import com.intellij.psi.search.GlobalSearchScope;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.IndexingTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.PsiRevalidationTestUtil;
import com.intellij.testFramework.PsiTestUtil;
import com.intellij.testFramework.VfsTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.jar.JarOutputStream;
import java.util.zip.ZipEntry;

import static com.intellij.codeInsight.HeavyJavaCodeInsightFixture.createChildData;
import static com.intellij.codeInsight.HeavyJavaCodeInsightFixture.createChildDirectory;
import static com.intellij.codeInsight.HeavyJavaCodeInsightFixture.heavyJavaCodeInsightFixture;
import static com.intellij.codeInsight.HeavyJavaCodeInsightFixture.setFileText;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.fail;

@TestApplication
public class FileManagerTest {
  private static final Logger LOG = Logger.getInstance(FileManagerTest.class);

  private final TestFixture<HeavyJavaCodeInsightFixture> heavyFixture = heavyJavaCodeInsightFixture(JavaTestUtil.getJavaTestDataPath());

  private Project myProject;
  private Module myModule;
  private PsiManagerEx myPsiManager;

  private VirtualFile myPrjDir1;
  private VirtualFile myPrjDir2;
  private VirtualFile mySrcDir1;
  private VirtualFile mySrcDir2;
  private VirtualFile myClsDir1;
  private VirtualFile myExcludedDir1;

  @BeforeEach
  void setUp() {
    HeavyJavaCodeInsightFixture fixture = heavyFixture.get();
    myProject = fixture.getProject();
    myModule = fixture.getModule();
    myPsiManager = fixture.getPsiManager();
    VirtualFile rootVFile = fixture.createTempVirtualDir();

    WriteAction.runAndWait(() -> {
      VirtualFile found = VirtualFileManager.getInstance().findFileByUrl(rootVFile.getUrl());
      LOG.assertTrue(Comparing.equal(found, rootVFile));

      myPrjDir1 = createChildDirectory(rootVFile, "prj1");
      mySrcDir1 = createChildDirectory(myPrjDir1, "src1");
      mySrcDir2 = createChildDirectory(myPrjDir1, "src2");

      myPrjDir2 = createChildDirectory(rootVFile, "prj2");

      myClsDir1 = createChildDirectory(myPrjDir1, "cls1");

      myExcludedDir1 = createChildDirectory(mySrcDir1, "excluded");

      PsiTestUtil.addContentRoot(myModule, myPrjDir1);
      PsiTestUtil.addSourceRoot(myModule, mySrcDir1);
      PsiTestUtil.addSourceRoot(myModule, mySrcDir2);
      PsiTestUtil.addExcludedRoot(myModule, myExcludedDir1);
      ModuleRootModificationUtil.addModuleLibrary(myModule, myClsDir1.getUrl());
      PsiTestUtil.addContentRoot(myModule, myPrjDir2);
    });
  }

  @Test
  public void testFindFile() {
    VirtualFile txtFile = createChildData(myPrjDir1, "a.txt");
    VirtualFile txtFile1 = createChildData(myPrjDir1.getParent(), "a.txt");
    VirtualFile javaFile = createChildData(mySrcDir1, "a.java");
    VirtualFile javaFile1 = createChildData(myPrjDir1, "a.java");
    VirtualFile compiledFileInSrc = createChildData(mySrcDir1, "a.class");
    VirtualFile compiledFileInCls = createChildData(myClsDir1, "a.class");
    VirtualFile excludedFile = createChildData(myExcludedDir1, "a.txt");

    FileManagerEx fileManager = myPsiManager.getFileManagerEx();

    ReadAction.runBlocking(() -> {
      PsiFile txtPsiFile = fileManager.findFile(txtFile);
      assertInstanceOf(PsiPlainTextFile.class, txtPsiFile);

      PsiFile txtPsiFile1 = fileManager.findFile(txtFile1);
      assertInstanceOf(PsiPlainTextFile.class, txtPsiFile1);

      PsiFile javaPsiFile = fileManager.findFile(javaFile);
      assertInstanceOf(PsiJavaFile.class, javaPsiFile);

      PsiFile javaPsiFile1 = fileManager.findFile(javaFile1);
      assertInstanceOf(PsiJavaFile.class, javaPsiFile1);

      PsiFile compiledPsiFile = fileManager.findFile(compiledFileInSrc);
      assertInstanceOf(PsiBinaryFile.class, compiledPsiFile);

      PsiFile compiledPsiFile1 = fileManager.findFile(compiledFileInCls);
      assertInstanceOf(PsiJavaFile.class, compiledPsiFile1);
      assertInstanceOf(PsiCompiledElement.class, compiledPsiFile1);

      PsiFile excludedPsiFile = fileManager.findFile(excludedFile);
      assertNotNull(excludedPsiFile);
    });
  }

  @Test
  public void testFindDirectory() {
    VirtualFile dir = createChildDirectory(myPrjDir1, "dir");
    VirtualFile dir1 = createChildDirectory(myPrjDir1.getParent(), "dir");
    VirtualFile excludedDir = createChildDirectory(myExcludedDir1, "dir");
    VirtualFile ignoredDir = createChildDirectory(mySrcDir1, "CVS");

    FileManagerEx fileManager = myPsiManager.getFileManagerEx();

    ReadAction.runBlocking(() -> {
      PsiDirectory psiDir = fileManager.findDirectory(dir);
      assertNotNull(psiDir);

      PsiDirectory psiDir1 = fileManager.findDirectory(dir1);
      assertNotNull(psiDir1);

      PsiDirectory excludedPsiDir = fileManager.findDirectory(excludedDir);
      assertNotNull(excludedPsiDir);

      PsiDirectory ignoredPsiDir = fileManager.findDirectory(ignoredDir);
      assertNull(ignoredPsiDir);
    });
  }

  @Test
  public void testDeleteFile() {
    final VirtualFile file = createChildData(myPrjDir1, "a.txt");

    FileManagerEx fileManager = myPsiManager.getFileManagerEx();
    ReadAction.runBlocking(() -> fileManager.findFile(file));

    WriteCommandAction.writeCommandAction(myProject).run(() -> VfsTestUtil.deleteFile(file));


    ReadAction.runBlocking(() -> fileManager.checkConsistency());
  }

  @Test
  public void testDeleteDir() {
    final VirtualFile dir = createChildDirectory(myPrjDir1, "dir");
    VirtualFile dir1 = createChildDirectory(dir, "dir1");
    VirtualFile file = createChildData(dir1, "a.txt");

    FileManagerEx fileManager = myPsiManager.getFileManagerEx();
    ReadAction.runBlocking(() -> fileManager.findFile(file));

    WriteCommandAction.writeCommandAction(myProject).run(() -> VfsTestUtil.deleteFile(dir));


    ReadAction.runBlocking(() -> fileManager.checkConsistency());
  }

  @Test
  public void testChangeFileTypeOnRename() throws IOException {
    final VirtualFile file = createChildData(myPrjDir1, "aaa.txt");

    FileManagerEx fileManager = myPsiManager.getFileManagerEx();
    ReadAction.runBlocking(() -> fileManager.findFile(file));

    WriteCommandAction.writeCommandAction(myProject).run(() -> file.rename(null, "bbb.jsp"));


    ReadAction.runBlocking(() -> fileManager.checkConsistency());
  }

  @Test
  public void testIgnoreFileOnRename() throws IOException {
    final VirtualFile file = createChildData(myPrjDir1, "aaa.txt");

    FileManagerEx fileManager = myPsiManager.getFileManagerEx();
    ReadAction.runBlocking(() -> fileManager.findFile(file));

    WriteCommandAction.writeCommandAction(myProject).run(() -> file.rename(null, "CVS"));


    ReadAction.runBlocking(() -> fileManager.checkConsistency());
  }

  @Test
  public void testIgnoreDirOnRename() throws IOException {
    final VirtualFile dir = createChildDirectory(myPrjDir1, "dir");
    VirtualFile dir1 = createChildDirectory(dir, "dir1");
    VirtualFile file = createChildData(dir, "aaa.txt");

    FileManagerEx fileManager = myPsiManager.getFileManagerEx();
    ReadAction.runBlocking(() -> {
      fileManager.findDirectory(dir);
      fileManager.findDirectory(dir1);
      fileManager.findFile(file);
    });

    WriteCommandAction.writeCommandAction(myProject).run(() -> dir.rename(null, "CVS"));


    ReadAction.runBlocking(() -> fileManager.checkConsistency());
  }

  @Test
  public void testMoveUnderExcluded() throws IOException {
    final VirtualFile dir = createChildDirectory(myPrjDir1, "dir");

    VirtualFile file2 = createChildData(myPrjDir2, "bbb.txt");
    VirtualFile dir2 = createChildDirectory(myPrjDir2, "dir2");

    FileManagerEx fileManager = myPsiManager.getFileManagerEx();
    ReadAction.runBlocking(() -> assertNotNull(fileManager.findDirectory(dir)));

    PsiFile psiFile2 = ReadAction.computeBlocking(() -> fileManager.findFile(file2));
    PsiDirectory psiDir2 = ReadAction.computeBlocking(() -> fileManager.findDirectory(dir2));

    WriteCommandAction.writeCommandAction(myProject).run(() -> dir.move(null, myExcludedDir1));


    ReadAction.runBlocking(() -> {
      PsiFile _psiFile2 = fileManager.findFile(file2);
      assertEquals(psiFile2, _psiFile2);
      PsiDirectory _psiDir2 = fileManager.findDirectory(dir2);
      assertEquals(psiDir2, _psiDir2);

      fileManager.checkConsistency();
    });
  }

  @Test
  public void testAddExcludedDir() {
    VirtualFile dir1 = createChildDirectory(createChildDirectory(myPrjDir1, "dir"), "dir1");

    VirtualFile file2 = createChildData(myPrjDir2, "bbb.txt");
    VirtualFile dir2 = createChildDirectory(myPrjDir2, "dir2");

    FileManagerEx fileManager = myPsiManager.getFileManagerEx();
    ReadAction.runBlocking(() -> assertNotNull(fileManager.findDirectory(dir1)));

    PsiFile psiFile2 = ReadAction.computeBlocking(() -> fileManager.findFile(file2));
    PsiDirectory psiDir2 = ReadAction.computeBlocking(() -> fileManager.findDirectory(dir2));
    assertNotNull(psiDir2);
    PsiTestUtil.addExcludedRoot(myModule, dir1);
    ReadAction.runBlocking(() -> {
      PsiFile _psiFile2 = fileManager.findFile(file2);
      assertSame(psiFile2, _psiFile2);
      PsiDirectory _psiDir2 = fileManager.findDirectory(dir2);
      assertNotNull(_psiDir2);
      assertEquals(psiDir2, _psiDir2);

      fileManager.checkConsistency();
    });
  }

  @Test
  public void testChangeFileTypes() {
    final VirtualFile file = createChildData(myPrjDir1, "aaa.txt");
    FileManagerEx fileManager = myPsiManager.getFileManagerEx();


    FileTypeManagerImpl fileTypeManager = (FileTypeManagerImpl)FileTypeManager.getInstance();
    try {
      WriteCommandAction.writeCommandAction(myProject).run(() -> {
        fileManager.findFile(file);
        fileTypeManager.removeAssociation(FileTypes.PLAIN_TEXT, new ExtensionFileNameMatcher("txt"));
        fileTypeManager.associate(JavaFileType.INSTANCE, new ExtensionFileNameMatcher("txt"));
      });
      PsiRevalidationTestUtil.waitForRevalidation(myProject);
    }
    finally {
      WriteCommandAction.writeCommandAction(myProject).run(() -> {
        fileManager.checkConsistency();

        fileTypeManager.associate(FileTypes.PLAIN_TEXT, new ExtensionFileNameMatcher("txt"));
        fileTypeManager.removeAssociation(JavaFileType.INSTANCE, new ExtensionFileNameMatcher("txt"));
      });
      PsiRevalidationTestUtil.waitForRevalidation(myProject);
    }
  }

  @Test
  public void testFindClass1() {
    VirtualFile packDir = createChildDirectory(mySrcDir1, "pack");
    final VirtualFile file1 = createChildData(packDir, "A.java");
    final VirtualFile file2 = createChildData(mySrcDir2, "B.java");
    WriteAction.runAndWait(() -> {
      setFileText(file1, "package pack; class A{ class Inner{ class InnerInner }}");
      setFileText(file2, "class B{ }");
    });


    EdtTestUtil.runInEdtAndWait(() -> PsiDocumentManager.getInstance(myProject).commitAllDocuments());

    JavaFileManager fileManager = JavaFileManager.getInstance(myProject);
    ReadAction.runBlocking(() -> {
      PsiClass aClass1 = fileManager.findClass("pack.A", GlobalSearchScope.allScope(myProject));
      assertNotNull(aClass1);
      assertEquals("pack.A", aClass1.getQualifiedName());

      PsiClass aClass2 = fileManager.findClass("B", GlobalSearchScope.allScope(myProject));
      assertNotNull(aClass2);
      assertEquals("B", aClass2.getQualifiedName());

      PsiClass aClass3 = fileManager.findClass("pack.A.Inner", GlobalSearchScope.allScope(myProject));
      assertNotNull(aClass3);
      assertEquals("pack.A.Inner", aClass3.getQualifiedName());

      PsiClass aClass4 = fileManager.findClass("pack.A.Inner.InnerInner", GlobalSearchScope.allScope(myProject));
      assertNotNull(aClass4);
      assertEquals("pack.A.Inner.InnerInner", aClass4.getQualifiedName());
    });
  }

  @Test
  public void testDeleteRootFile() {
    WriteCommandAction.writeCommandAction(myProject).run(() -> VfsTestUtil.deleteFile(myPrjDir1));


    FileManagerEx fileManager = myPsiManager.getFileManagerEx();
    ReadAction.runBlocking(() -> fileManager.checkConsistency());
  }

  @Test
  public void testModifyJar() throws Exception {
    String jarPath = myPrjDir1.getPath().replace('/', File.separatorChar) + File.separatorChar + "test.jar";
    try (JarOutputStream out = new JarOutputStream(new FileOutputStream(jarPath))) {
      out.putNextEntry(new ZipEntry("Test.java"));
      out.write("class Text{}".getBytes(StandardCharsets.UTF_8));
    }
    StandardFileSystems.local().refreshAndFindFileByPath(jarPath);

    VirtualFile jarVFile =
      JarFileSystem.getInstance().findFileByPath(jarPath.replace(File.separatorChar, '/') + JarFileSystem.JAR_SEPARATOR);

    FileManagerEx fileManager = myPsiManager.getFileManagerEx();

    ModuleRootModificationUtil.addModuleLibrary(myModule, "myLib", Collections.emptyList(), Collections.singletonList(jarVFile.getUrl()));
    // the dumb mode of the root change must end before the PSI directory of the jar is cached, as on the EDT
    IndexingTestUtil.waitUntilIndexesAreReady(myProject);

    PsiJavaFile psiFile = ReadAction.computeBlocking(() -> {
      fileManager.checkConsistency();

      PsiDirectory psiDir = myPsiManager.findDirectory(jarVFile);
      PsiJavaFile result = (PsiJavaFile)psiDir.findFile("Test.java");
      PsiClass[] classes = result.getClasses();
      assertEquals(1, classes.length);
      return result;
    });
    final long oldTimestamp = new File(jarPath).lastModified();

    Thread.sleep(DELAY_FOR_JAR_MODIFICATION);

    try (JarOutputStream out = new JarOutputStream(new FileOutputStream(jarPath))) {
      out.putNextEntry(new ZipEntry("Test1.java"));
      out.write("class Test1{}".getBytes(StandardCharsets.UTF_8));
    }
    final long newTimestamp = new File(jarPath).lastModified();

    assertNotEquals(oldTimestamp, newTimestamp);

    VfsTestUtil.syncRefresh();
    EdtTestUtil.runInEdtAndWait(() -> PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue());

    ReadAction.runBlocking(() -> fileManager.checkConsistency());

    JavaPsiFacadeEx myJavaFacade = heavyFixture.get().getJavaFacade();
    ReadAction.runBlocking(() -> {
      myJavaFacade.findClass("Test");
      myJavaFacade.findClass("Test1");

      assertFalse(psiFile.isValid());

      VirtualFile jarVFile1 =
        JarFileSystem.getInstance().findFileByPath(jarPath.replace(File.separatorChar, '/') + JarFileSystem.JAR_SEPARATOR);
      PsiDirectory psiDir1 = myPsiManager.findDirectory(jarVFile1);
      psiDir1.getFiles();
      PsiFile file1 = psiDir1.findFile("Test1.java");
      if (!(file1 instanceof PsiJavaFile)) {
        System.err.println("Wrong file: " + file1);
        System.err.println("Java ext file type " + FileTypeManager.getInstance().getFileTypeByExtension("java"));
        System.err.println("Java assocs:" + FileTypeManager.getInstance().getAssociations(JavaFileType.INSTANCE));
        System.err.println("Plain text assocs" + FileTypeManager.getInstance().getAssociations(FileTypes.PLAIN_TEXT));
        System.err.println("File path: " + file1.getVirtualFile().getPresentableUrl());
        fail();
      }
      PsiJavaFile psiFile1 = (PsiJavaFile)file1;
      PsiClass[] classes1 = psiFile1.getClasses();
      assertEquals(1, classes1.length);
    });
  }

  @Test
  public void testReloadFromDisk() throws IOException {
    VirtualFile file = createChildData(mySrcDir1, "file.java");
    final String DISK_CONTENT = "class A{}";
    WriteAction.runAndWait(() -> file.setBinaryContent(DISK_CONTENT.getBytes(StandardCharsets.UTF_8)));

    final PsiFile psiFile = ReadAction.computeBlocking(() -> myPsiManager.findFile(file));

    EdtTestUtil.runInEdtAndWait(() -> CommandProcessor.getInstance().executeCommand(myProject, () -> {
      try {
        ApplicationManager.getApplication().runWriteAction(() -> {
          CodeStyleManager.getInstance(myProject).reformat(psiFile);
          PostprocessReformattingAspect.getInstance(myProject).doPostponedFormatting();
          myPsiManager.reloadFromDisk(psiFile);
        });
      }
      catch (Exception e) {
        LOG.error(e);
      }
    }, "", null));

    EdtTestUtil.runInEdtAndWait(() -> PsiDocumentManager.getInstance(myProject).commitAllDocuments());
    ReadAction.runBlocking(() -> {
      assertEquals(DISK_CONTENT, psiFile.getText());
      assertEquals(file.getModificationStamp(), psiFile.getViewProvider().getModificationStamp());
    });
  }

  // timestamps should differ by at least 2 sec (see JarFileInfo.initZipFile())
  // [dsl] unfortunately, 2000 is too small a value for Linux
  private static final int DELAY_FOR_JAR_MODIFICATION = SystemInfo.isWindows ? 3000 : 10000;
}
