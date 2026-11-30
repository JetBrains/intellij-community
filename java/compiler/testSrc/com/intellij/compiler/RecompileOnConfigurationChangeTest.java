package com.intellij.compiler;

import com.intellij.openapi.module.Module;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.PsiTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.File;

import static com.intellij.compiler.CompilerTestFixture.assertOutput;
import static com.intellij.compiler.CompilerTestFixture.getOutputDir;
import static com.intellij.compiler.CompilerTestFixtureKt.compilerTestFixture;
import static com.intellij.util.io.TestFileSystemBuilder.fs;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class RecompileOnConfigurationChangeTest {
  private final TestFixture<CompilerTestFixture> compilerFixture = compilerTestFixture();
  private CompilerTestFixture myFixture;

  @BeforeEach
  void setUpFixture() {
    myFixture = compilerFixture.get();
  }

  @Test
  public void testChangeOutput() {
    VirtualFile srcRoot = myFixture.createFile("src/A.java", "class A{}").getParent();
    Module m = myFixture.addModule("m", srcRoot);
    myFixture.make(m);
    assertOutput(m, fs().file("A.class"));

    File oldOutput = getOutputDir(m);
    File newOutput = myFixture.createTempDir("new-output");
    PsiTestUtil.setCompilerOutputPath(m, VfsUtilCore.pathToUrl(FileUtil.toSystemIndependentName(newOutput.getAbsolutePath())), false);
    myFixture.make(m);
    assertOutput(m, fs().file("A.class"));
    File[] files = oldOutput.listFiles();
    assertTrue(files == null || files.length == 0);
  }

  @Test
  public void testChangeOutputWithRebuild() {
    VirtualFile srcRoot = myFixture.createFile("src/A.java", "class A{}").getParent();
    Module m = myFixture.addModule("m", srcRoot);
    myFixture.make(m);
    assertOutput(m, fs().file("A.class"));

    File oldOutput = getOutputDir(m);
    File newOutput = myFixture.createTempDir("new-output");
    PsiTestUtil.setCompilerOutputPath(m, VfsUtilCore.pathToUrl(FileUtil.toSystemIndependentName(newOutput.getAbsolutePath())), false);
    myFixture.rebuild();
    assertOutput(m, fs().file("A.class"));
    File[] files = oldOutput.listFiles();
    assertTrue(files == null || files.length == 0);
  }
}
