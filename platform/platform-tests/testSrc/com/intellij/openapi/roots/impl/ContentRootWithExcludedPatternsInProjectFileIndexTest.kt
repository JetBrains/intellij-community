// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.roots.impl

import com.intellij.ide.projectView.actions.MarkRootsManager
import com.intellij.openapi.module.Module
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.roots.impl.ProjectFileIndexScopes.EXCLUDED
import com.intellij.openapi.roots.impl.ProjectFileIndexScopes.IN_CONTENT
import com.intellij.openapi.roots.impl.ProjectFileIndexScopes.IN_SOURCE
import com.intellij.openapi.roots.impl.ProjectFileIndexScopes.IN_TEST_SOURCE
import com.intellij.openapi.roots.impl.ProjectFileIndexScopes.assertInModule
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.VfsTestUtil
import com.intellij.testFramework.createModule
import com.intellij.testFramework.junit5.RegistryKey
import com.intellij.testFramework.junit5.RunInEdt
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.vfsDeletedTempPathFixture
import com.intellij.testFramework.newVirtualDirectory
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@TestApplication
@RunInEdt(writeIntent = true)
class ContentRootWithExcludedPatternsInProjectFileIndexTest {
  private val projectDirFixture = vfsDeletedTempPathFixture()
  private val projectFixture = projectFixture(projectDirFixture, openAfterCreation = true)

  private lateinit var module: Module
  private lateinit var moduleDir: VirtualFile

  private val fileIndex
    get() = ProjectFileIndex.getInstance(projectFixture.get())

  @BeforeEach
  internal fun setUp() {
    module = projectFixture.get().createModule()
    moduleDir = projectDirFixture.get().newVirtualDirectory("module")
    PsiTestUtil.addContentRoot(module, moduleDir)
  }

  @Test
  fun `exclude file by extension`() {
    /*
      root/
        dir/
          a.txt
          A.java
        src/     (module source root)
          a.txt
          A.java
        testSrc/ (module test source root)
          a.txt
          A.java
        a.txt
        A.java

      All *.txt files are excluded by pattern.
     */
    addExcludePattern("*.txt")
    val dir = VfsTestUtil.createDir(moduleDir, "dir")
    val src = VfsTestUtil.createDir(moduleDir, "src")
    PsiTestUtil.addSourceRoot(module, src)
    val testSrc = VfsTestUtil.createDir(moduleDir, "testSrc")
    PsiTestUtil.addSourceRoot(module, testSrc, true)
    val txt1 = VfsTestUtil.createFile(moduleDir, "a.txt")
    val txt2 = VfsTestUtil.createFile(dir, "a.txt")
    val txt3 = VfsTestUtil.createFile(src, "a.txt")
    val txt4 = VfsTestUtil.createFile(testSrc, "a.txt")
    val java1 = VfsTestUtil.createFile(moduleDir, "A.java")
    val java2 = VfsTestUtil.createFile(dir, "A.java")
    val java3 = VfsTestUtil.createFile(src, "A.java")
    val java4 = VfsTestUtil.createFile(testSrc, "A.java")
    assertExcluded(txt1)
    assertExcluded(txt2)
    assertExcluded(txt3)
    assertExcluded(txt4)
    assertNotExcluded(java1)
    assertNotExcluded(java2)
    fileIndex.assertInModule(java3, module, moduleDir, IN_CONTENT or IN_SOURCE)
    fileIndex.assertInModule(java4, module, moduleDir, IN_CONTENT or IN_SOURCE or IN_TEST_SOURCE)
    assertIteratedContent(module, listOf(java1, java2), listOf(txt1, txt2))
  }

  @Test
  fun `exclude directory by name`() {
    /*
      root/
        dir/
          a.txt
          exc/      <- excluded
            a.txt   <- excluded
        exc/        <- excluded
          a.txt     <- excluded
          dir2/     <- excluded
            a.txt   <- excluded
     */
    addExcludePattern("exc")
    val dir = VfsTestUtil.createDir(moduleDir, "dir")
    val exc = VfsTestUtil.createDir(moduleDir, "exc")
    val dirUnderExc = VfsTestUtil.createDir(exc, "dir2")
    val excUnderDir = VfsTestUtil.createDir(dir, "exc")
    val underExc = VfsTestUtil.createFile(exc, "a.txt")
    val underDir = VfsTestUtil.createFile(dir, "a.txt")
    val underExcUnderDir = VfsTestUtil.createFile(excUnderDir, "a.txt")
    val underDirUnderExc = VfsTestUtil.createFile(dirUnderExc, "a.txt")
    assertExcluded(exc)
    assertExcluded(underExc)
    assertExcluded(dirUnderExc)
    assertExcluded(underDirUnderExc)
    assertExcluded(underExcUnderDir)
    assertNotExcluded(dir)
    assertNotExcluded(underDir)
    assertIteratedContent(module, listOf(underDir), listOf(underExc, underDirUnderExc, underExcUnderDir))
  }

  @Test
  @RegistryKey(key = "workspace.model.exclude.by.pattern.apply.to.root.enable", value = "true")
  fun `exclude matching content root and its descendants`() {
    val dir = VfsTestUtil.createDir(moduleDir, "dir")
    val file = VfsTestUtil.createFile(dir, "a.txt")
    addExcludePattern("mod*")

    assertExcluded(moduleDir)
    assertExcluded(dir)
    assertExcluded(file)
    assertIteratedContent(module, emptyList(), listOf(moduleDir, dir, file))
  }

  @Test
  @RegistryKey(key = "workspace.model.exclude.by.pattern.apply.to.root.enable", value = "false")
  fun `keep matching content root when root exclusion is disabled`() {
    val dir = VfsTestUtil.createDir(moduleDir, "dir")
    val file = VfsTestUtil.createFile(dir, "a.txt")
    val excludedDir = VfsTestUtil.createDir(moduleDir, "module-child")
    val excludedFile = VfsTestUtil.createFile(excludedDir, "a.txt")
    addExcludePattern("mod*")

    assertNotExcluded(moduleDir)
    assertNotExcluded(dir)
    assertNotExcluded(file)
    assertExcluded(excludedDir)
    assertExcluded(excludedFile)
    assertIteratedContent(module, listOf(moduleDir, dir, file), listOf(excludedDir, excludedFile))
  }

  @Test
  @RegistryKey(key = "workspace.model.exclude.by.pattern.apply.to.root.enable", value = "true")
  fun `include nested content root under matching content root`() {
    val nestedRoot = VfsTestUtil.createDir(moduleDir, "nested")
    val file = VfsTestUtil.createFile(nestedRoot, "a.txt")
    addExcludePattern("mod*")
    PsiTestUtil.addContentRoot(module, nestedRoot)

    assertExcluded(moduleDir)
    fileIndex.assertInModule(nestedRoot, module, nestedRoot)
    fileIndex.assertInModule(file, module, nestedRoot)
    assertIteratedContent(module, listOf(nestedRoot, file), listOf(moduleDir))
  }

  @Test
  fun `add remove pattern for file under source root`() {
    val srcRoot = VfsTestUtil.createDir(moduleDir, "src")
    val txt = VfsTestUtil.createFile(srcRoot, "a.txt")
    val java = VfsTestUtil.createFile(srcRoot, "A.java")
    addExcludePattern("*.txt")
    PsiTestUtil.addSourceRoot(module, srcRoot)
    assertExcluded(txt)
    fileIndex.assertInModule(java, module, moduleDir, IN_CONTENT or IN_SOURCE)
    addExcludePattern("*.java")
    assertExcluded(txt)
    assertExcluded(java)
    removeExcludePattern("*.txt")
    fileIndex.assertInModule(txt, module, moduleDir, IN_CONTENT or IN_SOURCE)
    assertExcluded(java)
  }

  private fun assertNotExcluded(file: VirtualFile) {
    fileIndex.assertInModule(file, module, moduleDir)
  }

  private fun assertExcluded(file: VirtualFile) {
    fileIndex.assertInModule(file, module, moduleDir, EXCLUDED)
  }


  private fun addExcludePattern(pattern: String) {
    ModuleRootModificationUtil.updateModel(module) { model ->
      MarkRootsManager.findContentEntry(model, moduleDir)!!.addExcludePattern(pattern)
    }
  }

  private fun removeExcludePattern(pattern: String) {
    ModuleRootModificationUtil.updateModel(module) { model ->
      MarkRootsManager.findContentEntry(model, moduleDir)!!.removeExcludePattern(pattern)
    }
  }
}