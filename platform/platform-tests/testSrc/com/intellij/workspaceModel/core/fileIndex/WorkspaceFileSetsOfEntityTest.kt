// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.workspaceModel.core.fileIndex

import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.application.readAction
import com.intellij.openapi.module.Module
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.workspace.jps.entities.SourceRootEntity
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.createModule
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.vfsDeletedTempPathFixture
import com.intellij.testFramework.newVirtualDirectory
import com.intellij.workspaceModel.core.fileIndex.impl.ModuleRelatedRootData
import com.intellij.workspaceModel.core.fileIndex.impl.WorkspaceFileIndexEx
import com.intellij.workspaceModel.ide.legacyBridge.findModuleEntity
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@TestApplication
internal class WorkspaceFileSetsOfEntityTest {
  private val projectDirFixture = vfsDeletedTempPathFixture()
  private val projectFixture = projectFixture(projectDirFixture, openAfterCreation = true)

  @Test
  fun `each entity has its own file set at a root that two modules share`(): Unit = timeoutRunBlocking {
    val first = projectFixture.get().createModule("first")
    val second = projectFixture.get().createModule("second")
    val root = edtWriteAction {
      projectDirFixture.get().newVirtualDirectory("shared").also { root ->
        addSourceRoot(first, root)
        addSourceRoot(second, root)
      }
    }

    readAction {
      val index = WorkspaceFileIndexEx.getInstance(projectFixture.get())
      for (module in listOf(first, second)) {
        val fileSet = index.getFileSetsOf(sourceRoots(module).single()).single()
        assertEquals(root, fileSet.root)
        assertEquals(module, (fileSet.data as ModuleRelatedRootData).module)
      }
    }
  }

  @Test
  fun `file sets of an entity follow a change of the model`(): Unit = timeoutRunBlocking {
    val module = projectFixture.get().createModule("module")
    val firstRoot = edtWriteAction {
      projectDirFixture.get().newVirtualDirectory("first").also { addSourceRoot(module, it) }
    }
    val index = WorkspaceFileIndexEx.getInstance(projectFixture.get())
    val firstEntity = readAction {
      sourceRoots(module).single().also { entity ->
        assertEquals(listOf(firstRoot), index.getFileSetsOf(entity).map { it.root })
      }
    }

    val secondRoot = edtWriteAction {
      projectDirFixture.get().newVirtualDirectory("second").also { addSourceRoot(module, it) }
    }
    readAction {
      val roots = sourceRoots(module).flatMap { entity -> index.getFileSetsOf(entity).map { it.root } }
      assertEquals(setOf(firstRoot, secondRoot), roots.toSet())
    }

    edtWriteAction {
      ModuleRootModificationUtil.updateModel(module) { model ->
        model.contentEntries.filter { it.file == firstRoot }.forEach(model::removeContentEntry)
      }
    }
    readAction {
      assertEquals(emptyList<WorkspaceFileSet>(), index.getFileSetsOf(firstEntity).toList())
      assertEquals(listOf(secondRoot), sourceRoots(module).flatMap { entity -> index.getFileSetsOf(entity).map { it.root } })
    }
  }

  private fun addSourceRoot(module: Module, root: VirtualFile) {
    ModuleRootModificationUtil.updateModel(module) { model ->
      model.addContentEntry(root).addSourceFolder(root, false)
    }
  }

  private fun sourceRoots(module: Module): List<SourceRootEntity> =
    checkNotNull(module.findModuleEntity()).contentRoots.flatMap { it.sourceRoots }
}
