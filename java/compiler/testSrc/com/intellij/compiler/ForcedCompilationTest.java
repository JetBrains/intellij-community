// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.compiler;

import com.intellij.compiler.server.BuildManager;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.roots.ModuleRootModificationUtil;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.PsiTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.jps.model.java.JavaResourceRootType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.io.IOException;

import static com.intellij.compiler.CompilerTestFixture.assertOutput;
import static com.intellij.compiler.CompilerTestFixture.createFileInOutput;
import static com.intellij.compiler.CompilerTestFixture.getOutputDir;
import static com.intellij.compiler.CompilerTestFixtureKt.compilerTestFixture;
import static com.intellij.util.io.TestFileSystemBuilder.fs;

@TestApplication
public class ForcedCompilationTest {
  private final TestFixture<CompilerTestFixture> compilerFixture = compilerTestFixture();
  private CompilerTestFixture myFixture;

  @BeforeEach
  void setUpFixture() {
    myFixture = compilerFixture.get();
  }

  @Test
  public void testHandleDeletedFilesOnForcedCompilation() {
    VirtualFile a = myFixture.createFile("dep/src/A.java", "class A{}");
    Module dep = myFixture.addModule("dep", a.getParent());
    VirtualFile b = myFixture.createFile("m/src/B.java", "class B {A a;}");
    Module m = myFixture.addModule("m", b.getParent());
    ModuleRootModificationUtil.addDependency(m, dep);
    myFixture.make(dep, m);
    assertOutput(dep, fs().file("A.class"));

    myFixture.deleteFile(a);
    BuildManager.getInstance().clearState(myFixture.getProject());
    myFixture.recompile(dep);
    assertOutput(dep, fs());
    assertOutput(m, fs().file("B.class"));

    myFixture.compile(myFixture.getCompilerManager().createProjectCompileScope(myFixture.getProject()), false, true);
    assertOutput(dep, fs());
    assertOutput(m, fs());
  }

  @Test
  public void testCleanOutputDirectoryOnRebuild() {
    Module m = myFixture.addModule("m", myFixture.createFile("src/A.java", "class A{}").getParent());
    myFixture.make(m);
    createFileInOutput(m, "X.class");
    assertOutput(m, fs().file("A.class").file("X.class"));

    myFixture.rebuild();
    assertOutput(m, fs().file("A.class"));
  }

  @Test
  public void testRecompileResourceFileOnModuleRebuild() throws IOException {
    Module m = addModuleWithResourceRoot("m", myFixture.createFile("res/a.xml", "a").getParent());
    myFixture.addModule("empty", null);//need this to ensure that module rebuild won't be treated as project rebuild (JavaBuilderUtil.isForcedRecompilationAllJavaModules())
    myFixture.make(m);
    assertOutput(m, fs().file("a.xml", "a"));
    myFixture.assertModulesUpToDate();

    File outputDir = getOutputDir(m, false);
    FileUtil.writeToFile(new File(outputDir, "a.xml"), "b");
    myFixture.assertModulesUpToDate();

    myFixture.recompile(m);
    assertOutput(m, fs().file("a.xml", "a"));
  }

  @Test
  public void testRecompileResourceFile() throws IOException {
    VirtualFile file = myFixture.createFile("res/a.xml", "a");
    Module m = addModuleWithResourceRoot("m", file.getParent());
    myFixture.make(m);
    assertOutput(m, fs().file("a.xml", "a"));
    myFixture.assertModulesUpToDate();

    File outputDir = getOutputDir(m, false);
    FileUtil.writeToFile(new File(outputDir, "a.xml"), "b");
    myFixture.assertModulesUpToDate();

    myFixture.compile(true, file);
    assertOutput(m, fs().file("a.xml", "a"));
  }

  private Module addModuleWithResourceRoot(String name, VirtualFile resourceRoot) {
    Module m = myFixture.addModule(name, null);
    PsiTestUtil.addContentRoot(m, resourceRoot);
    PsiTestUtil.addSourceRoot(m, resourceRoot, JavaResourceRootType.RESOURCE);
    return m;
  }
}
