// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.compiler;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.fileTypes.FileTypeManager;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.roots.ModuleRootModificationUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.PsiTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.io.TestFileSystemBuilder;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static com.intellij.compiler.CompilerTestFixture.assertOutput;
import static com.intellij.compiler.CompilerTestFixtureKt.compilerTestFixture;
import static com.intellij.util.io.TestFileSystemBuilder.fs;

@TestApplication
public class ChangeSourceFileSetTest {
  private final TestFixture<CompilerTestFixture> compilerFixture = compilerTestFixture();
  private CompilerTestFixture myFixture;

  @BeforeEach
  void setUpFixture() {
    myFixture = compilerFixture.get();
  }

  @Test
  public void testAddRemoveSourceRoot() {
    VirtualFile a = myFixture.createFile("src1/A.java", "class A{}");
    VirtualFile b = myFixture.createFile("src2/B.java", "class B{}");
    Module module = myFixture.addModule("a", a.getParent());
    myFixture.make(module);
    myFixture.assertModulesUpToDate();
    assertOutput(module, fs().file("A.class"));

    PsiTestUtil.addSourceRoot(module, b.getParent());
    myFixture.make(module);
    assertOutput(module, fs().file("A.class").file("B.class"));

    PsiTestUtil.removeSourceRoot(module, b.getParent());
    myFixture.make(module);
    assertOutput(module, fs().file("A.class"));
    myFixture.assertModulesUpToDate();
  }

  @Test
  public void testAddRemoveExcludedFolder() {
    VirtualFile a = myFixture.createFile("src/a/A.java", "package a; class A{}");
    myFixture.createFile("src/b/B.java", "package b; class B{}");
    Module m = myFixture.addModule("m", a.getParent().getParent());
    myFixture.make(m);
    myFixture.assertModulesUpToDate();
    assertOutput(m, fs().dir("a").file("A.class").end().dir("b").file("B.class"));

    PsiTestUtil.addExcludedRoot(m, a.getParent());
    myFixture.make(m);
    assertOutput(m, fs().dir("b").file("B.class"));

    PsiTestUtil.removeExcludedRoot(m, a.getParent());
    myFixture.make(m);
    assertOutput(m, fs().dir("a").file("A.class").end().dir("b").file("B.class"));
  }

  @Test
  public void testAddRemoveExcludedPattern() {
    VirtualFile a = myFixture.createFile("root/src/a/A.java", "package a; class A{}");
    myFixture.createFile("root/src/b/B.java", "package b; class B{}");
    Module m = myFixture.addModule("m", null);
    VirtualFile srcRoot = a.getParent().getParent();
    PsiTestUtil.addContentRoot(m, srcRoot.getParent());
    PsiTestUtil.addSourceRoot(m, srcRoot);
    myFixture.make(m);
    myFixture.assertModulesUpToDate();
    assertOutput(m, fs().dir("a").file("A.class").end().dir("b").file("B.class"));

    ModuleRootModificationUtil.updateModel(m, model -> ApplicationManager.getApplication().runReadAction(() -> {
      model.getContentEntries()[0].addExcludePattern("B.*");
    }));
    myFixture.make(m);
    assertOutput(m, fs().dir("a").file("A.class"));

    ModuleRootModificationUtil.updateModel(m, model -> ApplicationManager.getApplication().runReadAction(() -> {
      model.getContentEntries()[0].removeExcludePattern("B.*");
    }));
    myFixture.make(m);
    assertOutput(m, fs().dir("a").file("A.class").end().dir("b").file("B.class"));
  }

  @Test
  public void testAddRemoveIgnoredPattern() {
    String oldPatterns = FileTypeManager.getInstance().getIgnoredFilesList();
    try {
      VirtualFile src = myFixture.createFile("src/A.java", "class A{}").getParent();
      myFixture.createFile("src/Ignored.java", "class Ignored{}");
      myFixture.createFile("src/IgnoredDir/B.java", "package IgnoredDir; class B{}");
      myFixture.createFile("src/IgnoredDir/p/C.java", "package IgnoredDir.p; class C{}");
      Module m = myFixture.addModule("m", src);
      myFixture.make(m);
      myFixture.assertModulesUpToDate();
      TestFileSystemBuilder all = fs().file("A.class").file("Ignored.class").dir("IgnoredDir").file("B.class").dir("p").file("C.class");
      assertOutput(m, all);

      setIgnoredFiles(oldPatterns + ";Ignored*");
      myFixture.make(m);
      assertOutput(m, fs().file("A.class"));

      setIgnoredFiles(oldPatterns);
      myFixture.make(m);
      assertOutput(m, all);
    }
    finally {
      setIgnoredFiles(oldPatterns);
    }
  }

  @Test
  public void testChangeResourcePatterns() {
    CompilerConfigurationImpl configuration = (CompilerConfigurationImpl)CompilerConfiguration.getInstance(myFixture.getProject());
    String[] oldPatterns = configuration.getResourceFilePatterns();
    try {
      configuration.removeResourceFilePatterns();
      configuration.addResourceFilePattern("*.xml");
      VirtualFile src = myFixture.createFile("src/a.txt").getParent();
      myFixture.createFile("src/b.xml");
      Module m = myFixture.addModule("m", src);
      myFixture.make(m);
      myFixture.assertModulesUpToDate();
      assertOutput(m, fs().file("b.xml"));

      configuration.addResourceFilePattern("*.txt");
      myFixture.forceFSRescan();
      myFixture.make(m);
      assertOutput(m, fs().file("a.txt").file("b.xml"));

      configuration.removeResourceFilePatterns();
      configuration.addResourceFilePattern("*.txt");
      myFixture.forceFSRescan();
      myFixture.make(m);
      assertOutput(m, fs().file("a.txt"));
    }
    finally {
      configuration.removeResourceFilePatterns();
      for (String pattern : oldPatterns) {
        configuration.addResourceFilePattern(pattern);
      }
    }
  }

  private static void setIgnoredFiles(final String patterns) {
    WriteAction.runAndWait(() -> FileTypeManager.getInstance().setIgnoredFilesList(patterns));
  }
}
