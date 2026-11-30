// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.compiler.artifacts;

import com.intellij.compiler.CompilerTestFixture;
import com.intellij.java.testFramework.backend.CompilerTestUtil;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.util.SystemInfo;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.packaging.artifacts.Artifact;
import com.intellij.packaging.artifacts.ModifiableArtifactModel;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.TimeoutUtil;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.File;

import static com.intellij.compiler.CompilerTestFixture.assertNoOutput;
import static com.intellij.compiler.CompilerTestFixture.assertOutput;
import static com.intellij.compiler.CompilerTestFixture.createFileInOutput;
import static com.intellij.compiler.CompilerTestFixture.fs;
import static com.intellij.compiler.CompilerTestFixture.getOutputDir;
import static com.intellij.compiler.CompilerTestFixtureKt.compilerTestFixture;
import static com.intellij.compiler.artifacts.ArtifactsTestFixture.commitModel;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class ArtifactCompileScopeTest {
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
  public void testDoNotCleanArtifactOutputOnRebuild()  {
    Artifact a = myArtifacts.addArtifact(myArtifacts.root().file(myFixture.createFile("a.txt")));
    myFixture.make(a);
    createFileInOutput(a, "b.txt");
    assertOutput(a, fs().file("a.txt").file("b.txt"));

    myFixture.rebuild();
    assertOutput(a, fs().file("a.txt").file("b.txt"));
  }

  @Test
  public void testMakeArtifactAfterRebuild() {
    Module m = myFixture.addModule("m", myFixture.createFile("src/A.java", "class A{}").getParent());
    Artifact a = myArtifacts.addArtifact(myArtifacts.root().module(m));
    myFixture.make(a);
    assertOutput(m, fs().file("A.class"));

    createFileInOutput(a, "a.txt");
    assertOutput(a, fs().file("A.class").file("a.txt"));

    myFixture.createFile("src/B.java", "class B{}");

    myFixture.rebuild();
    assertOutput(m, fs().file("A.class").file("B.class"));
    assertOutput(a, fs().file("A.class").file("a.txt"));

    myFixture.make(a);
    assertOutput(a, fs().file("A.class").file("B.class").file("a.txt"));
  }

  @Test
  public void testRebuildArtifactOnProjectRebuildIfBuildOnMakeOptionIsEnabled() {
    Module m = myFixture.addModule("m", myFixture.createFile("src/A.java", "class A{}").getParent());
    Artifact a = myArtifacts.addArtifact(myArtifacts.root().module(m));
    setBuildOnMake(a);
    myFixture.make(a);
    createFileInOutput(a, "a.txt");
    assertOutput(a, fs().file("A.class").file("a.txt"));

    myFixture.rebuild();
    assertOutput(a, fs().file("A.class").file("a.txt"));
  }

  @Test
  public void testDoNotRebuildIncludedModulesOnRebuildingArtifact() {
    Module m = myFixture.addModule("m", myFixture.createFile("src/AB.java", "class A{} class B{}").getParent());
    Artifact a = myArtifacts.addArtifact(myArtifacts.root().module(m));
    myFixture.make(a);
    deleteFileInOutput(a, "A.class");
    deleteFileInOutput(a, "B.class");
    deleteFileInOutput(m, "A.class");
    assertOutput(a, fs());
    assertOutput(m, fs().file("B.class"));

    myFixture.recompile(a);
    assertOutput(a, fs().file("B.class"));
    assertOutput(m, fs().file("B.class"));
  }

  private static void deleteFileInOutput(Artifact a, final String fileName) {
    boolean deleted = FileUtil.delete(new File(VfsUtilCore.virtualToIoFile(getOutputDir(a)), fileName));
    assertTrue(deleted);
  }

  private static void deleteFileInOutput(Module m, final String fileName) {
    boolean deleted = FileUtil.delete(new File(getOutputDir(m), fileName));
    assertTrue(deleted);
  }

  @Test
  public void testMakeModule() {
    final VirtualFile file1 = myFixture.createFile("src1/A.java", "public class A {}");
    final Module module1 = myFixture.addModule("module1", file1.getParent());
    final VirtualFile file2 = myFixture.createFile("src2/B.java", "public class B {}");
    final Module module2 = myFixture.addModule("module2", file2.getParent());

    final Artifact artifact = myArtifacts.addArtifact(myArtifacts.root().module(module1));

    myFixture.make(module1);
    assertNoOutput(artifact);

    setBuildOnMake(artifact);

    myFixture.make(module2);
    assertNoOutput(artifact);

    myFixture.make(module1);
    assertOutput(artifact, fs().file("A.class"));
  }

  protected void setBuildOnMake(Artifact artifact) {
    final ModifiableArtifactModel model = myFixture.getArtifactManager().createModifiableModel();
    model.getOrCreateModifiableArtifact(artifact).setBuildOnMake(true);
    commitModel(model);
  }

  @Test
  public void testMakeFullArtifactIfIncludedModuleIsCompiled() {
    final VirtualFile file1 = myFixture.createFile("src1/A.java", "public class A{}");
    final Module module1 = myFixture.addModule("module1", file1.getParent());
    final VirtualFile file2 = myFixture.createFile("src2/B.java", "public class B{}");
    final Module module2 = myFixture.addModule("module2", file2.getParent());

    final Artifact artifact = myArtifacts.addArtifact(myArtifacts.root().module(module1).module(module2));

    setBuildOnMake(artifact);

    myFixture.make(module1);
    assertOutput(artifact, fs().file("A.class").file("B.class"));
  }

  //IDEA-58529
  @Test
  public void testDoNotRebuildArtifactOnForceCompileOfSingleFile() {
    final VirtualFile file1 = myFixture.createFile("src/A.java", "public class A{}");
    final VirtualFile file2 = myFixture.createFile("src/B.java", "public class B{}");
    final Module module = myFixture.addModule("module", file1.getParent());

    final Artifact artifact = myArtifacts.addArtifact(myArtifacts.root().module(module));
    setBuildOnMake(artifact);

    myFixture.make(module);
    assertOutput(artifact, fs().file("A.class").file("B.class"));

    myFixture.compile(false, file1).assertUpToDate();

    ensureTimeChanged();
    final String[] aPath = {"A.class"};
    //file should be deleted and recompiled by javac and recompiled by artifacts compiler
    myFixture.compile(true, file1).assertGenerated(aPath);

    ensureTimeChanged();
    myFixture.make(module);

    ensureTimeChanged();
    final String[] bothPaths = {"A.class", "B.class"};
    myFixture.compile(true, file1, file2).assertGenerated(bothPaths);
  }

  private static void ensureTimeChanged() {
    //ensure that compiler will threat the file as changed. On Linux system timestamp may be rounded to multiple of 1000
    if (SystemInfo.isLinux) {
      TimeoutUtil.sleep(1100);
    }
  }
}
