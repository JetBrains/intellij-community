// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.workspaceModel.core.fileIndex

import com.intellij.concurrency.ConcurrentCollectionFactory
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.application.readAction
import com.intellij.openapi.module.Module
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.backend.workspace.WorkspaceModel
import com.intellij.platform.backend.workspace.toVirtualFileUrl
import com.intellij.platform.workspace.jps.entities.DependencyScope
import com.intellij.platform.workspace.jps.entities.LibraryDependency
import com.intellij.platform.workspace.jps.entities.LibraryEntity
import com.intellij.platform.workspace.jps.entities.LibraryId
import com.intellij.platform.workspace.jps.entities.LibraryRoot
import com.intellij.platform.workspace.jps.entities.LibraryRootTypeId
import com.intellij.platform.workspace.jps.entities.LibraryTableId
import com.intellij.platform.workspace.jps.entities.LibraryTypeId
import com.intellij.platform.workspace.jps.entities.ModuleEntity
import com.intellij.platform.workspace.jps.entities.modifyLibraryEntity
import com.intellij.platform.workspace.storage.EntityStorage
import com.intellij.platform.workspace.storage.MutableEntityStorage
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.createModule
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.vfsDeletedTempPathFixture
import com.intellij.testFramework.newVirtualDirectory
import com.intellij.util.indexing.testEntities.IndexableKind2FileSetTestContributor
import com.intellij.util.indexing.testEntities.IndexableKindFileSetTestContributor
import com.intellij.util.indexing.testEntities.IndexingTestEntity
import com.intellij.util.indexing.testEntities.IndexingTestEntity2
import com.intellij.util.indexing.testEntities.ParentTestEntity
import com.intellij.workspaceModel.core.fileIndex.impl.SkipAddingToWatchedRootsData
import com.intellij.workspaceModel.core.fileIndex.impl.WorkspaceFileIndexImpl
import com.intellij.workspaceModel.ide.NonPersistentEntitySource
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals

@TestApplication
class WorkspaceFileIndexListenerTest {

  private val projectDirFixture = vfsDeletedTempPathFixture()
  private val projectFixture = projectFixture(projectDirFixture, openAfterCreation = true)

  @TestDisposable
  private lateinit var disposable: Disposable
  private lateinit var customContentFileSetRoot: VirtualFile
  private lateinit var module: Module

  @BeforeEach
  fun setUp() {
    WorkspaceFileIndexImpl.EP_NAME.point.registerExtension(ParentWorkspaceFileIndexContributor(), disposable)
    WorkspaceFileIndexImpl.EP_NAME.point.registerExtension(IndexableKindFileSetTestContributor(), disposable)
    WorkspaceFileIndexImpl.EP_NAME.point.registerExtension(IndexableKind2FileSetTestContributor(), disposable)
    customContentFileSetRoot = projectDirFixture.get().newVirtualDirectory("root")
    module = projectFixture.get().createModule()


    runBlocking { readAction { WorkspaceFileIndex.getInstance(projectFixture.get()).isInWorkspace(customContentFileSetRoot) } }
  }


  @Test
  fun `listener event for registered file set`() = runBlocking {
    val listener = MyWorkspaceFileIndexListener()
    projectFixture.get().messageBus.connect().subscribe(WorkspaceFileIndexListener.TOPIC, listener)

    val model = WorkspaceModel.getInstance(projectFixture.get())

    val parentEntityRoot = customContentFileSetRoot.toVirtualFileUrl(model.getVirtualFileUrlManager())
    val parent = ParentTestEntity("parent property",
                                  parentEntityRoot,
                                  NonPersistentEntitySource)

    model.update("Add entity") {
      it.addEntity(parent)
    }

    assertEquals(1, listener.registeredFileSets.size)

    assertEquals(parentEntityRoot,
                 listener.registeredFileSets.first().root.toVirtualFileUrl(model.getVirtualFileUrlManager()))
  }


  @Test
  fun `listener event for removed file set`() = runBlocking {
    val listener = MyWorkspaceFileIndexListener()
    projectFixture.get().messageBus.connect().subscribe(WorkspaceFileIndexListener.TOPIC, listener)

    val model = WorkspaceModel.getInstance(projectFixture.get())

    val parentEntityRoot = customContentFileSetRoot.toVirtualFileUrl(model.getVirtualFileUrlManager())
    val parent = ParentTestEntity("parent property",
                                  parentEntityRoot,
                                  NonPersistentEntitySource)

    model.update("Add parent") {
      it.addEntity(parent)
    }
    assertEquals(1, listener.registeredFileSets.size)

    val parentEntity = model.currentSnapshot.entities(ParentTestEntity::class.java).first()

    model.update("Remove entity") {storage ->
      storage.removeEntity(parentEntity)
    }

    assertEquals(1, listener.registeredFileSets.size)

  }

  @Test
  fun `events are deduplicated`() = runBlocking {
    val listener = MyWorkspaceFileIndexListener()
    projectFixture.get().messageBus.connect().subscribe(WorkspaceFileIndexListener.TOPIC, listener)

    val model = WorkspaceModel.getInstance(projectFixture.get())

    val indexable1 = projectDirFixture.get().newVirtualDirectory("indexable1").toVirtualFileUrl(model.getVirtualFileUrlManager())
    val indexable2 = projectDirFixture.get().newVirtualDirectory("indexable2").toVirtualFileUrl(model.getVirtualFileUrlManager())
    val indexable3 = projectDirFixture.get().newVirtualDirectory("indexable3").toVirtualFileUrl(model.getVirtualFileUrlManager())

    model.update("Add IndexingTestEntity with two roots") {
      it.addEntity(IndexingTestEntity(listOf(indexable1, indexable2), emptyList(), NonPersistentEntitySource))
    }
    assertEquals(2, listener.registeredFileSets.size)

    listener.clear()

    model.update("Replace existing IndexingTestEntity with a new one but with different roots") { storage ->
      val replacement = MutableEntityStorage.create()
      replacement addEntity IndexingTestEntity(listOf(indexable2, indexable3), emptyList(), NonPersistentEntitySource)
      storage.replaceBySource({ it is NonPersistentEntitySource}, replacement)
    }

    assertEquals(1, listener.registeredFileSets.size) // only indexable3 was added, indexable2 stayed the same
  }


  @Test
  fun `events from different entity types are not deduplicated`() = runBlocking {
    val listener = MyWorkspaceFileIndexListener()
    projectFixture.get().messageBus.connect().subscribe(WorkspaceFileIndexListener.TOPIC, listener)

    val model = WorkspaceModel.getInstance(projectFixture.get())

    val indexable1 = projectDirFixture.get().newVirtualDirectory("indexable1").toVirtualFileUrl(model.getVirtualFileUrlManager())
    val indexable2 = projectDirFixture.get().newVirtualDirectory("indexable2").toVirtualFileUrl(model.getVirtualFileUrlManager())
    val indexable3 = projectDirFixture.get().newVirtualDirectory("indexable3").toVirtualFileUrl(model.getVirtualFileUrlManager())

    model.update("Add IndexingTestEntity with two roots") {
      it.addEntity(IndexingTestEntity(listOf(indexable1, indexable2), emptyList(), NonPersistentEntitySource))
    }
    assertEquals(2, listener.registeredFileSets.size)

    listener.clear()

    model.update("Replace IndexingTestEntity with IndexingTestEntity2") { storage ->
      val replacement = MutableEntityStorage.create()
      replacement addEntity IndexingTestEntity2(listOf(indexable2, indexable3), emptyList(), NonPersistentEntitySource)
      storage.replaceBySource({ it is NonPersistentEntitySource}, replacement)
    }

    assertEquals(2, listener.registeredFileSets.size)
  }

  @Test
  fun `excluded file sets are deduplicated`() = runBlocking {
    val listener = MyWorkspaceFileIndexListener()
    projectFixture.get().messageBus.connect().subscribe(WorkspaceFileIndexListener.TOPIC, listener)

    val model = WorkspaceModel.getInstance(projectFixture.get())

    val root = projectDirFixture.get().newVirtualDirectory("exclDedupRoot").toVirtualFileUrl(model.getVirtualFileUrlManager())
    val excl1 = projectDirFixture.get().newVirtualDirectory("excl1").toVirtualFileUrl(model.getVirtualFileUrlManager())
    val excl2 = projectDirFixture.get().newVirtualDirectory("excl2").toVirtualFileUrl(model.getVirtualFileUrlManager())
    val excl3 = projectDirFixture.get().newVirtualDirectory("excl3").toVirtualFileUrl(model.getVirtualFileUrlManager())

    model.update("Add IndexingTestEntity with excluded roots") {
      it.addEntity(IndexingTestEntity(listOf(root), listOf(excl1, excl2), NonPersistentEntitySource))
    }

    listener.clear()

    model.update("Replace with different excluded roots") { storage ->
      val replacement = MutableEntityStorage.create()
      replacement addEntity IndexingTestEntity(listOf(root), listOf(excl2, excl3), NonPersistentEntitySource)
      storage.replaceBySource({ it is NonPersistentEntitySource }, replacement)
    }

    assertEquals(0, listener.registeredFileSets.size) // root was deduplicated
    assertEquals(1, listener.removedExclusions.size) // only excl1 was removed, excl2 was deduplicated
  }

  @Test
  fun `excluded file sets from different entity types are not deduplicated`() = runBlocking {
    val listener = MyWorkspaceFileIndexListener()
    projectFixture.get().messageBus.connect().subscribe(WorkspaceFileIndexListener.TOPIC, listener)

    val model = WorkspaceModel.getInstance(projectFixture.get())

    val root = projectDirFixture.get().newVirtualDirectory("exclDiffTypeRoot").toVirtualFileUrl(model.getVirtualFileUrlManager())
    val excl1 = projectDirFixture.get().newVirtualDirectory("exclDiffType1").toVirtualFileUrl(model.getVirtualFileUrlManager())

    model.update("Add IndexingTestEntity with excluded root") {
      it.addEntity(IndexingTestEntity(listOf(root), listOf(excl1), NonPersistentEntitySource))
    }

    listener.clear()

    model.update("Replace with IndexingTestEntity2") { storage ->
      val replacement = MutableEntityStorage.create()
      replacement addEntity IndexingTestEntity2(listOf(root), listOf(excl1), NonPersistentEntitySource)
      storage.replaceBySource({ it is NonPersistentEntitySource }, replacement)
    }

    assertEquals(1, listener.registeredFileSets.size)
  }

  @Test
  fun `no event is fired when entity is replaced with identical configuration`() = runBlocking {
    val listener = MyWorkspaceFileIndexListener()
    projectFixture.get().messageBus.connect().subscribe(WorkspaceFileIndexListener.TOPIC, listener)

    val model = WorkspaceModel.getInstance(projectFixture.get())

    val root = projectDirFixture.get().newVirtualDirectory("noEventRoot").toVirtualFileUrl(model.getVirtualFileUrlManager())
    val excl1 = projectDirFixture.get().newVirtualDirectory("noEventExcl1").toVirtualFileUrl(model.getVirtualFileUrlManager())

    model.update("Add IndexingTestEntity") {
      it.addEntity(IndexingTestEntity(listOf(root), listOf(excl1), NonPersistentEntitySource))
    }

    listener.clear()

    model.update("Replace with identical entity") { storage ->
      val replacement = MutableEntityStorage.create()
      replacement addEntity IndexingTestEntity(listOf(root), listOf(excl1), NonPersistentEntitySource)
      storage.replaceBySource({ it is NonPersistentEntitySource }, replacement)
    }

    assertEquals(0, listener.eventCount.get()) // no event fired because everything was deduplicated
  }

  @Test
  fun `library changes only publish new roots for scanning`() = timeoutRunBlocking {
    val listener = MyWorkspaceFileIndexListener()
    projectFixture.get().messageBus.connect(disposable).subscribe(WorkspaceFileIndexListener.TOPIC, listener)

    val model = WorkspaceModel.getInstance(projectFixture.get())
    val urlManager = model.getVirtualFileUrlManager()
    val classes = projectDirFixture.get().newVirtualDirectory("libraryClasses")
    val sources = projectDirFixture.get().newVirtualDirectory("librarySources")
    val added = projectDirFixture.get().newVirtualDirectory("addedLibraryClasses")
    val libraryId = LibraryId("testLibrary", LibraryTableId.ProjectLibraryTableId)
    val libraryRoots = listOf(
      LibraryRoot(classes.toVirtualFileUrl(urlManager), LibraryRootTypeId.COMPILED),
      LibraryRoot(sources.toVirtualFileUrl(urlManager), LibraryRootTypeId.SOURCES),
    )

    model.update("Add library and module dependency") { storage ->
      storage addEntity LibraryEntity(libraryId.name, libraryId.tableId, libraryRoots, NonPersistentEntitySource)
      val dependency = LibraryDependency(libraryId, false, DependencyScope.COMPILE)
      storage addEntity ModuleEntity("libraryConsumer", listOf(dependency), NonPersistentEntitySource)
    }
    assertEquals(setOf(classes, sources), listener.registeredFileSets.map { it.root }.toSet())
    listener.clear()

    model.update("Change library metadata") { storage ->
      storage.modifyLibraryEntity(storage.resolve(libraryId)!!) {
        typeId = LibraryTypeId("testLibraryType")
      }
    }
    assertEquals(0, listener.registeredFileSets.size)
    listener.clear()

    model.update("Add a library root") { storage ->
      storage.modifyLibraryEntity(storage.resolve(libraryId)!!) {
        roots.add(LibraryRoot(added.toVirtualFileUrl(urlManager), LibraryRootTypeId.COMPILED))
      }
    }
    assertEquals(listOf(added), listener.registeredFileSets.map { it.root })
  }

  @Test
  fun `no duplicated filesets after dirty files update`() = runBlocking {
    val listener = MyWorkspaceFileIndexListener()
    projectFixture.get().messageBus.connect().subscribe(WorkspaceFileIndexListener.TOPIC, listener)

    val model = WorkspaceModel.getInstance(projectFixture.get())

    val root = projectDirFixture.get().newVirtualDirectory("dirtyRoot")
    model.update("Add IndexingTestEntity") {
      it.addEntity(IndexingTestEntity(listOf(root.toVirtualFileUrl(model.getVirtualFileUrlManager())), emptyList(), NonPersistentEntitySource))
    }

    listener.clear()

    edtWriteAction {
      root.rename(null, "dirtyRootRenamed")
    }

    assertEquals(0, listener.eventCount.get())
  }

  private class MyWorkspaceFileIndexListener : WorkspaceFileIndexListener {
    val registeredFileSets = ConcurrentCollectionFactory.createConcurrentSet<WorkspaceFileSet>()
    val removedExclusions = ConcurrentCollectionFactory.createConcurrentSet<VirtualFile>()
    val eventCount = AtomicInteger(0)

    override fun workspaceFileIndexChanged(event: WorkspaceFileIndexChangedEvent) {
      eventCount.incrementAndGet()
      event.registeredFileSets.forEach {
        registeredFileSets.add(it)
      }
      event.removedExclusions.forEach {
        removedExclusions.add(it)
      }
    }

    fun clear() {
      registeredFileSets.clear()
      removedExclusions.clear()
      eventCount.set(0)
    }
  }


  private class ParentWorkspaceFileIndexContributor : WorkspaceFileIndexContributor<ParentTestEntity> {

    override val entityClass: Class<ParentTestEntity>
      get() = ParentTestEntity::class.java

    override fun registerFileSets(entity: ParentTestEntity, registrar: WorkspaceFileSetRegistrar, storage: EntityStorage) {
      registrar.registerFileSet(entity.parentEntityRoot, WorkspaceFileKind.CONTENT, entity, object : SkipAddingToWatchedRootsData {})
    }
  }
}
