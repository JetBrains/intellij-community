// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.roots;

import com.intellij.configurationStore.StoreUtil;
import com.intellij.ide.highlighter.ModuleFileType;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.module.JavaModuleType;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.module.ModuleManager;
import com.intellij.openapi.module.ModuleType;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.roots.ModifiableRootModel;
import com.intellij.openapi.roots.ModuleRootManager;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.project.ProjectKt;
import com.intellij.testFramework.IndexingTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.junit5.StressTestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.PathUtil;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.nio.file.Paths;

import static com.intellij.testFramework.junit5.fixture.FixturesKt.disposableFixture;
import static org.assertj.core.api.AssertionsForClassTypes.assertThat;

@StressTestApplication
public class ModuleLoadingStressTest {
  private final TestFixture<Disposable> testRootDisposable = disposableFixture();

  private Path myTempDir;

  @BeforeEach
  void setUp(@TempDir Path tempDir) {
    myTempDir = tempDir;
  }

  @Test
  public void testContentEntryExchange() {
    Project myProject = PlatformTestUtil.loadAndOpenProject(myTempDir.resolve("testContentEntryExchange.ipr"), testRootDisposable.get());
    Module myModule = createMainModule(myProject);

    Path path = ProjectKt.getStateStore(myProject).getProjectBasePath();
    int count = 100;
    for (int i = 0; i < count; i++) {
      String name = "module" + i;
      Path dir = path.resolve(name);
      createModule(name, dir, path, myProject);
      String inner = "inner" + i;
      createModule(inner, dir.resolve(inner), path, myProject);
    }

    StoreUtil.saveSettings(myProject, false);

    String projectFilePath = myProject.getProjectFilePath();
    String moduleName = myModule.getName();
    PlatformTestUtil.forceCloseProjectWithoutSaving(myProject);

    myProject = PlatformTestUtil.loadAndOpenProject(Paths.get(projectFilePath), testRootDisposable.get());
    Module[] modules = ModuleManager.getInstance(myProject).getModules();
    assertThat(modules).hasSize(count * 2 + 1);

    for (Module module : modules) {
      if (moduleName.equals(module.getName())) {
        continue;
      }

      String root = ModuleRootManager.getInstance(module).getContentRootUrls()[0];
      assertThat(PathUtil.getFileName(VfsUtilCore.urlToPath(root))).isEqualTo(module.getName());
    }
  }

  /**
   * Creates the main module of {@code project}, as {@code setUpModule} of a heavy JUnit 3 test does.
   * It is an empty module with the name of the project, in the project directory.
   */
  private static @NotNull Module createMainModule(@NotNull Project project) {
    Path moduleFile = ProjectKt.getStateStore(project).getProjectBasePath().resolve(project.getName() + ModuleFileType.DOT_DEFAULT_EXTENSION);
    Module module = WriteAction.computeAndWait(
      () -> ModuleManager.getInstance(project).newModule(moduleFile, ModuleType.EMPTY.getId()));
    IndexingTestUtil.waitUntilIndexesAreReady(project);
    return module;
  }

  private static void createModule(@NotNull String name, @NotNull Path contentRoot, @NotNull Path path, @NotNull Project project) {
    String moduleType = JavaModuleType.getModuleType().getId();
    Path moduleFile = path.resolve(name + ModuleFileType.DOT_DEFAULT_EXTENSION);
    ModuleManager moduleManager = ModuleManager.getInstance(project);
    WriteAction.runAndWait(() -> {
      Module module = moduleManager.newModule(moduleFile, moduleType);
      ModifiableRootModel model = ModuleRootManager.getInstance(module).getModifiableModel();
      model.addContentEntry(VfsUtilCore.pathToUrl(contentRoot.toString()));
      model.commit();
    });
  }
}
