// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.workspaceModel.core.fileIndex

import com.intellij.openapi.application.readAction
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.backend.workspace.workspaceModel
import com.intellij.platform.workspace.jps.entities.ModuleEntity
import com.intellij.platform.workspace.jps.entities.modifyModuleEntity
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.createModule
import com.intellij.testFramework.junit5.RegistryKey
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.vfsDeletedTempPathFixture
import com.intellij.testFramework.newVirtualDirectory
import com.intellij.workspaceModel.ide.legacyBridge.impl.java.JAVA_MODULE_ENTITY_TYPE_ID
import com.intellij.workspaceModel.ide.registerProjectRoot
import com.intellij.workspaceModel.ide.toLocalFileSystemPathOrNull
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.nio.file.Path

@TestApplication
class AutoExcludeWorkspaceFileIndexContributorTest {
  private val projectDirFixture = vfsDeletedTempPathFixture()
  private val projectFixture = projectFixture(projectDirFixture, openAfterCreation = true)

  private val fileIndex get() = WorkspaceFileIndex.getInstance(projectFixture.get())
  private lateinit var projectRoot: VirtualFile

  @BeforeEach
  fun setUp() {
    projectRoot = projectDirFixture.get().newVirtualDirectory("projectRoot")
    val module = projectFixture.get().createModule()
    PsiTestUtil.addSourceContentToRoots(module, projectRoot)
  }

  @Test
  fun `default excluded directories are not in content after project root entity is added`() = runBlocking {
    projectFixture.get().workspaceModel.update("convert module to java") {
      it.modifyModuleEntity(it.entities(ModuleEntity::class.java).first()) {
        type = JAVA_MODULE_ENTITY_TYPE_ID
      }
    }
    val worktreesDir = projectDirFixture.get().newVirtualDirectory("projectRoot/.worktrees")
    val claudeWorktreesDir = projectDirFixture.get().newVirtualDirectory("projectRoot/.claude/worktrees")
    val srcDir = projectDirFixture.get().newVirtualDirectory("projectRoot/src")

    assertTrue(readAction { fileIndex.isInContent(worktreesDir) })
    assertTrue(readAction { fileIndex.isInContent(srcDir) })

    registerProjectRoot(projectFixture.get(), Path.of(projectRoot.path))

    assertFalse(readAction { fileIndex.isInContent(worktreesDir) })
    assertFalse(readAction { fileIndex.isInContent(claudeWorktreesDir) })
    assertTrue(readAction { fileIndex.isInContent(srcDir) })
  }

  @Test
  fun `default excluded directories are not in content after non-java module is added`() = runBlocking {
    val moduleRoot = projectDirFixture.get().newVirtualDirectory("moduleRoot")
    val worktreesDir = projectDirFixture.get().newVirtualDirectory("moduleRoot/.worktrees")
    val claudeWorktreesDir = projectDirFixture.get().newVirtualDirectory("moduleRoot/.claude/worktrees")
    val srcDir = projectDirFixture.get().newVirtualDirectory("moduleRoot/src")

    assertFalse(readAction { fileIndex.isInContent(worktreesDir) })
    assertFalse(readAction { fileIndex.isInContent(srcDir) })

    val module = projectFixture.get().createModule("nonJavaModule")
    PsiTestUtil.addSourceContentToRoots(module, moduleRoot)

    assertFalse(readAction { fileIndex.isInContent(worktreesDir) })
    assertFalse(readAction { fileIndex.isInContent(claudeWorktreesDir) })
    assertTrue(readAction { fileIndex.isInContent(srcDir) })
  }

  @Test
  @RegistryKey(key = "ide.workspace.model.relative.paths.to.exclude.automatically", value = "custom-dir")
  fun `custom registry value specifies which directories to exclude`() = runBlocking {
    val customDir = projectDirFixture.get().newVirtualDirectory("projectRoot/custom-dir")
    val worktreesDir = projectDirFixture.get().newVirtualDirectory("projectRoot/.worktrees")

    registerProjectRoot(projectFixture.get(), Path.of(projectRoot.path))

    assertFalse(readAction { fileIndex.isInContent(customDir) })
    assertTrue(readAction { fileIndex.isInContent(worktreesDir) })
  }

  @Test
  fun `only a file URL becomes a path for the prefetch`() {
    val urlManager = projectFixture.get().workspaceModel.getVirtualFileUrlManager()
    assertNull(urlManager.storeAndGet("temp:///src/.worktrees").toLocalFileSystemPathOrNull())
    assertNull(urlManager.storeAndGet("jar:///lib/a.jar!/").toLocalFileSystemPathOrNull())
    assertNotNull(urlManager.storeAndGet("file:///src/.worktrees").toLocalFileSystemPathOrNull())
  }

}
