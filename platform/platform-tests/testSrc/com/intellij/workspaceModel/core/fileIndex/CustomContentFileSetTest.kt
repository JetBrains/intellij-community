// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.workspaceModel.core.fileIndex

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.readAction
import com.intellij.openapi.module.Module
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.roots.impl.assertIteratedContent
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.backend.workspace.WorkspaceModel
import com.intellij.platform.backend.workspace.toVirtualFileUrl
import com.intellij.platform.workspace.storage.EntityStorage
import com.intellij.testFramework.createModule
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.disposableFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.vfsDeletedTempPathFixture
import com.intellij.testFramework.newVirtualDirectory
import com.intellij.testFramework.newVirtualFile
import com.intellij.testFramework.workspaceModel.update
import com.intellij.util.indexing.testEntities.IndexingTestEntity
import com.intellij.workspaceModel.core.fileIndex.impl.ModuleRelatedRootData
import com.intellij.workspaceModel.core.fileIndex.impl.WorkspaceFileIndexImpl
import com.intellij.workspaceModel.ide.NonPersistentEntitySource
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.nio.file.Path

@TestApplication
class CustomContentFileSetTest {
  private val projectDirFixture = vfsDeletedTempPathFixture()
  private val projectFixture = projectFixture(projectDirFixture, openAfterCreation = true)
  private val disposableFixture = disposableFixture()

  private val baseNonProjectDirFixture = vfsDeletedTempPathFixture()
  private val baseNonProjectDir: Path get() = baseNonProjectDirFixture.get()

  private val fileIndex
    get() = WorkspaceFileIndex.getInstance(projectFixture.get())

  private val projectFileIndex
    get() = ProjectFileIndex.getInstance(projectFixture.get())

  private val disposable: Disposable
    get() = disposableFixture.get()

  private lateinit var customContentFileSetRoot: VirtualFile
  private lateinit var module: Module

  @BeforeEach
  fun setUp() {
    customContentFileSetRoot = projectDirFixture.get().newVirtualDirectory("root")
    module = projectFixture.get().createModule()
    WorkspaceFileIndexImpl.EP_NAME.point.registerExtension(CustomContentFileSetContributor(module), disposable)
  }

  @Test
  fun `add and remove entity with custom content file set`() = runBlocking {
    val file = baseNonProjectDir.newVirtualFile("root/a.txt")
    val root = file.parent
    readAction {
      assertFalse(fileIndex.isInContent(root))
      assertIteratedContent(projectFixture.get(), mustNotContain = listOf(root, file))
    }

    WorkspaceModel.getInstance(projectFixture.get()).update {
      val url = root.toVirtualFileUrl(WorkspaceModel.getInstance(projectFixture.get()).getVirtualFileUrlManager())
      it.addEntity(IndexingTestEntity(listOf(url), emptyList(), NonPersistentEntitySource))
    }

    readAction {
      assertTrue(fileIndex.isInContent(file))
      assertEquals(module, projectFileIndex.getModuleForFile(file))
      assertTrue(module.moduleContentScope.contains(file))
      assertFalse(module.moduleScope.contains(file))
      assertIteratedContent(projectFixture.get(), mustContain = listOf(root, file))
    }

    WorkspaceModel.getInstance(projectFixture.get()).update {
      it.removeEntity(it.entities(IndexingTestEntity::class.java).single())
    }

    readAction {
      assertFalse(fileIndex.isInContent(root))
      assertNull(projectFileIndex.getModuleForFile(file))
      assertFalse(module.moduleContentScope.contains(file))
      assertIteratedContent(projectFixture.get(), mustNotContain = listOf(root, file))
    }
  }
  
  private class CustomContentFileSetContributor(private val module: Module) : WorkspaceFileIndexContributor<IndexingTestEntity> {
    override val entityClass: Class<IndexingTestEntity>
      get() = IndexingTestEntity::class.java

    override fun registerFileSets(entity: IndexingTestEntity, registrar: WorkspaceFileSetRegistrar, storage: EntityStorage) {
      for (root in entity.roots) {
        registrar.registerFileSet(root, WorkspaceFileKind.CONTENT, entity, CustomModuleRelatedRootData(module))
      }
    }
  }
  
  private class CustomModuleRelatedRootData(override val module: Module): ModuleRelatedRootData
}