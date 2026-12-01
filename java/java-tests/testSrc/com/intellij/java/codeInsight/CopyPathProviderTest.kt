// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.codeInsight

import com.intellij.ide.actions.CopyContentRootPathProvider
import com.intellij.ide.actions.CopySourceRootPathProvider
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.application.readAction
import com.intellij.openapi.module.Module
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.createModule
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.testFramework.junit5.fixture.vfsDeletedTempPathFixture
import com.intellij.testFramework.newVirtualDirectory
import com.intellij.testFramework.newVirtualFile
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import kotlin.io.path.createFile
import kotlin.io.path.createParentDirectories

@TestApplication
class CopyPathProviderTest {
  private val projectDirFixture = vfsDeletedTempPathFixture()
  private val projectFixture = projectFixture(projectDirFixture, openAfterCreation = true)
  private val project by projectFixture
  private val projectDir by projectDirFixture

  private val baseNonProjectDir = tempPathFixture()

  lateinit var module: Module
  lateinit var rootDir: VirtualFile

  @BeforeEach
  fun setUp() = runBlocking {
    edtWriteAction {
      rootDir = projectDir.newVirtualDirectory("root")
      module = project.createModule()
    }
  }

  @Test
  fun `file under content root`() = runBlocking {
    val file = projectDir.newVirtualFile("root/dir/a.txt")
    ModuleRootModificationUtil.addContentRoot(module, rootDir)
    readAction {
      assertEquals("dir/a.txt", getPathFromContentRoot(file))
      assertNull(getPathFromSourceRoot(file))
    }
  }
  
  @Test
  fun `file not in project`() = runBlocking {
    val path = baseNonProjectDir.get().resolve("root/dir/a.txt").createParentDirectories().createFile()
    val file = VirtualFileManager.getInstance().refreshAndFindFileByNioPath(path)!!
    readAction {
      assertNull(getPathFromContentRoot(file))
      assertNull(getPathFromSourceRoot(file))
    }
  }
  
  @Test
  fun `file under source root`() = runBlocking {
    val srcRoot = projectDir.newVirtualDirectory("root/src") 
    val file = projectDir.newVirtualFile("root/src/pack/A.java")
    ModuleRootModificationUtil.addContentRoot(module, rootDir)
    PsiTestUtil.addSourceRoot(module, srcRoot)
    readAction {
      assertEquals("src/pack/A.java", getPathFromContentRoot(file))
      assertEquals("pack/A.java", getPathFromSourceRoot(file))
    }
  }

  private fun getPathFromSourceRoot(file: VirtualFile) = CopySourceRootPathProvider().getPathToElement(module.project, file, null)

  private fun getPathFromContentRoot(file: VirtualFile) = CopyContentRootPathProvider().getPathToElement(module.project, file, null)
}