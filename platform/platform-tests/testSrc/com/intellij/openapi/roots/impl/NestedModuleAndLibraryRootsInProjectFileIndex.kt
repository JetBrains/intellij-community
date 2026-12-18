// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.roots.impl

import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleUtilCore
import com.intellij.openapi.roots.OrderRootType
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.roots.impl.ProjectFileIndexScopes.EXCLUDED
import com.intellij.openapi.roots.impl.ProjectFileIndexScopes.EXCLUDED_FROM_MODULE_ONLY
import com.intellij.openapi.roots.impl.ProjectFileIndexScopes.IN_CONTENT
import com.intellij.openapi.roots.impl.ProjectFileIndexScopes.IN_LIBRARY
import com.intellij.openapi.roots.impl.ProjectFileIndexScopes.IN_MODULE_SOURCE_BUT_NOT_IN_LIBRARY_SOURCE
import com.intellij.openapi.roots.impl.ProjectFileIndexScopes.IN_SOURCE
import com.intellij.openapi.roots.impl.ProjectFileIndexScopes.assertInModule
import com.intellij.openapi.roots.impl.libraries.LibraryEx
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiManager
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.addModuleLevelLibrary
import com.intellij.testFramework.createModule
import com.intellij.testFramework.junit5.RunInEdt
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.vfsDeletedTempPathFixture
import com.intellij.testFramework.modifyLibrary
import com.intellij.testFramework.newVirtualDirectory
import com.intellij.testFramework.newVirtualFile
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@TestApplication
@RunInEdt(writeIntent = true)
class NestedModuleAndLibraryRootsInProjectFileIndex {
  private val projectDirFixture = vfsDeletedTempPathFixture()
  private val projectFixture = projectFixture(projectDirFixture, openAfterCreation = true)

  private val fileIndex
    get() = ProjectFileIndex.getInstance(projectFixture.get())

  @Test
  fun `module root under library root`() {
    val file = projectDirFixture.get().newVirtualDirectory("module/lib/a.txt")
    val libDir = file.parent
    val moduleDir = libDir.parent
    val module = projectFixture.get().createModule()
    PsiTestUtil.addContentRoot(module, moduleDir)
    module.addModuleLevelLibrary("lib") {
      it.addRoot(libDir, OrderRootType.CLASSES)
    }
    fileIndex.assertInModule(file, module, moduleDir, IN_CONTENT or IN_LIBRARY)
  }

  @Test
  fun `library root under module root`() {
    val file = projectDirFixture.get().newVirtualDirectory("lib/module/a.txt")
    val moduleDir = file.parent
    val libDir = moduleDir.parent
    val module = projectFixture.get().createModule()
    PsiTestUtil.addContentRoot(module, moduleDir)
    module.addModuleLevelLibrary("lib") {
      it.addRoot(libDir, OrderRootType.CLASSES)
    }
    fileIndex.assertInModule(file, module, moduleDir, IN_CONTENT or IN_LIBRARY)
  }

  @Test
  fun `add remove excluded root under library under module`() {
    val file = projectDirFixture.get().newVirtualDirectory("module/lib/exc/a.txt")
    val excludedDir = file.parent
    val libDir = excludedDir.parent
    val moduleDir = libDir.parent
    val module = projectFixture.get().createModule()
    PsiTestUtil.addContentRoot(module, moduleDir)
    val library = module.addModuleLevelLibrary("lib") {
      it.addRoot(libDir, OrderRootType.CLASSES)
    }
    checkAddingAndRemovingExcludedRootUnderModuleAndLibrary(file, moduleDir, excludedDir, module, library)
  }
  
  @Test
  fun `add remove excluded root under module under library`() {
    val file = projectDirFixture.get().newVirtualDirectory("lib/module/exc/a.txt")
    val excludedDir = file.parent
    val moduleDir = excludedDir.parent
    val libDir = moduleDir.parent
    val module = projectFixture.get().createModule()
    PsiTestUtil.addContentRoot(module, moduleDir)
    val library = module.addModuleLevelLibrary("lib") {
      it.addRoot(libDir, OrderRootType.CLASSES)
    }
    checkAddingAndRemovingExcludedRootUnderModuleAndLibrary(file, moduleDir, excludedDir, module, library)
  }

  private fun checkAddingAndRemovingExcludedRootUnderModuleAndLibrary(file: VirtualFile, moduleDir: VirtualFile, excludedDir: VirtualFile,
                                                                      module: Module, library: LibraryEx) {
    fileIndex.assertInModule(file, module, moduleDir, IN_CONTENT or IN_LIBRARY)

    PsiTestUtil.addExcludedRoot(module, excludedDir)
    fileIndex.assertInModule(file, module, moduleDir, IN_LIBRARY or EXCLUDED_FROM_MODULE_ONLY)

    projectFixture.get().modifyLibrary(library) {
      it.addExcludedRoot(excludedDir.url)
    }
    fileIndex.assertInModule(file, module, moduleDir, EXCLUDED)
    
    PsiTestUtil.removeExcludedRoot(module, excludedDir)
    fileIndex.assertInModule(file, module, moduleDir)

    projectFixture.get().modifyLibrary(library) {
      it.removeExcludedRoot(excludedDir.url)
    }
    fileIndex.assertInModule(file, module, moduleDir, IN_CONTENT or IN_LIBRARY)
  }

  @Test
  fun `same dir as source root for module and library`() {
    val file = projectDirFixture.get().newVirtualFile("src/a.txt")
    val module = projectFixture.get().createModule()
    PsiTestUtil.addSourceRoot(module, file.parent)
    module.addModuleLevelLibrary("lib") {
      it.addRoot(file.parent, OrderRootType.SOURCES)
    }
    fileIndex.assertInModule(file, module, file.parent, IN_CONTENT or IN_LIBRARY or IN_SOURCE)
    val psiFile = PsiManager.getInstance(projectFixture.get()).findFile(file)!!
    assertEquals(module, ModuleUtilCore.findModuleForPsiElement(psiFile))
  }

  @Test
  fun `same dir as source root for module and classes root for library`() {
    val file = projectDirFixture.get().newVirtualFile("src/a.txt")
    val module = projectFixture.get().createModule()
    PsiTestUtil.addSourceRoot(module, file.parent)
    module.addModuleLevelLibrary("lib") {
      it.addRoot(file.parent, OrderRootType.CLASSES)
    }
    fileIndex.assertInModule(file, module, file.parent, IN_MODULE_SOURCE_BUT_NOT_IN_LIBRARY_SOURCE)
    val psiFile = PsiManager.getInstance(projectFixture.get()).findFile(file)!!
    assertEquals(module, ModuleUtilCore.findModuleForPsiElement(psiFile))
  }

  @Test
  fun `same dir as source root for module and excluded root for library`() {
    val file = projectDirFixture.get().newVirtualFile("src/a.txt")
    val root = file.parent
    val module = projectFixture.get().createModule()
    PsiTestUtil.addSourceRoot(module, root)
    module.addModuleLevelLibrary("lib") {
      it.addRoot(root, OrderRootType.SOURCES)
      it.addExcludedRoot(root.url)
    }
    fileIndex.assertInModule(file, module, root, IN_CONTENT or IN_SOURCE)
    fileIndex.assertInModule(root, module, root, IN_CONTENT or IN_SOURCE)
  }
  
  @Test
  fun `same dir as library root and excluded root for module`() {
    val file = projectDirFixture.get().newVirtualFile("lib/a.txt")
    val root = file.parent
    val module = projectFixture.get().createModule()
    PsiTestUtil.addContentRoot(module, root)
    PsiTestUtil.addExcludedRoot(module, root)
    module.addModuleLevelLibrary("lib") {
      it.addRoot(root, OrderRootType.CLASSES)
    }
    fileIndex.assertInModule(file, module, root, IN_LIBRARY or EXCLUDED_FROM_MODULE_ONLY)
    fileIndex.assertInModule(root, module, root, IN_LIBRARY or EXCLUDED_FROM_MODULE_ONLY)
  }
}