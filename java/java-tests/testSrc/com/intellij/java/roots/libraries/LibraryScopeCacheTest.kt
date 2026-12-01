// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.roots.libraries

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.runWriteActionAndWait
import com.intellij.openapi.roots.DependencyScope
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.roots.OrderRootType
import com.intellij.openapi.roots.ProjectRootManager
import com.intellij.openapi.roots.impl.LibraryScopeCache
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.testFramework.addModuleLevelLibrary
import com.intellij.testFramework.addProjectLevelLibrary
import com.intellij.testFramework.addSdk
import com.intellij.testFramework.addSourceRoot
import com.intellij.testFramework.createModule
import com.intellij.testFramework.junit5.RunInEdt
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.testFramework.junit5.fixture.vfsDeletedTempPathFixture
import com.intellij.testFramework.newVirtualDirectory
import com.intellij.testFramework.newVirtualFile
import org.jetbrains.jps.model.java.JavaSourceRootType
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import kotlin.io.path.createDirectory
import kotlin.io.path.createFile

@TestApplication
@RunInEdt(writeIntent = true)
class LibraryScopeCacheTest {
  private val projectDirFixture = vfsDeletedTempPathFixture()
  private val projectFixture = projectFixture(projectDirFixture, openAfterCreation = true)
  private val project by projectFixture
  private val projectDir by projectDirFixture

  @TestDisposable
  lateinit var disposable: Disposable

  private val sdkDir = tempPathFixture()


  @Test
  fun `library used in single module`() {
    val libraryScopeCache = LibraryScopeCache.getInstance(project)
    val module = project.createModule("moduleA")
    val moduleB = project.createModule("moduleB")
    val libraryRoot = projectDir.newVirtualDirectory("lib")
    val libraryFile = projectDir.newVirtualFile("lib/Lib.class")
    val library = project.addProjectLevelLibrary("testLib") {
      it.addRoot(libraryRoot, OrderRootType.CLASSES)
    }
    ModuleRootModificationUtil.addDependency(module, library)

    val moduleSourceRoot = module.addSourceRoot("src", JavaSourceRootType.SOURCE)
    val moduleBSourceRoot = moduleB.addSourceRoot("src", JavaSourceRootType.SOURCE)

    val scope = libraryScopeCache.getLibraryScope(libraryRoot)

    assertTrue(scope.contains(libraryFile), "Library scope should contain library files")
    assertTrue(scope.contains(moduleSourceRoot), "Library scope should contain module source that uses the library")
    assertFalse(scope.contains(moduleBSourceRoot), "Library scope should NOT contain module that doesn't use the library")
  }

  @Test
  fun `library used in two modules with compile scope`() {
    val libraryScopeCache = LibraryScopeCache.getInstance(project)
    val moduleA = project.createModule("moduleA")
    val moduleB = project.createModule("moduleB")
    val moduleC = project.createModule("moduleC")

    val libraryRoot = projectDir.newVirtualDirectory("lib")
    val library = project.addProjectLevelLibrary("sharedLib") {
      it.addRoot(libraryRoot, OrderRootType.CLASSES)
    }

    ModuleRootModificationUtil.addDependency(moduleA, library, DependencyScope.COMPILE, false)
    ModuleRootModificationUtil.addDependency(moduleB, library, DependencyScope.COMPILE, false)

    val sourceRootA = moduleA.addSourceRoot("src", JavaSourceRootType.SOURCE)
    val sourceRootB = moduleB.addSourceRoot("src", JavaSourceRootType.SOURCE)
    val sourceRootC = moduleC.addSourceRoot("src", JavaSourceRootType.SOURCE)

    val scope = libraryScopeCache.getLibraryScope(libraryRoot)

    assertTrue(scope.contains(sourceRootA), "Library scope should contain moduleA sources")
    assertTrue(scope.contains(sourceRootB), "Library scope should contain moduleB sources")
    assertFalse(scope.contains(sourceRootC), "Library scope should NOT contain moduleC which doesn't use the library")
  }

  @Test
  fun `library with test scope`() {
    val libraryScopeCache = LibraryScopeCache.getInstance(project)
    val module = project.createModule("moduleA")

    val libraryRoot = projectDir.newVirtualDirectory("testLib")
    val library = project.addProjectLevelLibrary("testScopeLib") {
      it.addRoot(libraryRoot, OrderRootType.CLASSES)
    }

    ModuleRootModificationUtil.addDependency(module, library, DependencyScope.TEST, false)

    val sourceRoot = module.addSourceRoot("src", JavaSourceRootType.SOURCE)

    val scope = libraryScopeCache.getLibraryScope(libraryRoot)

    assertTrue(scope.contains(sourceRoot), "Library scope should contain module sources even for TEST scope library")
  }

  @Test
  fun `libraries only scope contains only library files`() {
    val libraryScopeCache = LibraryScopeCache.getInstance(project)
    val module = project.createModule("moduleA")

    val libraryRoot = projectDir.newVirtualDirectory("lib")
    val libraryFile = projectDir.newVirtualFile("lib/Lib.class")
    val library = project.addProjectLevelLibrary("onlyLib") {
      it.addRoot(libraryRoot, OrderRootType.CLASSES)
    }
    ModuleRootModificationUtil.addDependency(module, library)

    module.addSourceRoot("src", JavaSourceRootType.SOURCE)
    val sourceFile = projectDir.newVirtualFile("moduleA/src/Main.java")

    val librariesOnlyScope = libraryScopeCache.librariesOnlyScope

    assertTrue(librariesOnlyScope.contains(libraryFile), "Libraries only scope should contain library files")
    assertFalse(librariesOnlyScope.contains(sourceFile), "Libraries only scope should NOT contain module source files")
  }

  @Test
  fun `library scope with sources`() {
    val libraryScopeCache = LibraryScopeCache.getInstance(project)
    val module = project.createModule("moduleA")

    val libraryClassesRoot = projectDir.newVirtualDirectory("lib/classes")
    val librarySourcesRoot = projectDir.newVirtualDirectory("lib/sources")
    val library = project.addProjectLevelLibrary("libWithSources") {
      it.addRoot(libraryClassesRoot, OrderRootType.CLASSES)
      it.addRoot(librarySourcesRoot, OrderRootType.SOURCES)
    }
    ModuleRootModificationUtil.addDependency(module, library)

    val scope = libraryScopeCache.getLibraryScope(libraryClassesRoot)

    assertTrue(scope.contains(libraryClassesRoot), "Library scope should contain library classes")
  }

  @Test
  fun `multiple modules with different dependency scopes on same library`() {
    val libraryScopeCache = LibraryScopeCache.getInstance(project)
    val moduleA = project.createModule("moduleA")
    val moduleB = project.createModule("moduleB")
    val moduleC = project.createModule("moduleC")

    val libraryRoot = projectDir.newVirtualDirectory("lib")
    val library = project.addProjectLevelLibrary("multiScopeLib") {
      it.addRoot(libraryRoot, OrderRootType.CLASSES)
    }

    ModuleRootModificationUtil.addDependency(moduleA, library, DependencyScope.COMPILE, false)
    ModuleRootModificationUtil.addDependency(moduleB, library, DependencyScope.TEST, false)
    ModuleRootModificationUtil.addDependency(moduleC, library, DependencyScope.PROVIDED, false)

    val sourceRootA = moduleA.addSourceRoot("src", JavaSourceRootType.SOURCE)
    val sourceRootB = moduleB.addSourceRoot("src", JavaSourceRootType.SOURCE)
    val sourceRootC = moduleC.addSourceRoot("src", JavaSourceRootType.SOURCE)

    val scope = libraryScopeCache.getLibraryScope(libraryRoot)

    assertTrue(scope.contains(sourceRootA), "Library scope should contain moduleA sources (COMPILE)")
    assertTrue(scope.contains(sourceRootB), "Library scope should contain moduleB sources (TEST)")
    assertTrue(scope.contains(sourceRootC), "Library scope should contain moduleC sources (PROVIDED)")
  }

  @Test
  fun `library use scope includes dependent modules transitively`() {
    val libraryScopeCache = LibraryScopeCache.getInstance(project)
    val moduleA = project.createModule("moduleA")
    val moduleB = project.createModule("moduleB")
    val moduleC = project.createModule("moduleC")
    val moduleD = project.createModule("moduleD")

    val libraryRoot = projectDir.newVirtualDirectory("lib")
    val library = project.addProjectLevelLibrary("chainLib") {
      it.addRoot(libraryRoot, OrderRootType.CLASSES)
    }

    ModuleRootModificationUtil.addDependency(moduleC, library, DependencyScope.COMPILE, true)
    ModuleRootModificationUtil.addDependency(moduleB, moduleC, DependencyScope.COMPILE, true)
    ModuleRootModificationUtil.addDependency(moduleA, moduleB, DependencyScope.COMPILE, false)

    val sourceRootA = moduleA.addSourceRoot("src", JavaSourceRootType.SOURCE)
    val sourceRootB = moduleB.addSourceRoot("src", JavaSourceRootType.SOURCE)
    val sourceRootC = moduleC.addSourceRoot("src", JavaSourceRootType.SOURCE)
    val sourceRootD = moduleD.addSourceRoot("src", JavaSourceRootType.SOURCE)

    val useScope = libraryScopeCache.getLibraryUseScope(libraryRoot)

    assertTrue(useScope.contains(sourceRootC), "Library use scope should contain moduleC (direct dependency)")
    assertTrue(useScope.contains(sourceRootB), "Library use scope should contain moduleB (via exported from moduleC)")
    assertTrue(useScope.contains(sourceRootA), "Library use scope should contain moduleA (via exported chain)")
    assertFalse(useScope.contains(sourceRootD), "Library use scope should NOT contain moduleD (not in dependency chain)")
  }

  @Test
  fun `module level library scope`() {
    val libraryScopeCache = LibraryScopeCache.getInstance(project)
    val module = project.createModule("moduleA")
    val moduleB = project.createModule("moduleB")

    val libraryRoot = projectDir.newVirtualDirectory("moduleLib")
    module.addModuleLevelLibrary("moduleLevelLib") {
      it.addRoot(libraryRoot, OrderRootType.CLASSES)
    }

    val sourceRoot = module.addSourceRoot("src", JavaSourceRootType.SOURCE)
    val moduleBSourceRoot = moduleB.addSourceRoot("src", JavaSourceRootType.SOURCE)
    val scope = libraryScopeCache.getLibraryScope(libraryRoot)
    assertTrue(scope.contains(sourceRoot), "Module-level library scope should contain the module's sources")
    assertFalse(scope.contains(moduleBSourceRoot), "Module-level library scope should NOT contain other module's sources")
  }

  @ParameterizedTest
  @EnumSource(DependencyScope::class)
  fun `library use scope with exported library and exported module dependency`(scope: DependencyScope) {
    val libraryScopeCache = LibraryScopeCache.getInstance(project)
    val moduleA = project.createModule("moduleA")
    val moduleB = project.createModule("moduleB")
    val moduleC = project.createModule("moduleC")
    val moduleD = project.createModule("moduleD")

    val libraryRoot = projectDir.newVirtualDirectory("lib")
    val library = project.addProjectLevelLibrary("chainLib") {
      it.addRoot(libraryRoot, OrderRootType.CLASSES)
    }

    ModuleRootModificationUtil.addDependency(moduleC, library, scope, true)
    ModuleRootModificationUtil.addDependency(moduleB, moduleC, scope, true)
    ModuleRootModificationUtil.addDependency(moduleA, moduleB, scope, false)

    val sourceRootA = moduleA.addSourceRoot("src", JavaSourceRootType.SOURCE)
    val sourceRootB = moduleB.addSourceRoot("src", JavaSourceRootType.SOURCE)
    val sourceRootC = moduleC.addSourceRoot("src", JavaSourceRootType.SOURCE)
    val sourceRootD = moduleD.addSourceRoot("src", JavaSourceRootType.SOURCE)

    val useScope = libraryScopeCache.getLibraryUseScope(libraryRoot)

    assertTrue(useScope.contains(sourceRootC), "Library use scope should contain moduleC (direct dependency)")
    assertTrue(useScope.contains(sourceRootB), "Library use scope should contain moduleB (depends on moduleC)")
    assertTrue(useScope.contains(sourceRootA), "Library use scope should contain moduleA (depends on moduleB)")
    assertFalse(useScope.contains(sourceRootD), "Library use scope should NOT contain moduleD (not in dependency chain)")
  }

  @ParameterizedTest
  @EnumSource(DependencyScope::class)
  fun `library use scope with exported library and non-exported module dependency`(scope: DependencyScope) {
    val libraryScopeCache = LibraryScopeCache.getInstance(project)
    val moduleA = project.createModule("moduleA")
    val moduleB = project.createModule("moduleB")
    val moduleC = project.createModule("moduleC")
    val moduleD = project.createModule("moduleD")

    val libraryRoot = projectDir.newVirtualDirectory("lib")
    val library = project.addProjectLevelLibrary("chainLib") {
      it.addRoot(libraryRoot, OrderRootType.CLASSES)
    }

    ModuleRootModificationUtil.addDependency(moduleC, library, scope, true)
    ModuleRootModificationUtil.addDependency(moduleB, moduleC, scope, false)
    ModuleRootModificationUtil.addDependency(moduleA, moduleB, scope, false)

    val sourceRootA = moduleA.addSourceRoot("src", JavaSourceRootType.SOURCE)
    val sourceRootB = moduleB.addSourceRoot("src", JavaSourceRootType.SOURCE)
    val sourceRootC = moduleC.addSourceRoot("src", JavaSourceRootType.SOURCE)
    val sourceRootD = moduleD.addSourceRoot("src", JavaSourceRootType.SOURCE)

    val useScope = libraryScopeCache.getLibraryUseScope(libraryRoot)

    assertTrue(useScope.contains(sourceRootC), "Library use scope should contain moduleC (direct dependency)")
    assertTrue(useScope.contains(sourceRootB), "Library use scope should contain moduleB (depends on moduleC)")
    assertTrue(useScope.contains(sourceRootA), "Library use scope should contain moduleA (depends on moduleB)")
    assertFalse(useScope.contains(sourceRootD), "Library use scope should NOT contain moduleD (not in dependency chain)")
  }

  @ParameterizedTest
  @EnumSource(DependencyScope::class)
  fun `library use scope with non-exported library and exported module dependency`(scope: DependencyScope) {
    val libraryScopeCache = LibraryScopeCache.getInstance(project)
    val moduleA = project.createModule("moduleA")
    val moduleB = project.createModule("moduleB")
    val moduleC = project.createModule("moduleC")
    val moduleD = project.createModule("moduleD")

    val libraryRoot = projectDir.newVirtualDirectory("lib")
    val library = project.addProjectLevelLibrary("chainLib") {
      it.addRoot(libraryRoot, OrderRootType.CLASSES)
    }

    ModuleRootModificationUtil.addDependency(moduleC, library, scope, false)
    ModuleRootModificationUtil.addDependency(moduleB, moduleC, scope, true)
    ModuleRootModificationUtil.addDependency(moduleA, moduleB, scope, false)

    val sourceRootA = moduleA.addSourceRoot("src", JavaSourceRootType.SOURCE)
    val sourceRootB = moduleB.addSourceRoot("src", JavaSourceRootType.SOURCE)
    val sourceRootC = moduleC.addSourceRoot("src", JavaSourceRootType.SOURCE)
    val sourceRootD = moduleD.addSourceRoot("src", JavaSourceRootType.SOURCE)

    val useScope = libraryScopeCache.getLibraryUseScope(libraryRoot)

    assertTrue(useScope.contains(sourceRootC), "Library use scope should contain moduleC (direct dependency)")
    assertTrue(useScope.contains(sourceRootB), "Library use scope should contain moduleB (depends on moduleC)")
    assertTrue(useScope.contains(sourceRootA), "Library use scope should contain moduleA (depends on moduleB)")
    assertFalse(useScope.contains(sourceRootD), "Library use scope should NOT contain moduleD (not in dependency chain)")
  }

  @ParameterizedTest
  @EnumSource(DependencyScope::class)
  fun `library use scope with non-exported library and non-exported module dependency`(scope: DependencyScope) {
    val libraryScopeCache = LibraryScopeCache.getInstance(project)
    val moduleA = project.createModule("moduleA")
    val moduleB = project.createModule("moduleB")
    val moduleC = project.createModule("moduleC")
    val moduleD = project.createModule("moduleD")

    val libraryRoot = projectDir.newVirtualDirectory("lib")
    val library = project.addProjectLevelLibrary("chainLib") {
      it.addRoot(libraryRoot, OrderRootType.CLASSES)
    }

    ModuleRootModificationUtil.addDependency(moduleC, library, scope, false)
    ModuleRootModificationUtil.addDependency(moduleB, moduleC, scope, false)
    ModuleRootModificationUtil.addDependency(moduleA, moduleB, scope, false)

    val sourceRootA = moduleA.addSourceRoot("src", JavaSourceRootType.SOURCE)
    val sourceRootB = moduleB.addSourceRoot("src", JavaSourceRootType.SOURCE)
    val sourceRootC = moduleC.addSourceRoot("src", JavaSourceRootType.SOURCE)
    val sourceRootD = moduleD.addSourceRoot("src", JavaSourceRootType.SOURCE)

    val useScope = libraryScopeCache.getLibraryUseScope(libraryRoot)

    assertTrue(useScope.contains(sourceRootC), "Library use scope should contain moduleC (direct dependency)")
    assertTrue(useScope.contains(sourceRootB), "Library use scope should contain moduleB (depends on moduleC)")
    assertFalse(useScope.contains(sourceRootA), "Library use scope should not contain moduleA")
    assertFalse(useScope.contains(sourceRootD), "Library use scope should NOT contain moduleD (not in dependency chain)")
  }

  @ParameterizedTest
  @EnumSource(DependencyScope::class)
  fun `library scope with exported library and exported module dependency`(scope: DependencyScope) {
    val libraryScopeCache = LibraryScopeCache.getInstance(project)
    val moduleA = project.createModule("moduleA")
    val moduleB = project.createModule("moduleB")
    val moduleC = project.createModule("moduleC")
    val moduleD = project.createModule("moduleD")

    val libraryRoot = projectDir.newVirtualDirectory("lib")
    val library = project.addProjectLevelLibrary("chainLib") {
      it.addRoot(libraryRoot, OrderRootType.CLASSES)
    }

    ModuleRootModificationUtil.addDependency(moduleC, library, scope, true)
    ModuleRootModificationUtil.addDependency(moduleB, moduleC, scope, true)
    ModuleRootModificationUtil.addDependency(moduleA, moduleB, scope, false)

    val sourceRootA = moduleA.addSourceRoot("src", JavaSourceRootType.SOURCE)
    val sourceRootB = moduleB.addSourceRoot("src", JavaSourceRootType.SOURCE)
    val sourceRootC = moduleC.addSourceRoot("src", JavaSourceRootType.SOURCE)
    val sourceRootD = moduleD.addSourceRoot("src", JavaSourceRootType.SOURCE)

    val libraryScope = libraryScopeCache.getLibraryScope(libraryRoot)

    assertTrue(libraryScope.contains(sourceRootC), "Library scope should contain moduleC (direct dependency)")
    assertTrue(libraryScope.contains(sourceRootB), "Library scope should contain moduleB (library exported from C)")
    assertTrue(libraryScope.contains(sourceRootA), "Library scope should contain moduleA (module exported from B)")
    assertFalse(libraryScope.contains(sourceRootD), "Library scope should NOT contain moduleD (not in dependency chain)")
  }

  @ParameterizedTest
  @EnumSource(DependencyScope::class)
  fun `library scope with exported library and non-exported module dependency`(scope: DependencyScope) {
    val libraryScopeCache = LibraryScopeCache.getInstance(project)
    val moduleA = project.createModule("moduleA")
    val moduleB = project.createModule("moduleB")
    val moduleC = project.createModule("moduleC")
    val moduleD = project.createModule("moduleD")

    val libraryRoot = projectDir.newVirtualDirectory("lib")
    val library = project.addProjectLevelLibrary("chainLib") {
      it.addRoot(libraryRoot, OrderRootType.CLASSES)
    }

    ModuleRootModificationUtil.addDependency(moduleC, library, scope, true)
    ModuleRootModificationUtil.addDependency(moduleB, moduleC, scope, false)
    ModuleRootModificationUtil.addDependency(moduleA, moduleB, scope, false)

    val sourceRootA = moduleA.addSourceRoot("src", JavaSourceRootType.SOURCE)
    val sourceRootB = moduleB.addSourceRoot("src", JavaSourceRootType.SOURCE)
    val sourceRootC = moduleC.addSourceRoot("src", JavaSourceRootType.SOURCE)
    val sourceRootD = moduleD.addSourceRoot("src", JavaSourceRootType.SOURCE)

    val libraryScope = libraryScopeCache.getLibraryScope(libraryRoot)

    assertTrue(libraryScope.contains(sourceRootC), "Library scope should contain moduleC (direct dependency)")
    assertTrue(libraryScope.contains(sourceRootB), "Library scope should contain moduleB (library exported from C)")
    assertFalse(libraryScope.contains(sourceRootA), "Library scope should NOT contain moduleA (module B→C not exported)")
    assertFalse(libraryScope.contains(sourceRootD), "Library scope should NOT contain moduleD (not in dependency chain)")
  }

  @ParameterizedTest
  @EnumSource(DependencyScope::class)
  fun `library scope with non-exported library and exported module dependency`(scope: DependencyScope) {
    val libraryScopeCache = LibraryScopeCache.getInstance(project)
    val moduleA = project.createModule("moduleA")
    val moduleB = project.createModule("moduleB")
    val moduleC = project.createModule("moduleC")
    val moduleD = project.createModule("moduleD")

    val libraryRoot = projectDir.newVirtualDirectory("lib")
    val library = project.addProjectLevelLibrary("chainLib") {
      it.addRoot(libraryRoot, OrderRootType.CLASSES)
    }

    ModuleRootModificationUtil.addDependency(moduleC, library, scope, false)
    ModuleRootModificationUtil.addDependency(moduleB, moduleC, scope, true)
    ModuleRootModificationUtil.addDependency(moduleA, moduleB, scope, false)

    val sourceRootA = moduleA.addSourceRoot("src", JavaSourceRootType.SOURCE)
    val sourceRootB = moduleB.addSourceRoot("src", JavaSourceRootType.SOURCE)
    val sourceRootC = moduleC.addSourceRoot("src", JavaSourceRootType.SOURCE)
    val sourceRootD = moduleD.addSourceRoot("src", JavaSourceRootType.SOURCE)

    val libraryScope = libraryScopeCache.getLibraryScope(libraryRoot)

    assertTrue(libraryScope.contains(sourceRootC), "Library scope should contain moduleC (direct dependency)")
    assertFalse(libraryScope.contains(sourceRootB), "Library scope should NOT contain moduleB (library not exported)")
    assertFalse(libraryScope.contains(sourceRootA), "Library scope should NOT contain moduleA")
    assertFalse(libraryScope.contains(sourceRootD), "Library scope should NOT contain moduleD (not in dependency chain)")
  }

  @ParameterizedTest
  @EnumSource(DependencyScope::class)
  fun `library scope with non-exported library and non-exported module dependency`(scope: DependencyScope) {
    val libraryScopeCache = LibraryScopeCache.getInstance(project)
    val moduleA = project.createModule("moduleA")
    val moduleB = project.createModule("moduleB")
    val moduleC = project.createModule("moduleC")
    val moduleD = project.createModule("moduleD")

    val libraryRoot = projectDir.newVirtualDirectory("lib")
    val library = project.addProjectLevelLibrary("chainLib") {
      it.addRoot(libraryRoot, OrderRootType.CLASSES)
    }

    ModuleRootModificationUtil.addDependency(moduleC, library, scope, false)
    ModuleRootModificationUtil.addDependency(moduleB, moduleC, scope, false)
    ModuleRootModificationUtil.addDependency(moduleA, moduleB, scope, false)

    val sourceRootA = moduleA.addSourceRoot("src", JavaSourceRootType.SOURCE)
    val sourceRootB = moduleB.addSourceRoot("src", JavaSourceRootType.SOURCE)
    val sourceRootC = moduleC.addSourceRoot("src", JavaSourceRootType.SOURCE)
    val sourceRootD = moduleD.addSourceRoot("src", JavaSourceRootType.SOURCE)

    val libraryScope = libraryScopeCache.getLibraryScope(libraryRoot)

    assertTrue(libraryScope.contains(sourceRootC), "Library scope should contain moduleC (direct dependency)")
    assertFalse(libraryScope.contains(sourceRootB), "Library scope should NOT contain moduleB (library not exported)")
    assertFalse(libraryScope.contains(sourceRootA), "Library scope should NOT contain moduleA")
    assertFalse(libraryScope.contains(sourceRootD), "Library scope should NOT contain moduleD (not in dependency chain)")
  }

  @Test
  fun testSdkUseScopeContainsModuleSourcesWithInheritedSdk() {
    val libraryScopeCache = LibraryScopeCache.getInstance(project)
    libraryScopeCache.clear()

    val module = project.createModule("moduleWithSdk")
    val sdkRoot = VirtualFileManager.getInstance().refreshAndFindFileByNioPath(sdkDir.get().resolve("sdk").createDirectory())!!
    val sdkFile = VirtualFileManager.getInstance().refreshAndFindFileByNioPath(sdkDir.get().resolve("sdk/SomeClass.class").createFile())!!

    val sdk = project.addSdk("testSdk", disposable) {
      it.addRoot(sdkRoot, OrderRootType.CLASSES)
    }

    runWriteActionAndWait {
      ProjectRootManager.getInstance(project).projectSdk = sdk
    }
    ModuleRootModificationUtil.setSdkInherited(module)

    val sourceRoot = module.addSourceRoot("src", JavaSourceRootType.SOURCE)

    val useScope = libraryScopeCache.getLibraryUseScope(sdkFile)

    assertTrue(useScope.contains(sourceRoot),
      "SDK use scope should contain source root of module that inherits the SDK")
  }
}
