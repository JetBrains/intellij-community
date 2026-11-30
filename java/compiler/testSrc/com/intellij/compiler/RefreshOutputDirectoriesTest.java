// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.compiler;

import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.roots.ModuleRootEvent;
import com.intellij.openapi.roots.ModuleRootListener;
import com.intellij.openapi.roots.ModuleRootModificationUtil;
import com.intellij.openapi.vfs.StandardFileSystems;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.PsiTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

import static com.intellij.compiler.CompilerTestFixture.getOutputDir;
import static com.intellij.compiler.CompilerTestFixtureKt.compilerTestFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

@TestApplication
public class RefreshOutputDirectoriesTest {
  private static final Logger LOG = Logger.getInstance(RefreshOutputDirectoriesTest.class);

  private final TestFixture<CompilerTestFixture> compilerFixture = compilerTestFixture();
  private CompilerTestFixture myFixture;

  @BeforeEach
  void setUpFixture() {
    myFixture = compilerFixture.get();
  }
  private int myRootsChangedCount;

  @Test
  public void testSingleModule() {
    final VirtualFile file = myFixture.createFile("src/A.java", "public class A {}");
    final Module module = myFixture.addModule("m", file.getParent());
    subscribeToRootChanges();
    myFixture.make(module);
    assertOutputDirectoriesRefreshed(module);
  }

  @Test
  public void testManyModulesWithInheritedOutputPath() {
    doTestManyModules(false);
  }

  @Test
  public void testManyModulesWithCustomOutputPaths() {
    doTestManyModules(true);
  }

  private void doTestManyModules(boolean inheritOutputPath) {
    List<Module> modules = new ArrayList<>();
    for (int i = 0; i < 15; i++) {
      VirtualFile file = myFixture.createFile("m" + i + "/src/A" + i + ".java", "public class A" + i + "{}");
      final String moduleName = "m" + i;
      VirtualFile sourceRoot = file.getParent();
      Module module;
      if (inheritOutputPath) {
        module = myFixture.addModule(moduleName, sourceRoot);
      }
      else {
        module = myFixture.createModule(moduleName);
        VirtualFile contentRoot = sourceRoot.getParent();
        PsiTestUtil.addContentRoot(module, contentRoot);
        PsiTestUtil.addSourceRoot(module, sourceRoot);
        ModuleRootModificationUtil.setModuleSdk(module, myFixture.getTestProjectJdk());
        PsiTestUtil.setCompilerOutputPath(module, contentRoot.getUrl() + "/classes", false);
      }
      modules.add(module);

    }
    Module[] modulesArray = modules.toArray(Module.EMPTY_ARRAY);
    subscribeToRootChanges();
    myFixture.make(modulesArray);
    assertOutputDirectoriesRefreshed(modulesArray);
    }

  private void subscribeToRootChanges() {
    PlatformTestUtil.saveProject(myFixture.getProject());
    myFixture.getProject().getMessageBus().connect(myFixture.getTestRootDisposable()).subscribe(ModuleRootListener.TOPIC, new ModuleRootListener() {
      @Override
      public void rootsChanged(@NotNull ModuleRootEvent event) {
        myRootsChangedCount++;
      }
    });
  }

  private void assertOutputDirectoriesRefreshed(Module... modules) {
    assertEquals(1, myRootsChangedCount);
    for (Module module : modules) {
      File dir = getOutputDir(module, false);
      VirtualFile outputDir = StandardFileSystems.local().findFileByPath(dir.getAbsolutePath());
      assertNotNull(outputDir, "output directory wasn't refreshed: " + dir.getAbsolutePath());
    }
    LOG.debug("myRootsChangedCount = " + myRootsChangedCount);
  }
}
