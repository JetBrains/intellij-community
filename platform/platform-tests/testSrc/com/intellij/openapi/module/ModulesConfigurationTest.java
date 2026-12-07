// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.module;

import com.intellij.configurationStore.StoreUtil;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.module.impl.ProjectLoadingErrorsHeadlessNotifier;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Pair;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.vfs.StandardFileSystems;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.TestDisposable;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@TestApplication
public class ModulesConfigurationTest {
  @TempDir
  Path tempDir;

  @Test
  public void testAddRemoveModule(@TestDisposable Disposable testRootDisposable) throws IOException {
    Pair<Path, Path> result = createProjectWithModule(testRootDisposable);
    Path projectDir = result.getFirst();

    Project reloaded = PlatformTestUtil.loadAndOpenProject(projectDir, testRootDisposable);
    ModuleManager moduleManager = ModuleManager.getInstance(reloaded);
    assertThat(moduleManager.getModules()).hasSize(1);
    Module module = moduleManager.getModules()[0];
    EdtTestUtil.runInEdtAndWait(() -> moduleManager.disposeModule(module));
    closeProject(reloaded, true);

    reloaded = PlatformTestUtil.loadAndOpenProject(projectDir, testRootDisposable);
    assertThat(ModuleManager.getInstance(reloaded).getModules()).isEmpty();
    closeProject(reloaded, false);
  }

  // because of external storage, imls file can be missed on disk, and it is not error
  @Test
  public void testRemoveFailedToLoadModule(@TestDisposable Disposable testRootDisposable) throws IOException {
    Pair<Path, Path> result = createProjectWithModule(testRootDisposable);
    Path projectDir = result.getFirst();
    Path moduleFile = result.getSecond();

    assertThat(moduleFile).exists();
    WriteAction.runAndWait(() -> StandardFileSystems.local().refreshAndFindFileByPath(FileUtil.toSystemIndependentName(moduleFile.toString())).delete(this));
    List<ConfigurationErrorDescription> errors = new ArrayList<>();
    ProjectLoadingErrorsHeadlessNotifier.setErrorHandler(testRootDisposable, errors::add);
    Project reloaded = PlatformTestUtil.loadAndOpenProject(projectDir, testRootDisposable);
    ModuleManager moduleManager = ModuleManager.getInstance(reloaded);
    assertThat(moduleManager.getModules()).hasSize(1);
    assertThat(errors).isEmpty();
    closeProject(reloaded, true);
    errors.clear();

    reloaded = PlatformTestUtil.loadAndOpenProject(projectDir, testRootDisposable);
    assertThat(errors).isEmpty();
    closeProject(reloaded, false);
  }

  private @NotNull Pair<Path, Path> createProjectWithModule(@NotNull Disposable testRootDisposable) throws IOException {
    Path projectDir = Files.createTempDirectory(tempDir, "project");
    Project project = PlatformTestUtil.loadAndOpenProject(projectDir, testRootDisposable);
    Path moduleFile = projectDir.resolve("module.iml");
    WriteAction.runAndWait(() -> ModuleManager.getInstance(project).newModule(moduleFile.toString(), EmptyModuleType.EMPTY_MODULE));
    closeProject(project, true);
    return new Pair<>(projectDir, moduleFile);
  }

  private static void closeProject(@NotNull Project project, boolean isSave) {
    if (isSave) {
      StoreUtil.saveSettings(project, true);
    }
    PlatformTestUtil.forceCloseProjectWithoutSaving(project);
  }
}
