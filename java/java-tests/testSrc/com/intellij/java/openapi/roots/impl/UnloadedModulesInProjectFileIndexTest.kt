// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.openapi.roots.impl

import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.roots.DependencyScope
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.roots.OrderRootType
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.roots.impl.DirectoryIndex
import com.intellij.openapi.roots.impl.ProjectFileIndexScopes.IN_LIBRARY
import com.intellij.openapi.roots.impl.ProjectFileIndexScopes.NOT_IN_PROJECT
import com.intellij.openapi.roots.impl.ProjectFileIndexScopes.assertInModule
import com.intellij.openapi.roots.impl.ProjectFileIndexScopes.assertInUnloadedModule
import com.intellij.openapi.roots.impl.ProjectFileIndexScopes.assertScope
import com.intellij.testFramework.addModuleLevelLibrary
import com.intellij.testFramework.addProjectLevelLibrary
import com.intellij.testFramework.createModule
import com.intellij.testFramework.junit5.RunInEdt
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.vfsDeletedTempPathFixture
import com.intellij.testFramework.newVirtualDirectory
import com.intellij.testFramework.newVirtualFile
import com.intellij.testFramework.setUnloadedModules
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

@TestApplication
@RunInEdt(writeIntent = true)
class UnloadedModulesInProjectFileIndexTest {
  private val projectDirFixture = vfsDeletedTempPathFixture()
  private val projectFixture = projectFixture(projectDirFixture, openAfterCreation = true)
  private val project by projectFixture
  private val projectDir by projectDirFixture

  private val fileIndex
    get() = ProjectFileIndex.getInstance(project)

  @Test
  fun `unload module`() {
    val unloadedModule = project.createModule("unloaded")
    val contentRoot = projectDir.newVirtualDirectory("content")
    ModuleRootModificationUtil.addContentRoot(unloadedModule, contentRoot.path)
    val file = projectDir.newVirtualFile("content/a.txt")
    fileIndex.assertInModule(file, unloadedModule, contentRoot)
    assertNull(fileIndex.getUnloadedModuleNameForFile(file))

    project.setUnloadedModules("unloaded")

    fileIndex.assertInUnloadedModule(file, "unloaded", contentRoot)
    fileIndex.assertInUnloadedModule(contentRoot, "unloaded", contentRoot)

    project.setUnloadedModules()
    fileIndex.assertInModule(file, ModuleManager.getInstance(project).findModuleByName("unloaded")!!, contentRoot)
  }

  @Test
  fun `dependent unloaded modules`() {
    val unloadedModule = project.createModule("unloaded")
    val main = project.createModule("main")
    val util = project.createModule("util")
    val common = project.createModule("common")
    ModuleRootModificationUtil.addDependency(unloadedModule, main)
    ModuleRootModificationUtil.addDependency(main, util)
    ModuleRootModificationUtil.addDependency(main, common, DependencyScope.COMPILE, true)

    project.setUnloadedModules("unloaded")

    assertThat(getDependentUnloadedModules(main)).containsExactlyInAnyOrder("unloaded")
    assertThat(getDependentUnloadedModules(util)).isEmpty()
    assertThat(getDependentUnloadedModules(common)).containsExactlyInAnyOrder("unloaded")

    project.setUnloadedModules()
    assertThat(getDependentUnloadedModules(main)).isEmpty()
    assertThat(getDependentUnloadedModules(common)).isEmpty()
  }

  private fun getDependentUnloadedModules(main: Module): Set<String> {
    return DirectoryIndex.getInstance(project).getDependentUnloadedModules(main)
  }

  @Test
  fun `module-level library in unloaded module`() {
    val unloaded = project.createModule("unloaded")
    val libraryRoot = projectDir.newVirtualDirectory("lib")
    unloaded.addModuleLevelLibrary("lib") {
      it.addRoot(libraryRoot, OrderRootType.CLASSES)
    }
    fileIndex.assertScope(libraryRoot, IN_LIBRARY)

    project.setUnloadedModules("unloaded")
    fileIndex.assertScope(libraryRoot, NOT_IN_PROJECT)

    project.setUnloadedModules()
    fileIndex.assertScope(libraryRoot, IN_LIBRARY)
  }

  @Test
  fun `project-level library in unloaded module`() {
    val unloaded = project.createModule("unloaded")
    val libraryRoot = projectDir.newVirtualDirectory("lib")
    val library = project.addProjectLevelLibrary("lib") {
      it.addRoot(libraryRoot, OrderRootType.CLASSES)
    }
    ModuleRootModificationUtil.addDependency(unloaded, library)
    fileIndex.assertScope(libraryRoot, IN_LIBRARY)

    project.setUnloadedModules("unloaded")
    fileIndex.assertScope(libraryRoot, NOT_IN_PROJECT)

    project.setUnloadedModules()
    fileIndex.assertScope(libraryRoot, IN_LIBRARY)
  }
}