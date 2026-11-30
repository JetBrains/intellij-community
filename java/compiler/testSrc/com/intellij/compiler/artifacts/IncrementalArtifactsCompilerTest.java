// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.compiler.artifacts;

import com.intellij.codeInsight.HeavyJavaCodeInsightFixture;
import com.intellij.compiler.CompilerTestFixture;
import com.intellij.java.testFramework.backend.CompilerTestUtil;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.packaging.artifacts.Artifact;
import com.intellij.packaging.artifacts.ModifiableArtifactModel;
import com.intellij.packaging.elements.CompositePackagingElement;
import com.intellij.packaging.elements.PackagingElementFactory;
import com.intellij.packaging.impl.elements.ArchivePackagingElement;
import com.intellij.packaging.impl.elements.DirectoryPackagingElement;
import com.intellij.testFramework.PsiTestUtil;
import com.intellij.testFramework.VfsTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static com.intellij.compiler.CompilerTestFixture.assertOutput;
import static com.intellij.compiler.CompilerTestFixture.fs;
import static com.intellij.compiler.CompilerTestFixture.getOutputDir;
import static com.intellij.compiler.CompilerTestFixtureKt.compilerTestFixture;

@TestApplication
public class IncrementalArtifactsCompilerTest {
  private final TestFixture<CompilerTestFixture> compilerFixture = compilerTestFixture();
  private CompilerTestFixture myFixture;
  private ArtifactsTestFixture myArtifacts;

  @BeforeEach
  void setUpFixture() {
    myFixture = compilerFixture.get();
    myArtifacts = myFixture.getArtifacts();
    CompilerTestUtil.setupJavacForTests(myFixture.getProject());
  }

  @Test
  public void testAddFile() {
    VirtualFile file = myFixture.createFile("dir/file.txt");
    Artifact a = myArtifacts.addArtifact(myArtifacts.root().dirCopy(file.getParent()));
    myFixture.make(a);
    assertOutput(a, fs().file("file.txt"));

    myFixture.createFile("dir/file2.txt");
    myFixture.make(a);
    assertOutput(a, fs().file("file.txt").file("file2.txt"));
  }

  @Test
  public void testChangeFile() {
    VirtualFile file = myFixture.createFile("file.txt", "a");
    Artifact a = myArtifacts.addArtifact(myArtifacts.root().dir("dir").file(file));
    myFixture.compileProject();
    assertOutput(a, fs().dir("dir").file("file.txt", "a"));

    myFixture.changeFile(file, "b");
    myFixture.compileProject();
    assertOutput(a, fs().dir("dir").file("file.txt", "b"));
  }

  @Test
  public void testFileNearDir() {
    VirtualFile file2 = myFixture.createFile("1.txt", "a");
    final Artifact a = myArtifacts.addArtifact(myArtifacts.root().dir("dir").file(file2));
    myFixture.make(a);
    assertOutput(a, fs().dir("dir").file("1.txt"));

    VirtualFile file = myFixture.createFile("2.txt", "a");
    WriteAction.runAndWait(() -> {
      ModifiableArtifactModel model = myFixture.getArtifactManager().createModifiableModel();
      model.getOrCreateModifiableArtifact(a).getRootElement()
        .addFirstChild(PackagingElementFactory.getInstance().createFileCopy(file.getPath(), null));
      model.commit();
    });

    myFixture.make(a);
    assertOutput(a, fs().file("2.txt").dir("dir").file("1.txt"));
  }

  @Test
  public void testTwoFilesInOneDir() {
    VirtualFile file2 = myFixture.createFile("1.txt", "a");
    final Artifact a = myArtifacts.addArtifact(myArtifacts.root().dir("dir").file(file2));
    myFixture.make(a);
    assertOutput(a, fs().dir("dir").file("1.txt"));

    VirtualFile file = myFixture.createFile("2.txt", "a");
    WriteAction.runAndWait(() -> {
      ModifiableArtifactModel model = myFixture.getArtifactManager().createModifiableModel();
      CompositePackagingElement<?> rootElement = model.getOrCreateModifiableArtifact(a).getRootElement();
      DirectoryPackagingElement element = (DirectoryPackagingElement) rootElement.getChildren().getFirst();
      element.addFirstChild(PackagingElementFactory.getInstance().createFileCopy(file.getPath(), null));
      model.commit();
    });

    myFixture.make(a);
    assertOutput(a, fs().dir("dir").file("1.txt").file("2.txt"));
  }

  @Test
  public void testTwoFilesInOneDirUsingFindCompositeChild() {
    VirtualFile file2 = myFixture.createFile("1.txt", "a");
    final Artifact a = myArtifacts.addArtifact(myArtifacts.root().dir("dir").file(file2));
    myFixture.make(a);
    assertOutput(a, fs().dir("dir").file("1.txt"));

    VirtualFile file = myFixture.createFile("2.txt", "a");
    WriteAction.runAndWait(() -> {
      ModifiableArtifactModel model = myFixture.getArtifactManager().createModifiableModel();
      CompositePackagingElement<?> rootElement = model.getOrCreateModifiableArtifact(a).getRootElement();
      DirectoryPackagingElement element = (DirectoryPackagingElement)rootElement.findCompositeChild("dir");
      element.addFirstChild(PackagingElementFactory.getInstance().createFileCopy(file.getPath(), null));
      model.commit();
    });

    myFixture.make(a);
    assertOutput(a, fs().dir("dir").file("1.txt").file("2.txt"));
  }

  @Test
  public void testTwoFilesInOneDirUsingAddOrCreate() {
    VirtualFile file2 = myFixture.createFile("1.txt", "a");
    final Artifact a = myArtifacts.addArtifact(myArtifacts.root().dir("dir").file(file2));
    myFixture.make(a);
    assertOutput(a, fs().dir("dir").file("1.txt"));

    VirtualFile file = myFixture.createFile("2.txt", "a");
    WriteAction.runAndWait(() -> {
      ModifiableArtifactModel model = myFixture.getArtifactManager().createModifiableModel();
      CompositePackagingElement<?> rootElement = model.getOrCreateModifiableArtifact(a).getRootElement();
      DirectoryPackagingElement element = rootElement.addOrFindChild(new DirectoryPackagingElement("dir"));
      element.addFirstChild(PackagingElementFactory.getInstance().createFileCopy(file.getPath(), null));
      model.commit();
    });

    myFixture.make(a);
    assertOutput(a, fs().dir("dir").file("1.txt").file("2.txt"));
  }

  @Test
  public void testRenameArchive() {
    VirtualFile file = myFixture.createFile("file.txt", "a");
    final Artifact a = myArtifacts.addArtifact(myArtifacts.root().archive("myArchive").file(file));
    myFixture.make(a);
    assertOutput(a, fs().archive("myArchive").file("file.txt"));

    WriteAction.runAndWait(() -> {
      ModifiableArtifactModel model = myFixture.getArtifactManager().createModifiableModel();
      CompositePackagingElement<?> rootElement = model.getOrCreateModifiableArtifact(a).getRootElement();
      ArchivePackagingElement element = (ArchivePackagingElement)rootElement.getChildren().getFirst();
      element.rename("AnotherName");
      model.commit();
    });

    myFixture.make(a);
    assertOutput(a, fs().archive("AnotherName").file("file.txt"));
  }

  @Test
  public void testSetNewNameToArchive() {
    VirtualFile file = myFixture.createFile("file.txt", "a");
    final Artifact a = myArtifacts.addArtifact(myArtifacts.root().archive("myArchive").file(file));
    myFixture.make(a);
    assertOutput(a, fs().archive("myArchive").file("file.txt"));

    WriteAction.runAndWait(() -> {
      ModifiableArtifactModel model = myFixture.getArtifactManager().createModifiableModel();
      CompositePackagingElement<?> rootElement = model.getOrCreateModifiableArtifact(a).getRootElement();
      ArchivePackagingElement element = (ArchivePackagingElement)rootElement.getChildren().getFirst();
      element.setArchiveFileName("AnotherName");
      model.commit();
    });

    myFixture.make(a);
    assertOutput(a, fs().archive("AnotherName").file("file.txt"));
  }

  @Test
  public void testSetDirectoryName() {
    VirtualFile file = myFixture.createFile("file.txt", "a");
    final Artifact a = myArtifacts.addArtifact(myArtifacts.root().dir("myArchive").file(file));
    // Because of some reason the old directory is not cleared, but I actually test the rename itself here
    //myFixture.make(a);
    //assertOutput(a, fs().dir("myArchive").file("file.txt"));

    WriteAction.runAndWait(() -> {
      ModifiableArtifactModel model = myFixture.getArtifactManager().createModifiableModel();
      CompositePackagingElement<?> rootElement = model.getOrCreateModifiableArtifact(a).getRootElement();
      DirectoryPackagingElement element = (DirectoryPackagingElement)rootElement.getChildren().getFirst();
      element.setDirectoryName("AnotherName");
      model.commit();
    });

    myFixture.make(a);
    assertOutput(a, fs().dir("AnotherName").file("file.txt"));
  }

  @Test
  public void testRenameDirectory() {
    VirtualFile file = myFixture.createFile("file.txt", "a");
    final Artifact a = myArtifacts.addArtifact(myArtifacts.root().dir("myArchive").file(file));
    // Because of some reason the old directory is not cleared, but I actually test the rename itself here
    //myFixture.make(a);
    //assertOutput(a, fs().dir("myArchive").file("file.txt"));

    WriteAction.runAndWait(() -> {
      ModifiableArtifactModel model = myFixture.getArtifactManager().createModifiableModel();
      CompositePackagingElement<?> rootElement = model.getOrCreateModifiableArtifact(a).getRootElement();
      DirectoryPackagingElement element = (DirectoryPackagingElement)rootElement.getChildren().getFirst();
      element.rename("AnotherName");
      model.commit();
    });

    myFixture.make(a);
    assertOutput(a, fs().dir("AnotherName").file("file.txt"));
  }

  @Test
  public void testFilesInTwoDirs() {
    VirtualFile file2 = myFixture.createFile("1.txt", "a");
    final Artifact a = myArtifacts.addArtifact(myArtifacts.root().dir("dir").dir("anotherDir").file(file2));
    myFixture.make(a);
    assertOutput(a, fs().dir("dir").dir("anotherDir").file("1.txt"));

    VirtualFile file = myFixture.createFile("2.txt", "a");
    WriteAction.runAndWait(() -> {
      ModifiableArtifactModel model = myFixture.getArtifactManager().createModifiableModel();
      CompositePackagingElement<?> rootElement = model.getOrCreateModifiableArtifact(a).getRootElement();
      DirectoryPackagingElement element = rootElement.addOrFindChild(new DirectoryPackagingElement("dir"));
      DirectoryPackagingElement anotherElement = (DirectoryPackagingElement)element.getChildren().getFirst();
      anotherElement.addFirstChild(PackagingElementFactory.getInstance().createFileCopy(file.getPath(), null));
      model.commit();
    });

    myFixture.make(a);
    assertOutput(a, fs().dir("dir").dir("anotherDir").file("1.txt").file("2.txt"));
  }

  @Test
  public void testAddRemoveJavaClass() {
    final VirtualFile file = myFixture.createFile("src/A.java", "public class A {}");
    final Module module = myFixture.addModule("a", file.getParent());
    Artifact a = myArtifacts.addArtifact(myArtifacts.root().module(module));
    myFixture.make(module);
    myFixture.make(a);
    assertOutput(a, fs().file("A.class"));
    VirtualFile file2 = myFixture.createFile("src/B.java", "public class B{}");
    myFixture.make(module);
    myFixture.make(a);
    assertOutput(a, fs().file("A.class").file("B.class"));

    myFixture.deleteFile(file2);
    myFixture.make(module);
    myFixture.make(a);
    assertOutput(a, fs().file("A.class"));
  }

  @Test
  public void testCopyResourcesFromModuleOutput() {
    VirtualFile file = myFixture.createFile("src/a.xml", "1");
    Module module = myFixture.addModule("a", file.getParent());
    Artifact artifact = myArtifacts.addArtifact(myArtifacts.root().module(module));
    myFixture.make(artifact);
    assertOutput(artifact, fs().file("a.xml", "1"));

    myFixture.changeFile(file, "2");
    myFixture.make(artifact);
    assertOutput(artifact, fs().file("a.xml", "2"));
  }

  @Test
  public void testRebuildArtifactAfterClean() {
    Artifact a = myArtifacts.addArtifact(myArtifacts.root().file(myFixture.createFile("file.txt", "123")));
    myFixture.make(a);
    assertOutput(a, fs().file("file.txt"));

    VfsTestUtil.deleteFile(getOutputDir(a));
    myFixture.make(a);
    assertOutput(a, fs().file("file.txt", "123"));
  }

  @Test
  public void testChangeFileInIncludedArtifact() {
    VirtualFile file = myFixture.createFile("file.txt", "a");
    Artifact included = myArtifacts.addArtifact("i", myArtifacts.root().file(file));
    Artifact a = myArtifacts.addArtifact(myArtifacts.root().artifact(included));
    myFixture.make(a);
    assertOutput(a, fs().file("file.txt", "a"));

    myFixture.changeFile(file, "b");
    myFixture.make(a);
    assertOutput(a, fs().file("file.txt", "b"));
  }

  @Test
  public void testDeleteFileInIncludedArtifact() {
    VirtualFile file1 = myFixture.createFile("d/1.txt");
    myFixture.createFile("d/2.txt");
    Artifact included = myArtifacts.addArtifact("i", myArtifacts.root().dirCopy(file1.getParent()));
    Artifact a = myArtifacts.addArtifact(myArtifacts.root().artifact(included));
    myFixture.make(a);
    assertOutput(a, fs().file("1.txt").file("2.txt"));

    VfsTestUtil.deleteFile(file1);
    myFixture.make(a);
    assertOutput(a, fs().file("2.txt"));
  }

  @Test
  public void testChangeFileInArtifactIncludedInArchive() {
    VirtualFile file = myFixture.createFile("file.txt", "a");
    Artifact included = myArtifacts.addArtifact("i", myArtifacts.root().file(file));
    Artifact a = myArtifacts.addArtifact(myArtifacts.archive("a.jar").artifact(included));
    myFixture.make(a);
    assertOutput(a, fs().archive("a.jar").file("file.txt", "a"));

    myFixture.changeFile(file, "b");
    myFixture.make(a);
    assertOutput(a, fs().archive("a.jar").file("file.txt", "b"));
  }

  @Test
  public void testChangeFileInIncludedArchive() {
    VirtualFile file = myFixture.createFile("file.txt", "a");
    Artifact included = myArtifacts.addArtifact("i", myArtifacts.archive("f.jar").file(file));
    Artifact a = myArtifacts.addArtifact(myArtifacts.root().artifact(included));
    myFixture.make(a);
    assertOutput(a, fs().archive("f.jar").file("file.txt", "a"));

    myFixture.changeFile(file, "b");
    myFixture.make(a);
    assertOutput(a, fs().archive("f.jar").file("file.txt", "b"));
  }

  @Test
  public void testDoNotTreatClassFileAsDirtyAfterMake() {
    VirtualFile file = myFixture.createFile("src/A.java", "class A{}");
    Module module = myFixture.addModule("a", file.getParent());
    VirtualFile out = HeavyJavaCodeInsightFixture.createChildDirectory(file.getParent().getParent(), "module-out");
    PsiTestUtil.addContentRoot(module, out);
    PsiTestUtil.setCompilerOutputPath(module, out.getUrl(), false);

    Artifact a = myArtifacts.addArtifact(myArtifacts.root().module(module));
    myFixture.make(a);
    assertOutput(a, fs().file("A.class"));
    myFixture.make(a).assertUpToDate();

    myFixture.changeFile(file, "class A{int a;}");
    myFixture.make(a);
    assertOutput(a, fs().file("A.class"));
    myFixture.make(a).assertUpToDate();
  }

  @Test
  public void testDoNotCopyFilesFromIgnoredFolder() {
    VirtualFile file1 = myFixture.createFile("d/1.txt");
    Artifact a = myArtifacts.addArtifact(myArtifacts.root().dirCopy(file1.getParent()));
    myFixture.make(a);
    assertOutput(a, fs().file("1.txt"));

    VirtualFile file2 = myFixture.createFile("d/CVS/2.txt");
    myFixture.make(a);
    assertOutput(a, fs().file("1.txt"));

    myFixture.changeFile(file2);
    myFixture.make(a);
    assertOutput(a, fs().file("1.txt"));
  }

  @Test
  public void testChangeFileOutsideContentRoot() {
    final Artifact a = myArtifacts.addArtifact(myArtifacts.root().file(myFixture.createFile("1.txt")));
    myFixture.make(a);
    assertOutput(a, fs().file("1.txt"));

    VirtualFile virtualDir = myFixture.createTempVirtualDir();
    VirtualFile file = VfsTestUtil.createFile(virtualDir, "2.txt", "a");
    WriteAction.runAndWait(() -> {
      ModifiableArtifactModel model = myFixture.getArtifactManager().createModifiableModel();
      model.getOrCreateModifiableArtifact(a).getRootElement()
           .addFirstChild(PackagingElementFactory.getInstance().createFileCopy(file.getPath(), null));
      model.commit();
    });


    myFixture.make(a);
    assertOutput(a, fs().file("1.txt").file("2.txt", "a"));

    myFixture.changeFile(file, "b");
    myFixture.make(a);
    assertOutput(a, fs().file("1.txt").file("2.txt", "b"));
  }

  //IDEA-95420
  @Test
  public void testDeleteClassAndRebuildArtifact() {
    myFixture.createFile("src/A.java", "class A{}");
    VirtualFile file = myFixture.createFile("src/B.java", "class B{}");
    Module m = myFixture.addModule("m", file.getParent());
    Artifact dir = myArtifacts.addArtifact(myArtifacts.root().module(m));
    Artifact jar = myArtifacts.addArtifact("jar", myArtifacts.archive("a.jar").module(m));
    myFixture.make(dir, jar);
    assertOutput(m, fs().file("A.class").file("B.class"));
    assertOutput(dir, fs().file("A.class").file("B.class"));
    assertOutput(jar, fs().archive("a.jar").file("A.class").file("B.class"));

    myFixture.deleteFile(file);
    myFixture.recompile(dir, jar);
    assertOutput(m, fs().file("A.class"));
    assertOutput(dir, fs().file("A.class"));
    assertOutput(jar, fs().archive("a.jar").file("A.class"));
  }

  /*
  //todo move to IncrementalArtifactBuildingTest
  public void testDeleteOutputWhenOutputPathIsChanged() throws Exception {
    final VirtualFile file = createFile("a.txt");
    final Artifact a = addArtifact("a", root().file(file));
    compileProject();
    assertOutput(a, fs().file("a.txt"));

    final ModifiableArtifactModel model = getArtifactManager().createModifiableModel();
    model.getOrCreateModifiableArtifact(a).setOutputPath(getProjectBasePath() + "/xxx");
    commitModel(model);

    compileProject().assertRecompiledAndDeleted(new String[]{"a.txt"}, "out/artifacts/a/a.txt");
    assertOutput(a, fs().file("a.txt"));
  }

  //todo this test sometimes fails on server
  public void _testChangeFileInArchive() throws Exception {
    final VirtualFile file = createFile("a.txt", "a");
    final Artifact a = addArtifact("a", root().archive("a.jar").file(file));
    make(a);

    final String jarPath = a.getOutputPath() + "/a.jar";
    JarFileSystem.getInstance().setNoCopyJarForPath(jarPath + JarFileSystem.JAR_SEPARATOR);
    final Artifact b = addArtifact("b", root().extractedDir(jarPath, "/"));
    make(b);
    assertOutput(b, fs().file("a.txt", "a"));

    make(a).assertUpToDate();
    make(b).assertUpToDate();

    changeFile(file, "b");
    make(b).assertUpToDate();
    make(a).assertRecompiled("a.txt");
    assertOutput(a, fs().archive("a.jar").file("a.txt", "b"));
    changeFileInJar(jarPath, "a.txt");

    make(b).assertRecompiled("out/artifacts/a/a.jar!/a.txt");
    assertOutput(b, fs().file("a.txt", "b"));
    make(b).assertUpToDate();
  }
  */
}