// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.roots.impl

import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.roots.impl.ProjectFileIndexScopes.EXCLUDED
import com.intellij.openapi.roots.impl.ProjectFileIndexScopes.assertInModule
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.createModule
import com.intellij.testFramework.junit5.RunInEdt
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.vfsDeletedTempPathFixture
import com.intellij.testFramework.newVirtualDirectory
import com.intellij.testFramework.newVirtualFile
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@TestApplication
@RunInEdt(writeIntent = true)
class NestedModuleRootsInProjectFileIndex {
  private val projectDirFixture = vfsDeletedTempPathFixture()
  private val projectFixture = projectFixture(projectDirFixture, openAfterCreation = true)

  private val fileIndex
    get() = ProjectFileIndex.getInstance(projectFixture.get())

  @Test
  fun `add remove nested content root`() {
    val outerModule = projectFixture.get().createModule("outer")
    val innerModule = projectFixture.get().createModule("inner")
    val innerFile = projectDirFixture.get().newVirtualDirectory("outer/inner/inner.txt")
    val outerFile = projectDirFixture.get().newVirtualDirectory("outer/outer.txt")
    PsiTestUtil.addContentRoot(outerModule, outerFile.parent)
    fileIndex.assertInModule(outerFile, outerModule, outerFile.parent)
    fileIndex.assertInModule(innerFile, outerModule, outerFile.parent)

    PsiTestUtil.addContentRoot(innerModule, innerFile.parent)
    fileIndex.assertInModule(outerFile, outerModule, outerFile.parent)
    fileIndex.assertInModule(innerFile, innerModule, innerFile.parent)

    PsiTestUtil.removeContentEntry(innerModule, innerFile.parent)
    fileIndex.assertInModule(innerFile, outerModule, outerFile.parent)
  }

  @Test
  fun `outer module exclude root in inner module`() {
    val outerModule = projectFixture.get().createModule("outer")
    val innerModule = projectFixture.get().createModule("inner")
    val innerFile = projectDirFixture.get().newVirtualFile("outer/inner/excluded/file.txt")
    val excludedDir = innerFile.parent
    val innerDir = excludedDir.parent
    val outerDir = innerDir.parent
    PsiTestUtil.addContentRoot(outerModule, outerDir)
    PsiTestUtil.addContentRoot(innerModule, innerDir)
    fileIndex.assertInModule(innerFile, innerModule, innerDir)

    PsiTestUtil.addExcludedRoot(outerModule, excludedDir)
    fileIndex.assertInModule(innerFile, innerModule, innerDir, EXCLUDED)
  }

  @Test
  fun `add remove explicitly exclusion for inner module root`() {
    val outerModule = projectFixture.get().createModule("outer")
    val innerModule = projectFixture.get().createModule("inner")
    val innerFile = projectDirFixture.get().newVirtualDirectory("outer/inner/inner.txt")
    val outerDir = innerFile.parent.parent
    PsiTestUtil.addContentRoot(outerModule, outerDir)
    PsiTestUtil.addExcludedRoot(outerModule, innerFile.parent)
    fileIndex.assertInModule(innerFile, outerModule, outerDir, EXCLUDED)

    PsiTestUtil.addContentRoot(innerModule, innerFile.parent)
    fileIndex.assertInModule(innerFile, innerModule, innerFile.parent, EXCLUDED)

    PsiTestUtil.removeContentEntry(innerModule, innerFile.parent)
    fileIndex.assertInModule(innerFile, outerModule, outerDir, EXCLUDED)
  }

  @Test
  fun `iteration of content of outer module should skip files from inner module`() {
    val outerModule = projectFixture.get().createModule("outer")
    val innerModule = projectFixture.get().createModule("inner")
    val innerFile = projectDirFixture.get().newVirtualDirectory("outer/inner/inner.txt")
    val outerFile = projectDirFixture.get().newVirtualDirectory("outer/outer.txt")
    PsiTestUtil.addContentRoot(outerModule, outerFile.parent)
    PsiTestUtil.addContentRoot(innerModule, innerFile.parent)
    val moduleFileIndex = ModuleRootManager.getInstance(outerModule).fileIndex
    assertIteratedContent(moduleFileIndex, outerFile.parent, 
                          listOf(outerFile, outerFile.parent), listOf(innerFile, innerFile.parent))
  }

  /**
   * We don't allow such configuration in IDE, but ProjectFileIndex should not fail
   */
  @Test
  fun `same content root and source root in two modules`() {
    val file = projectDirFixture.get().newVirtualFile("content/src/a.txt")
    val sourceDir = file.parent
    val contentDir = sourceDir.parent
    val module1 = projectFixture.get().createModule("module1")
    val module2 = projectFixture.get().createModule("module2")
    PsiTestUtil.addContentRoot(module1, contentDir)
    PsiTestUtil.addContentRoot(module2, contentDir)
    PsiTestUtil.addSourceRoot(module1, sourceDir)
    PsiTestUtil.addSourceRoot(module2, sourceDir)

    assertTrue(fileIndex.isInSourceContent(file))
    assertNotNull(fileIndex.getModuleForFile(file))
    assertFalse(fileIndex.isInLibrary(file))
  }
}