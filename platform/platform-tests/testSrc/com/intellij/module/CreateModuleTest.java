// Copyright 2000-2018 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.module;

import com.intellij.ide.impl.OpenProjectTask;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.module.EmptyModuleType;
import com.intellij.openapi.module.ModifiableModuleModel;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.module.ModuleManager;
import com.intellij.openapi.module.ModuleWithNameAlreadyExists;
import com.intellij.openapi.project.Project;
import com.intellij.project.ProjectKt;
import com.intellij.testFramework.IndexingTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.tempPathFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;

@TestApplication
public class CreateModuleTest {
  private static final String RENAMED_MODULE_NAME = "renamed";

  @SuppressWarnings("deprecation")
  private final TestFixture<Project> projectFixture = projectFixture(tempPathFixture(), OpenProjectTask.build(), true);

  private Module myMainModule;

  @BeforeEach
  void setUp() {
    myMainModule = createModule("CreateModuleTest");
  }

  @Test
  public void testCreateModuleWorksForPreviousNameOfRenamedModule() {
    ModuleManager moduleManager = ModuleManager.getInstance(projectFixture.get());
    Module originalModule = myMainModule;
    assertThat(moduleManager.getModules()).containsExactly(originalModule);

    String originalName = originalModule.getName();
    renameModule(moduleManager, originalModule);

    Module module = createModule(originalName);
    assertThat(moduleManager.getModules()).containsExactlyInAnyOrder(originalModule, module);
  }

  private Module createModule(String moduleName) {
    Project project = projectFixture.get();
    Module module = WriteAction.computeAndWait(() -> ModuleManager.getInstance(project).newModule(
      ProjectKt.getStateStore(project).getProjectBasePath().resolve(moduleName + ".iml"), EmptyModuleType.EMPTY_MODULE));
    IndexingTestUtil.waitUntilIndexesAreReady(project);
    return module;
  }

  private static void renameModule(ModuleManager moduleManager, Module module) {
    ModifiableModuleModel model = moduleManager.getModifiableModel();
    try {
      model.renameModule(module, RENAMED_MODULE_NAME);
    } catch (ModuleWithNameAlreadyExists e) {
      throw new IllegalStateException(e);
    }
    WriteAction.runAndWait(() -> model.commit());
    module.getModuleFile();
    assertEquals(RENAMED_MODULE_NAME, module.getName());
  }
}
