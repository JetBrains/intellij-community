// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.openapi.roots.impl

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.module.Module
import com.intellij.openapi.roots.DependencyScope
import com.intellij.openapi.roots.JdkOrderEntry
import com.intellij.openapi.roots.LibraryOrderEntry
import com.intellij.openapi.roots.ModuleOrderEntry
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.roots.ModuleSourceOrderEntry
import com.intellij.openapi.roots.OrderEntry
import com.intellij.openapi.roots.OrderRootType
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.roots.ProjectRootManager
import com.intellij.openapi.roots.impl.libraries.LibraryEx
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.addApplicationLevelLibrary
import com.intellij.testFramework.addModuleLevelLibrary
import com.intellij.testFramework.addProjectLevelLibrary
import com.intellij.testFramework.addSdk
import com.intellij.testFramework.createModule
import com.intellij.testFramework.junit5.RunInEdt
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.vfsDeletedTempPathFixture
import com.intellij.testFramework.newVirtualDirectory
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource

@TestApplication
@RunInEdt(writeIntent = true)
class OrderEntryGraphTest {
  private val projectDirFixture = vfsDeletedTempPathFixture()
  private val projectFixture = projectFixture(projectDirFixture, openAfterCreation = true)
  private val project by projectFixture
  private val projectDir by projectDirFixture

  @TestDisposable
  lateinit var disposable: Disposable

  private val fileIndex
    get() = ProjectFileIndex.getInstance(project)

  @Test
  fun `module content`() {
    val module = project.createModule()
    val moduleDir = projectDir.newVirtualDirectory("module")
    val srcDir = projectDir.newVirtualDirectory("module/src")
    val excludedDir = projectDir.newVirtualDirectory("module/excluded")
    val excludedUnderSrcDir = projectDir.newVirtualDirectory("module/src/excluded")
    PsiTestUtil.addContentRoot(module, moduleDir)
    PsiTestUtil.addSourceRoot(module, srcDir)
    PsiTestUtil.addExcludedRoot(module, excludedDir)
    PsiTestUtil.addExcludedRoot(module, excludedUnderSrcDir)
    assertNoOrderEntries(moduleDir)
    assertModuleSourceEntryOnly(srcDir, module)
    assertNoOrderEntries(excludedDir)
    assertNoOrderEntries(excludedUnderSrcDir)

    PsiTestUtil.removeExcludedRoot(module, excludedUnderSrcDir)
    assertModuleSourceEntryOnly(excludedUnderSrcDir, module)
    
    PsiTestUtil.removeSourceRoot(module, srcDir)
    assertNoOrderEntries(srcDir)
  }

  @Test
  fun `dependency on module`() {
    val utilModule = project.createModule("util")
    val utilSrcDir = projectDir.newVirtualDirectory("util/src")
    PsiTestUtil.addSourceContentToRoots(utilModule, utilSrcDir)
    val app1Module = project.createModule("app1")
    ModuleRootModificationUtil.addDependency(app1Module, utilModule)
    val app2Module = project.createModule("app2")
    ModuleRootModificationUtil.addDependency(app2Module, utilModule, DependencyScope.COMPILE, true)
    val testModule = project.createModule("test")
    ModuleRootModificationUtil.addDependency(testModule, utilModule, DependencyScope.TEST, false)
    val runtimeModule = project.createModule("runtime")
    ModuleRootModificationUtil.addDependency(runtimeModule, utilModule, DependencyScope.RUNTIME, false)
    val ext1Module = project.createModule("ext1")
    ModuleRootModificationUtil.addDependency(ext1Module, app1Module)
    val ext2Module = project.createModule("ext2")
    ModuleRootModificationUtil.addDependency(ext2Module, app2Module)
    
    val orderEntries = assertIncludesModuleSourceEntry(utilSrcDir, utilModule)
    assertThat(orderEntries.filterNot { it is ModuleOrderEntry }).isEmpty()
    assertFromModules(orderEntries, app1Module, app2Module, testModule, runtimeModule, ext2Module)
  }

  enum class LibraryLevel { PROJECT, APPLICATION } 
  
  @ParameterizedTest
  @EnumSource(LibraryLevel::class)
  fun `dependency on library`(level: LibraryLevel) {
    val classesDir = projectDir.newVirtualDirectory("lib/classes")
    val sourceDir = projectDir.newVirtualDirectory("lib/src")
    val docDir = projectDir.newVirtualDirectory("lib/doc")
    val excludedDir = projectDir.newVirtualDirectory("lib/classes/excluded")
    fun setupLibrary(model: LibraryEx.ModifiableModelEx) {
      model.addRoot(classesDir, OrderRootType.CLASSES)
      model.addRoot(sourceDir, OrderRootType.SOURCES)
      model.addRoot(docDir, OrderRootType.DOCUMENTATION)
      model.addExcludedRoot(excludedDir.url)
    }
    
    val library = when (level) {
      LibraryLevel.PROJECT -> project.addProjectLevelLibrary("lib", ::setupLibrary)
      LibraryLevel.APPLICATION -> project.addApplicationLevelLibrary("lib", disposable, ::setupLibrary)
    }
    
    val app1Module = project.createModule("app1")
    ModuleRootModificationUtil.addDependency(app1Module, library)
    val app2Module = project.createModule("app2")
    ModuleRootModificationUtil.addDependency(app2Module, library, DependencyScope.COMPILE, true)
    val testModule = project.createModule("test")
    ModuleRootModificationUtil.addDependency(testModule, library, DependencyScope.TEST, false)
    val runtimeModule = project.createModule("runtime")
    ModuleRootModificationUtil.addDependency(runtimeModule, library, DependencyScope.RUNTIME, false)
    val ext1Module = project.createModule("ext1")
    ModuleRootModificationUtil.addDependency(ext1Module, app1Module)
    val ext2Module = project.createModule("ext2")
    ModuleRootModificationUtil.addDependency(ext2Module, app2Module)

    assertNoOrderEntries(excludedDir)
    assertNoOrderEntries(docDir)
    val entriesForClasses = fileIndex.getOrderEntriesForFile(classesDir)
    assertEquals(entriesForClasses, fileIndex.getOrderEntriesForFile(sourceDir))
    assertEquals(ext2Module, (entriesForClasses.filterNot { it is LibraryOrderEntry }.single() as ModuleOrderEntry).ownerModule)
    assertFromModules(entriesForClasses, app1Module, app2Module, testModule, runtimeModule, ext2Module)
  }

  @Test
  fun `dependency on module-level library`() {
    val module = project.createModule("module")
    val classesDir = projectDir.newVirtualDirectory("lib/classes")
    val sourceDir = projectDir.newVirtualDirectory("lib/src")
    val docDir = projectDir.newVirtualDirectory("lib/doc")
    val excludedDir = projectDir.newVirtualDirectory("lib/classes/excluded")
    val library = module.addModuleLevelLibrary("lib") { model ->
      model.addRoot(classesDir, OrderRootType.CLASSES)
      model.addRoot(sourceDir, OrderRootType.SOURCES)
      model.addRoot(docDir, OrderRootType.DOCUMENTATION)
      model.addExcludedRoot(excludedDir.url)
    }
    
    val testLibraryRoot = projectDir.newVirtualDirectory("test-lib")
    val testLibrary = module.addModuleLevelLibrary("test-lib") {
      it.addRoot(testLibraryRoot, OrderRootType.CLASSES)
    }
    
    val runtimeLibraryRoot = projectDir.newVirtualDirectory("runtime-lib")
    val runtimeLibrary = module.addModuleLevelLibrary("runtime-lib") {
      it.addRoot(runtimeLibraryRoot, OrderRootType.CLASSES)
    }

    val exportedLibraryRoot = projectDir.newVirtualDirectory("exported-lib")
    val exportedLibrary = module.addModuleLevelLibrary("exported-lib") {
      it.addRoot(exportedLibraryRoot, OrderRootType.CLASSES)
    }

    ModuleRootModificationUtil.modifyModel(module) { model ->
      model.findLibraryOrderEntry(testLibrary)!!.scope = DependencyScope.TEST
      model.findLibraryOrderEntry(runtimeLibrary)!!.scope = DependencyScope.RUNTIME
      model.findLibraryOrderEntry(exportedLibrary)!!.isExported = true
      true
    }

    val depModule = project.createModule("dep")
    ModuleRootModificationUtil.addDependency(depModule, module)
    
    assertNoOrderEntries(excludedDir)
    assertNoOrderEntries(docDir)
    val entriesForClasses = fileIndex.getOrderEntriesForFile(classesDir)
    assertEquals(library, (entriesForClasses.single() as LibraryOrderEntry).library)
    assertEquals(entriesForClasses, fileIndex.getOrderEntriesForFile(sourceDir))
    
    val entriesForTest = fileIndex.getOrderEntriesForFile(testLibraryRoot)
    assertEquals("test-lib", (entriesForTest.single() as LibraryOrderEntry).libraryName)
    
    val entriesForRuntime = fileIndex.getOrderEntriesForFile(runtimeLibraryRoot)
    assertEquals("runtime-lib", (entriesForRuntime.single() as LibraryOrderEntry).libraryName)
    
    val entriesForExported = fileIndex.getOrderEntriesForFile(exportedLibraryRoot).sortedBy(OrderEntry::toString)
    assertThat(entriesForExported).hasSize(2)
    val (libraryEntry, moduleEntry) = entriesForExported
    assertEquals(depModule, (moduleEntry as ModuleOrderEntry).ownerModule)
    assertEquals("exported-lib", (libraryEntry as LibraryOrderEntry).libraryName)
  }

  @Test
  fun `dependency on sdk`() {
    val classesDir = projectDir.newVirtualDirectory("sdk/classes")
    val sourceDir = projectDir.newVirtualDirectory("sdk/src")
    val docDir = projectDir.newVirtualDirectory("sdk/doc")

    val sdk = project.addSdk(disposable = disposable) {
      it.addRoot(classesDir, OrderRootType.CLASSES)
      it.addRoot(sourceDir, OrderRootType.SOURCES)
      it.addRoot(docDir, OrderRootType.DOCUMENTATION)
    }

    val module1 = project.createModule("module1")
    ModuleRootModificationUtil.setModuleSdk(module1, sdk)
    val module2 = project.createModule("module2")
    ModuleRootModificationUtil.setModuleSdk(module2, sdk)

    assertNoOrderEntries(docDir)
    val entriesForClasses = fileIndex.getOrderEntriesForFile(classesDir)
    assertEquals(entriesForClasses, fileIndex.getOrderEntriesForFile(sourceDir))
    assertThat(entriesForClasses.filterNot { it is JdkOrderEntry }).isEmpty()
    assertFromModules(entriesForClasses, module1, module2)
  }
  
  @Test
  fun `inherited sdk`() {
    val classesDir = projectDir.newVirtualDirectory("sdk/classes")
    val sdk = project.addSdk(disposable = disposable) {
      it.addRoot(classesDir, OrderRootType.CLASSES)
    }

    runWriteAction {  ProjectRootManager.getInstance(project).projectSdk = sdk }
    assertNoOrderEntries(classesDir)
    
    val module = project.createModule("module")
    ModuleRootModificationUtil.setSdkInherited(module)
    val entriesForClasses = fileIndex.getOrderEntriesForFile(classesDir)
    assertThat(entriesForClasses.filterNot { it is JdkOrderEntry }).isEmpty()
    assertFromModules(entriesForClasses, module)
  }

  @Test
  fun `library root under module root`() {
    val module = project.createModule()
    val moduleRoot = projectDir.newVirtualDirectory("module")
    PsiTestUtil.addSourceContentToRoots(module, moduleRoot)
    val libraryClasses = projectDir.newVirtualDirectory("module/lib/classes")
    val librarySource = projectDir.newVirtualDirectory("module/lib/source")
    val library = module.addModuleLevelLibrary("lib") {
      it.addRoot(libraryClasses, OrderRootType.CLASSES)
      it.addRoot(librarySource, OrderRootType.SOURCES)
    }
    assertModuleSourceEntryOnly(moduleRoot, module)
    assertEquals(library, (assertIncludesModuleSourceEntry(librarySource, module).single() as LibraryOrderEntry).library)
    assertEquals(library, (fileIndex.getOrderEntriesForFile(libraryClasses).single() as LibraryOrderEntry).library)
  }
  
  @Test
  fun `module root under library root`() {
    val libraryClasses = projectDir.newVirtualDirectory("lib/classes")
    val librarySource = projectDir.newVirtualDirectory("lib/source")
    val library = project.createModule("lib-module").addModuleLevelLibrary("lib") {
      it.addRoot(libraryClasses, OrderRootType.CLASSES)
      it.addRoot(librarySource, OrderRootType.SOURCES)
    }
    
    val module = project.createModule()
    val moduleRoot1 = projectDir.newVirtualDirectory("lib/classes/module")
    val moduleRoot2 = projectDir.newVirtualDirectory("lib/source/module")
    PsiTestUtil.addSourceContentToRoots(module, moduleRoot1)
    PsiTestUtil.addSourceContentToRoots(module, moduleRoot2)
    
    assertModuleSourceEntryOnly(moduleRoot1, module)
    val orderEntries = assertIncludesModuleSourceEntry(moduleRoot2, module)
    assertEquals(library, (orderEntries.single() as LibraryOrderEntry).library)
    assertEquals(library, (fileIndex.getOrderEntriesForFile(librarySource).single() as LibraryOrderEntry).library)
    assertEquals(library, (fileIndex.getOrderEntriesForFile(libraryClasses).single() as LibraryOrderEntry).library)
  }
  
  @Test
  fun `same directory as module root and library root`() {
    val libraryClasses = projectDir.newVirtualDirectory("classes")
    val librarySource = projectDir.newVirtualDirectory("source")
    val library = project.createModule("lib-module").addModuleLevelLibrary("lib") {
      it.addRoot(libraryClasses, OrderRootType.CLASSES)
      it.addRoot(librarySource, OrderRootType.SOURCES)
    }
    
    val module = project.createModule()
    PsiTestUtil.addSourceContentToRoots(module, libraryClasses)
    PsiTestUtil.addSourceContentToRoots(module, librarySource)

    assertEquals(library, (assertIncludesModuleSourceEntry(librarySource, module).single() as LibraryOrderEntry).library)
    assertModuleSourceEntryOnly(libraryClasses, module)
  }

  private fun assertModuleSourceEntryOnly(file: VirtualFile, module: Module) {
    val otherEntries = assertIncludesModuleSourceEntry(file, module)
    assertThat(otherEntries).isEmpty()
  }
  
  private fun assertIncludesModuleSourceEntry(file: VirtualFile, module: Module): List<OrderEntry> {
    val orderEntries = fileIndex.getOrderEntriesForFile(file)
    val sourceEntries = orderEntries.filterIsInstance<ModuleSourceOrderEntry>()
    assertThat(sourceEntries).hasSize(1)
    assertEquals(module, sourceEntries[0].rootModel.module)
    return orderEntries.filterNot { it is ModuleSourceOrderEntry }
  }

  private fun assertNoOrderEntries(file: VirtualFile) {
    assertThat(fileIndex.getOrderEntriesForFile(file)).isEmpty()
  }

  private fun assertFromModules(entries: List<OrderEntry>, vararg modules: Module) {
    assertThat(entries.map { it.ownerModule }).containsExactlyInAnyOrder(*modules)
  }
}