// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.execution;

import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.module.ModuleManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.roots.ModuleRootManager;
import com.intellij.openapi.roots.ModuleRootModificationUtil;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.JavaPsiFacade;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiManager;
import com.intellij.psi.PsiPackage;
import com.intellij.psi.search.GlobalSearchScope;
import com.intellij.testFramework.IndexingTestUtil;
import com.intellij.testFramework.PsiTestUtil;
import com.intellij.testFramework.TemporaryDirectory;
import com.intellij.testFramework.VfsTestUtil;
import org.intellij.lang.annotations.Language;
import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;

public final class TestSources {
  private final Project myProject;
  private final Path tempDir;
  private VirtualFile mySrc;
  private Module myModule;

  /**
   * Creates the sources of a test. The new modules and source directories go to {@code tempDir}.
   */
  public TestSources(@NotNull Project project, @NotNull Path tempDir) {
    myProject = project;
    this.tempDir = tempDir;
  }

  public void tearDown() {
    if (myModule != null) {
      disposeModule(myModule);
      myModule = null;
    }
  }

  public @NotNull PsiPackage createPackage(@NotNull String name) {
    VfsTestUtil.createDir(mySrc, name);
    return findPackage(name);
  }

  public PsiPackage findPackage(@NotNull String name) {
    return ReadAction.computeBlocking(() -> JavaPsiFacade.getInstance(myProject).findPackage(name));
  }

  public @NotNull PsiClass createClass(@NotNull String className, @NotNull @Language("JAVA") String code) {
    VfsTestUtil.createFile(mySrc, className + ".java", code + System.lineSeparator());
    return ReadAction.computeBlocking(() -> JavaPsiFacade.getInstance(myProject).findClass(className, GlobalSearchScope.allScope(myProject)));
  }

  public @NotNull PsiFile createFile(@NotNull String fileName, @NotNull @Language("JAVA") String code) {
    VirtualFile file = VfsTestUtil.createFile(mySrc, fileName, code + System.lineSeparator());
    return ReadAction.computeBlocking(() -> PsiManager.getInstance(myProject).findFile(file));
  }

  public void initModule() {
    if (myModule != null) {
      disposeModule(myModule);
    }

    mySrc = createSourceDir();
    myModule = ConfigurationTestFixture.createTempModule(tempDir, myProject);
    PsiTestUtil.addSourceRoot(myModule, mySrc);

    Module tempModule = ConfigurationTestFixture.createTempModule(tempDir, myProject);
    ModuleRootModificationUtil.addDependency(myModule, tempModule);
    disposeModule(tempModule);
    IndexingTestUtil.waitUntilIndexesAreReady(myProject);
  }

  private @NotNull VirtualFile createSourceDir() {
    Path dir = TemporaryDirectory.generateTemporaryPath("src", tempDir);
    try {
      Files.createDirectories(dir);
    }
    catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    return Objects.requireNonNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(dir), dir.toString());
  }

  private void disposeModule(@NotNull Module tempModule) {
    WriteAction.runAndWait(() -> ModuleManager.getInstance(myProject).disposeModule(tempModule));
  }

  public void copyJdkFrom(@NotNull Module module) {
    ModuleRootModificationUtil.setModuleSdk(myModule, ModuleRootManager.getInstance(module).getSdk());
    IndexingTestUtil.waitUntilIndexesAreReady(myProject);
  }

  public void addLibrary(@NotNull VirtualFile lib) {
    ModuleRootModificationUtil.addModuleLibrary(myModule, lib.getUrl());
    IndexingTestUtil.waitUntilIndexesAreReady(myProject);
  }

  public @NotNull VirtualFile createPackageDir(@NotNull String packageName) {
    VirtualFile result = mySrc.findChild(packageName);
    return result == null ? VfsTestUtil.createDir(mySrc, packageName) : result;
  }

  public PsiClass findClass(@NotNull String fqName) {
    return ReadAction.computeBlocking(() -> JavaPsiFacade.getInstance(myProject).findClass(fqName, GlobalSearchScope.moduleScope(myModule)));
  }
}
