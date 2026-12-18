// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.workspaceModel.core.fileIndex

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.readAction
import com.intellij.openapi.module.Module
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.backend.workspace.WorkspaceModel
import com.intellij.platform.backend.workspace.toVirtualFileUrl
import com.intellij.platform.workspace.storage.EntityStorage
import com.intellij.testFramework.createModule
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.vfsDeletedTempPathFixture
import com.intellij.testFramework.newVirtualDirectory
import com.intellij.util.containers.sequenceOfNotNull
import com.intellij.util.indexing.testEntities.ChildTestEntity
import com.intellij.util.indexing.testEntities.ChildTestEntityBuilder
import com.intellij.util.indexing.testEntities.ParentTestEntity
import com.intellij.util.indexing.testEntities.ParentTestEntityBuilder
import com.intellij.util.indexing.testEntities.SiblingEntity
import com.intellij.util.indexing.testEntities.SiblingEntityBuilder
import com.intellij.workspaceModel.core.fileIndex.impl.SkipAddingToWatchedRootsData
import com.intellij.workspaceModel.core.fileIndex.impl.WorkspaceFileIndexImpl
import com.intellij.workspaceModel.ide.NonPersistentEntitySource
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertNull
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals

/**
 * This test should not be removed if WorkspaceFileIndexContributor.getDependenciesOnOtherEntities is removed
 * Instead, it needs to be fixed, and we need to make sure that WorkspaceFileIndexContributor.registerFileSets is called for parent/child entities
 */
@TestApplication
class WorkspaceFileIndexContributorDependenciesTest {

  private val projectDirFixture = vfsDeletedTempPathFixture()
  private val projectFixture = projectFixture(projectDirFixture, openAfterCreation = true)

  private val childWorkspaceFileIndexContributor = ChildWorkspaceFileIndexContributor()
  private val parentWorkspaceFileIndexContributor = ParentWorkspaceFileIndexContributor()

  @TestDisposable
  private lateinit var disposable: Disposable
  private lateinit var customContentFileSetRoot: VirtualFile
  private lateinit var module: Module


  @BeforeEach
  fun setUp() {
    WorkspaceFileIndexImpl.EP_NAME.point.registerExtension(childWorkspaceFileIndexContributor, disposable)
    WorkspaceFileIndexImpl.EP_NAME.point.registerExtension(parentWorkspaceFileIndexContributor, disposable)
    customContentFileSetRoot = projectDirFixture.get().newVirtualDirectory("root")
    module = projectFixture.get().createModule()
    // initialize index before the test
    runBlocking { readAction { WorkspaceFileIndex.getInstance(projectFixture.get()).isInWorkspace(customContentFileSetRoot) } }
    // initialize model
    val model = WorkspaceModel.getInstance(projectFixture.get())
    val parent = ParentTestEntity("parent property",
                                  customContentFileSetRoot.toVirtualFileUrl(model.getVirtualFileUrlManager()),
                                  NonPersistentEntitySource)
      .also { it.child = ChildTestEntity("child property", NonPersistentEntitySource) }
      .also { it.secondChild = SiblingEntity("sibling property", NonPersistentEntitySource) }

    runBlocking {
      model.update("Add parent") {
        it.addEntity(parent)
      }
    }
  }

  @Test
  fun `child contributor should be called after parent update`() = runBlocking {
    val model = WorkspaceModel.getInstance(projectFixture.get())
    val parentEntity = model.currentSnapshot.entities(ParentTestEntity::class.java).single()

    model.update("Update parent") {
      it.modifyEntity(ParentTestEntityBuilder::class.java, parentEntity) {
        customParentProperty = "new parent value"
      }
    }

    assertEquals("new parent value",
                 childWorkspaceFileIndexContributor.latestParentProperty,
                 "ChildWorkspaceFileIndexContributor should be called")
  }


  @Test
  fun `parent contributor should be called after child update`() = runBlocking {
    val model = WorkspaceModel.getInstance(projectFixture.get())
    val childEntity = model.currentSnapshot.entities(ChildTestEntity::class.java).single()

    model.update("Update child") {
      it.modifyEntity(ChildTestEntityBuilder::class.java, childEntity) {
        customChildProperty = "new child value"
      }
    }

    assertEquals("new child value",
                 parentWorkspaceFileIndexContributor.latestChildProperty,
                 "ParentWorkspaceFileIndexContributor should be called")
  }

  @Test
  fun `child contributor should be called after its relative update`() = runBlocking {
    val model = WorkspaceModel.getInstance(projectFixture.get())
    val siblingEntity = model.currentSnapshot.entities(SiblingEntity::class.java).single()

    model.update("Update sibling") {
      it.modifyEntity(SiblingEntityBuilder::class.java, siblingEntity) {
        customSiblingProperty = "new sibling property value"
      }
    }

    assertEquals("new sibling property value",
                 childWorkspaceFileIndexContributor.latestSiblingProperty,
                 "ChildWorkspaceFileIndexContributor should be called")
  }

  @Test
  fun `child contributor should be called after its relative removed`() = runBlocking {
    val model = WorkspaceModel.getInstance(projectFixture.get())
    val siblingEntity = model.currentSnapshot.entities(SiblingEntity::class.java).single()

    childWorkspaceFileIndexContributor.numberOfCalls.set(0)

    assertEquals("sibling property", childWorkspaceFileIndexContributor.latestSiblingProperty)

    model.update("Remove sibling") {
      it.removeEntity(siblingEntity)
    }

    assertNull(childWorkspaceFileIndexContributor.latestSiblingProperty)
  }

  @Test
  fun `child contributor should be called after its relative added`() = runBlocking {
    val model = WorkspaceModel.getInstance(projectFixture.get())

    val newParentEntity = ParentTestEntity("new parent property",
                                           customContentFileSetRoot.toVirtualFileUrl(model.getVirtualFileUrlManager()),
                                           NonPersistentEntitySource) {
      child = ChildTestEntity("new child property", NonPersistentEntitySource)
    }

    assertEquals("sibling property", childWorkspaceFileIndexContributor.latestSiblingProperty)
    childWorkspaceFileIndexContributor.numberOfCalls.set(0)

    val newSiblingEntity = SiblingEntity("new sibling property", NonPersistentEntitySource) {
      parent = newParentEntity
    }

    model.update("Add sibling") {
      it.addEntity(newSiblingEntity)
    }

    assertEquals("new sibling property", childWorkspaceFileIndexContributor.latestSiblingProperty)
  }

  private class ChildWorkspaceFileIndexContributor : WorkspaceFileIndexContributor<ChildTestEntity> {
    var latestParentProperty: String? = null
    var latestSiblingProperty: String? = null
    val numberOfCalls = AtomicInteger(0)

    override val entityClass: Class<ChildTestEntity>
      get() = ChildTestEntity::class.java

    override val dependenciesOnOtherEntities: List<DependencyDescription<ChildTestEntity>>
      get() = listOf(
        DependencyDescription.OnParent(ParentTestEntity::class.java) { sequenceOfNotNull(it.child) },
        DependencyDescription.OnArbitraryEntity(SiblingEntity::class.java) { sequenceOfNotNull(it.parent.child) }
      )

    override fun registerFileSets(entity: ChildTestEntity, registrar: WorkspaceFileSetRegistrar, storage: EntityStorage) {
      numberOfCalls.incrementAndGet()
      latestParentProperty = entity.parent.customParentProperty
      latestSiblingProperty = entity.parent.secondChild?.customSiblingProperty
    }
  }

  private class ParentWorkspaceFileIndexContributor : WorkspaceFileIndexContributor<ParentTestEntity> {
    var latestChildProperty: String? = null

    override val entityClass: Class<ParentTestEntity>
      get() = ParentTestEntity::class.java

    override val dependenciesOnOtherEntities: List<DependencyDescription<ParentTestEntity>>
      get() = listOf(
        DependencyDescription.OnChild(ChildTestEntity::class.java) { it.parent }
      )

    override fun registerFileSets(entity: ParentTestEntity, registrar: WorkspaceFileSetRegistrar, storage: EntityStorage) {
      latestChildProperty = entity.child?.customChildProperty
      registrar.registerFileSet(entity.parentEntityRoot, WorkspaceFileKind.CUSTOM, entity, object : SkipAddingToWatchedRootsData {})
    }
  }
}
