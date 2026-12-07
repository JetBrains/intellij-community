// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.module;

import com.intellij.ide.impl.OpenProjectTask;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.module.EmptyModuleType;
import com.intellij.openapi.module.ModifiableModuleModel;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.module.ModuleManager;
import com.intellij.openapi.module.ModulePointer;
import com.intellij.openapi.module.ModulePointerManager;
import com.intellij.openapi.module.ModuleWithNameAlreadyExists;
import com.intellij.openapi.module.impl.ModulePointerManagerImpl;
import com.intellij.openapi.project.Project;
import com.intellij.project.ProjectKt;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.assertj.core.util.Maps;
import org.junit.jupiter.api.Test;

import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.tempPathFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

@TestApplication
public class ModulePointerTest {
  @SuppressWarnings("deprecation")
  private final TestFixture<Project> projectFixture = projectFixture(tempPathFixture(), OpenProjectTask.build(), true);

  @Test
  public void testCreateByName() {
    final ModulePointer pointer = getPointerManager().create("m");
    assertSame(pointer, getPointerManager().create("m"));
    assertNull(pointer.getModule());
    assertEquals("m", pointer.getModuleName());

    final Module module = addModule("m");

    assertSame(module, pointer.getModule());
    assertEquals("m", pointer.getModuleName());
  }

  @Test
  public void testCreateByModule() {
    final Module module = addModule("x");
    final ModulePointer pointer = getPointerManager().create(module);
    assertSame(pointer, getPointerManager().create(module));
    assertSame(pointer, getPointerManager().create("x"));
    assertSame(module, pointer.getModule());
    assertEquals("x", pointer.getModuleName());

    deleteModule(module);

    assertNull(pointer.getModule());
    assertEquals("x", pointer.getModuleName());

    final Module newModule = addModule("x");
    assertSame(pointer, getPointerManager().create(newModule));
  }

  private void deleteModule(Module module) {
    ModifiableModuleModel model = getModuleManager().getModifiableModel();
    model.disposeModule(module);
    commitModel(model);
  }

  @Test
  public void testRenameModule() throws Exception {
    final ModulePointer pointer = getPointerManager().create("abc");
    final Module module = addModule("abc");
    renameModule(module, "xyz");
    assertSame(module, pointer.getModule());
    assertEquals("xyz", pointer.getModuleName());
  }

  private void renameModule(Module module, String newName) throws ModuleWithNameAlreadyExists {
    ModifiableModuleModel model = getModuleManager().getModifiableModel();
    model.renameModule(module, newName);
    commitModel(model);
  }

  @Test
  public void testMergePointersAfterRenamingModule() throws ModuleWithNameAlreadyExists {
    ModulePointer pointer = getPointerManager().create("oldName");
    Module module = addModule("oldName");
    ModulePointer newPointer = getPointerManager().create("newName");
    renameModule(module, "newName");

    assertSame(module, pointer.getModule());
    assertEquals("newName", pointer.getModuleName());
    assertSame(module, newPointer.getModule());
    assertEquals("newName", newPointer.getModuleName());

    deleteModule(module);
    assertNull(pointer.getModule());
    assertNull(newPointer.getModule());
  }

  @Test
  public void testDisposePointerFromUncommittedModifiableModel() {
    ModulePointerManager pointerManager = getPointerManager();
    final ModulePointer pointer = pointerManager.create("xxx");

    ModifiableModuleModel modifiableModel = getModuleManager().getModifiableModel();
    Module module = modifiableModel.newModule(ProjectKt.getStateStore(projectFixture.get()).getProjectBasePath().resolve("xxx.iml"), EmptyModuleType.EMPTY_MODULE);
    assertThat(pointerManager.create(module)).isSameAs(pointer);
    assertThat(pointerManager.create("xxx")).isSameAs(pointer);

    assertThat(pointer.getModule()).isSameAs(module);
    assertThat(pointer.getModuleName()).isEqualTo("xxx");

    WriteAction.runAndWait(() -> modifiableModel.dispose());

    assertThat(pointer.getModule()).isNull();
    assertThat(pointer.getModuleName()).isEqualTo("xxx");
  }

  @Test
  public void testCreatePointerForRenamedModule() {
    ((ModulePointerManagerImpl)getPointerManager()).setRenamingScheme(Maps.newHashMap("oldName", "newName"));
    Module module = addModule("newName");
    ModulePointer pointer = getPointerManager().create("oldName");
    assertEquals("newName", pointer.getModuleName());
    assertSame(module, pointer.getModule());
  }

  @Test
  public void testUpdateRenamingSchemeOnModuleRename() throws ModuleWithNameAlreadyExists {
    ((ModulePointerManagerImpl)getPointerManager()).setRenamingScheme(Maps.newHashMap("oldName", "newName"));
    Module module = addModule("newName");
    renameModule(module, "updatedNewName");
    ModulePointer pointer = getPointerManager().create("oldName");
    assertEquals("updatedNewName", pointer.getModuleName());
    assertSame(module, pointer.getModule());
  }

  @Test
  public void testUpdateUnresolvedPointerWhenRenamingSchemeIsApplied() {
    Module module = addModule("oldName");
    ModulePointer pointer = getPointerManager().create(module);
    assertEquals("oldName", pointer.getModuleName());

    deleteModule(module);
    Module newModule = addModule("newName");

    ((ModulePointerManagerImpl)getPointerManager()).setRenamingScheme(Maps.newHashMap("oldName", "newName"));
    assertEquals("newName", pointer.getModuleName());
    assertSame(newModule, pointer.getModule());
  }

  @Test
  public void testUpdateValidPointerWhenRenamingSchemeIsApplied() {
    Module module = addModule("oldName");
    ModulePointer pointer = getPointerManager().create(module);
    assertEquals("oldName", pointer.getModuleName());

    ((ModulePointerManagerImpl)getPointerManager()).setRenamingScheme(Maps.newHashMap("oldName", "newName"));

    deleteModule(module);
    Module newModule = addModule("newName");

    assertEquals("newName", pointer.getModuleName());
    assertSame(newModule, pointer.getModule());
  }

  @Test
  public void testUpdateValidAndUnresolvedPointerWhenRenamingSchemeIsApplied() {
    Module module = addModule("oldName");
    ModulePointer pointer = getPointerManager().create(module);
    assertEquals("oldName", pointer.getModuleName());
    ModulePointer newPointer = getPointerManager().create("newName");

    ((ModulePointerManagerImpl)getPointerManager()).setRenamingScheme(Maps.newHashMap("oldName", "newName"));

    deleteModule(module);
    Module newModule = addModule("newName");

    assertEquals("newName", pointer.getModuleName());
    assertSame(newModule, pointer.getModule());
    assertEquals("newName", newPointer.getModuleName());
    assertSame(newModule, newPointer.getModule());
  }

  private ModuleManager getModuleManager() {
    return ModuleManager.getInstance(projectFixture.get());
  }

  private Module addModule(final String name) {
    final ModifiableModuleModel model = getModuleManager().getModifiableModel();
    final Module module = model.newModule(ProjectKt.getStateStore(projectFixture.get()).getProjectBasePath().resolve(name + ".iml"), EmptyModuleType.EMPTY_MODULE);
    commitModel(model);
    return module;
  }

  private static void commitModel(final ModifiableModuleModel model) {
    WriteAction.runAndWait(() -> model.commit());
  }

  private ModulePointerManager getPointerManager() {
    return ModulePointerManager.getInstance(projectFixture.get());
  }
}
