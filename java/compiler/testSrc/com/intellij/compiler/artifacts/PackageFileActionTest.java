package com.intellij.compiler.artifacts;

import com.intellij.compiler.CompilerTestFixture;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.packaging.artifacts.Artifact;
import com.intellij.packaging.artifacts.ArtifactManager;
import com.intellij.packaging.impl.ui.actions.PackageFileWorker;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;

import static com.intellij.compiler.CompilerTestFixture.assertNoOutput;
import static com.intellij.compiler.CompilerTestFixture.assertOutput;
import static com.intellij.compiler.CompilerTestFixture.fs;
import static com.intellij.compiler.CompilerTestFixtureKt.compilerTestFixture;

@TestApplication
public class PackageFileActionTest {
  private final TestFixture<CompilerTestFixture> compilerFixture = compilerTestFixture();
  private CompilerTestFixture myFixture;
  private ArtifactsTestFixture myArtifacts;

  @BeforeEach
  void setUpFixture() {
    myFixture = compilerFixture.get();
    myArtifacts = myFixture.getArtifacts();
  }

  @Test
  public void testCopyFile() throws Exception {
    final VirtualFile file1 = myFixture.createFile("a.txt", "text");
    final Artifact artifact = myArtifacts.addArtifact(
      myArtifacts.root()
        .file(file1)
        .file(myFixture.createFile("b.txt", "text"))
    );
    compileAndUpdate(file1, "new text");

    assertOutput(artifact, fs().file("a.txt", "new text").file("b.txt", "text"));
  }

  @Test
  public void testCopyToSubDir() throws Exception {
    final VirtualFile file = myFixture.createFile("a.txt", "text");
    final Artifact artifact = myArtifacts.addArtifact(myArtifacts.root().dir("dir").file(file));
    compileAndUpdate(file, "new text");
    assertOutput(artifact, fs().dir("dir").file("a.txt", "new text"));
  }

  @Test
  public void testCopyDir() throws Exception {
    final VirtualFile file = myFixture.createFile("a/b/c.txt", "text");
    final Artifact artifact = myArtifacts.addArtifact(myArtifacts.root().dir("dir").dirCopy(file.getParent().getParent()));
    compileAndUpdate(file, "new");
    assertOutput(artifact, fs().dir("dir").dir("b").file("c.txt", "new"));
  }

  @Test
  public void testPackFile() throws Exception {
    final VirtualFile file1 = myFixture.createFile("a.txt", "text");
    final Artifact artifact = myArtifacts.addArtifact(
      myArtifacts.root()
        .archive("x.zip")
          .file(file1)
          .file(myFixture.createFile("b.txt", "text"))
    );

    compileAndUpdate(file1, "xxx");

    assertOutput(artifact, fs().archive("x.zip").file("a.txt", "xxx").file("b.txt", "text"));
  }

  @Test
  public void testPackDir() throws Exception {
    final VirtualFile file = myFixture.createFile("x/y/z.txt", "42");
    final Artifact artifact = myArtifacts.addArtifact(myArtifacts.root().archive("a.jar").dir("dir").dirCopy(file.getParent().getParent()));
    compileAndUpdate(file, "239");
    assertOutput(artifact, fs().archive("a.jar").dir("dir").dir("y").file("z.txt", "239"));
  }

  @Test
  public void testPackFileInNestedArchive() throws Exception {
    VirtualFile file1 = myFixture.createFile("a.txt", "123");
    VirtualFile file2 = myFixture.createFile("b.txt", "text");
    final Artifact artifact = myArtifacts.addArtifact(
      myArtifacts.root()
        .archive("x.ear")
          .archive("w.war")
            .file(file1)
            .file(file2));

    compileAndUpdate(file1, "456");

    assertOutput(artifact, fs()
      .archive("x.ear")
        .archive("w.war")
          .file("a.txt", "456")
          .file("b.txt", "text"));
  }

  @Test
  public void testAddNewFile() throws Exception {
    final VirtualFile file = myFixture.createFile("a.txt", "123");
    final Artifact artifact = myArtifacts.addArtifact(myArtifacts.root().archive("a.jar").file(file));
    packageFile(file);
    assertOutput(artifact, fs().archive("a.jar").file("a.txt", "123"));

    myFixture.changeFile(file, "456");
    packageFile(file);
    assertOutput(artifact, fs().archive("a.jar").file("a.txt", "456"));
  }

  @Test
  public void testAddNewFileInNestedArchive() throws Exception {
    VirtualFile file = myFixture.createFile("a.txt", "123");
    final Artifact artifact = myArtifacts.addArtifact(
      myArtifacts.root()
        .dir("a").archive("b.jar")
          .dir("c").archive("d.jar")
            .archive("e.jar").file(file));

    packageFile(file);

    assertOutput(artifact, fs()
        .dir("a").archive("b.jar")
          .dir("c").archive("d.jar")
            .archive("e.jar").file("a.txt", "123"));

    myFixture.changeFile(file, "456");
    packageFile(file);

    assertOutput(artifact, fs()
        .dir("a").archive("b.jar")
          .dir("c").archive("d.jar")
            .archive("e.jar").file("a.txt", "456"));
  }

  @Test
  public void testFileInIncludedArtifact() throws Exception {
    final VirtualFile file = myFixture.createFile("a.txt", "321");
    final Artifact a = myArtifacts.addArtifact("a", myArtifacts.root().dir("x").file(file));
    final Artifact b = myArtifacts.addArtifact(myArtifacts.root().dir("y").artifact(a));

    compileAndUpdate(file, "123");

    assertOutput(b, fs().dir("y").dir("x").file("a.txt", "123"));
  }

  @Test
  public void testDoNotCopyFileToItself() throws IOException {
    VirtualFile file = myFixture.createFile("dir/a.txt", "123");
    Artifact a = myArtifacts.addArtifact(myArtifacts.root().dirCopy(file.getParent()));
    ArtifactsTestUtil.setOutput(myFixture.getProject(), a.getName(), file.getParent().getPath());
    assertOutput(a, fs().file("a.txt", "123"));
    myFixture.changeFile(file, "456");
    packageFile(file);
    assertOutput(a, fs().file("a.txt", "456"));
  }

  @Test
  public void testFileInIncludedArchiveArtifact() throws Exception {
    final VirtualFile file = myFixture.createFile("a.txt", "xxx");
    final Artifact a = myArtifacts.addArtifact("a", myArtifacts.archive("a.jar").file(file));
    final Artifact b = myArtifacts.addArtifact(myArtifacts.archive("b.jar").artifact(a));

    compileAndUpdate(file, "yyy");

    assertOutput(b, fs().archive("b.jar").archive("a.jar").file("a.txt", "yyy"));
  }

  @Test
  public void testFileUnderSourceRoot() throws Exception {
    final VirtualFile resource = myFixture.createFile("src/x/a.xml", "old");
    final Module module = myFixture.addModule("mod", resource.getParent().getParent());
    final Artifact a = myArtifacts.addArtifact(myArtifacts.root().dir("y").module(module));

    compileAndUpdate(resource, "new");

    assertOutput(a, fs().dir("y").dir("x").file("a.xml", "new"));
  }

  @Test
  public void testJavaFileUnderSourceRoot() throws Exception {
    final VirtualFile file = myFixture.createFile("src/a.java", "public class a {}");
    final Module module = myFixture.addModule("mmm", file.getParent());
    final Artifact a = myArtifacts.addArtifact(myArtifacts.root().module(module));

    packageFile(file);

    assertNoOutput(a);
  }

  private void compileAndUpdate(VirtualFile file, final String newText) throws Exception {
    myFixture.compileProject();
    myFixture.changeFile(file, newText);
    packageFile(file);
  }

  private void packageFile(VirtualFile file) throws IOException {
    Artifact[] artifacts = ReadAction.computeBlocking(() -> ArtifactManager.getInstance(myFixture.getProject()).getArtifacts());
    PackageFileWorker.packageFile(file, myFixture.getProject(), artifacts, true);
  }

}
