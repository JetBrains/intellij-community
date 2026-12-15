// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.workspace.storage.tests

import com.intellij.platform.workspace.storage.impl.ImmutableEntityStorageImpl
import com.intellij.platform.workspace.storage.impl.WorkspaceEntityBase
import com.intellij.platform.workspace.storage.impl.createEntityId
import com.intellij.platform.workspace.storage.impl.indices.VirtualFileIndex
import com.intellij.platform.workspace.storage.impl.url.VirtualFileUrlManagerImpl
import com.intellij.platform.workspace.storage.instrumentation.MutableEntityStorageInstrumentation
import com.intellij.platform.workspace.storage.testEntities.entities.DataClassWithVfus
import com.intellij.platform.workspace.storage.testEntities.entities.EntityWithDataClassWithVfu
import com.intellij.platform.workspace.storage.testEntities.entities.EntityWithUnindexedVfu
import com.intellij.platform.workspace.storage.testEntities.entities.ListVFUEntity
import com.intellij.platform.workspace.storage.testEntities.entities.NullableVFUEntity
import com.intellij.platform.workspace.storage.testEntities.entities.SampleEntitySource
import com.intellij.platform.workspace.storage.testEntities.entities.VFUEntity
import com.intellij.platform.workspace.storage.testEntities.entities.VFUEntitySource
import com.intellij.platform.workspace.storage.testEntities.entities.VFUWithTwoPropertiesEntity
import com.intellij.platform.workspace.storage.testEntities.entities.modifyEntityWithDataClassWithVfu
import com.intellij.platform.workspace.storage.testEntities.entities.modifyNullableVFUEntity
import com.intellij.platform.workspace.storage.testEntities.entities.modifyVFUEntity
import com.intellij.platform.workspace.storage.toBuilder
import com.intellij.platform.workspace.storage.url.VirtualFileUrl
import com.intellij.platform.workspace.storage.url.VirtualFileUrlManager
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.collections.immutable.PersistentSet
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@TestApplication
class VirtualFileIndexTest {
  private lateinit var virtualFileManager: VirtualFileUrlManager

  @BeforeEach
  fun setUp() {
    virtualFileManager = VirtualFileUrlManagerImpl()
  }

  @Test
  fun `add entity with not null vfu`() {
    val fileUrl = "/user/opt/app/a.txt"
    val builder = createEmptyBuilder()
    val entity = builder addEntity VFUEntity("hello", virtualFileManager.storeAndGet(fileUrl), SampleEntitySource("test"))
    assertEquals(fileUrl, entity.fileProperty.url)
    assertEquals(entity.fileProperty,
                 builder.indexes.virtualFileIndex.getVirtualFiles((entity as WorkspaceEntityBase).id).first())
  }

  @Test
  fun `change virtual file url`() {
    val fileUrl = "/user/opt/app/a.txt"
    val fileUrl2 = "/user/opt/app/b.txt"
    val fileUrl3 = "/user/opt/app/c.txt"
    val builder = createEmptyBuilder()
    val entity = builder addEntity VFUEntity("hello", virtualFileManager.storeAndGet(fileUrl), SampleEntitySource("test"))
    assertEquals(fileUrl, entity.fileProperty.url)

    val modifiedEntity = builder.modifyVFUEntity(entity) {
      this.fileProperty = virtualFileManager.storeAndGet(fileUrl2)
      this.fileProperty = virtualFileManager.storeAndGet(fileUrl3)
    }
    assertEquals(fileUrl3, modifiedEntity.fileProperty.url)
    modifiedEntity as WorkspaceEntityBase
    val virtualFiles = builder.indexes.virtualFileIndex.getVirtualFiles(modifiedEntity.id)
    assertEquals(1, virtualFiles.size)
    assertEquals(modifiedEntity.fileProperty, virtualFiles.first())
  }

  @Test
  fun `add entity with nullable vfu`() {
    val builder = createEmptyBuilder()
    val entity = builder addEntity NullableVFUEntity("hello", SampleEntitySource("test")) {
      fileProperty = null
    }
    assertNull(entity.fileProperty)
    assertTrue(builder.indexes.virtualFileIndex.getVirtualFiles((entity as WorkspaceEntityBase).id).isEmpty())
  }

  @Test
  fun `add entity with nullable vfu then set it`() {
    val builder = createEmptyBuilder()
    val entity = builder addEntity NullableVFUEntity("hello", SampleEntitySource("test")) {
      fileProperty = null
    }
    assertNull(entity.fileProperty)
    assertTrue(builder.indexes.virtualFileIndex.getVirtualFiles((entity as WorkspaceEntityBase).id).isEmpty())

    val fileUrl1 = "/user/opt/app/a.txt"
    val fileUrl2 = "/user/opt/app/b.txt"
    val modifiedEntity = builder.modifyNullableVFUEntity(entity) {
      this.fileProperty = virtualFileManager.storeAndGet(fileUrl1)
      this.fileProperty = virtualFileManager.storeAndGet(fileUrl2)
    }
    assertEquals(fileUrl2, modifiedEntity.fileProperty?.url)
    modifiedEntity as WorkspaceEntityBase
    val virtualFiles = builder.indexes.virtualFileIndex.getVirtualFiles(modifiedEntity.id)
    assertEquals(1, virtualFiles.size)
    assertEquals(modifiedEntity.fileProperty, virtualFiles.first())
  }

  @Test
  fun `add entity with two properties`() {
    val fileUrl = "/user/opt/app/a.txt"
    val secondUrl = "/user/opt/app/b.txt"
    val builder = createEmptyBuilder()
    val entity = builder addEntity VFUWithTwoPropertiesEntity("hello",
                                                              virtualFileManager.storeAndGet(fileUrl),
                                                              virtualFileManager.storeAndGet(secondUrl), SampleEntitySource("test"))
    entity as WorkspaceEntityBase
    assertEquals(fileUrl, entity.fileProperty.url)
    assertEquals(secondUrl, entity.secondFileProperty.url)

    val virtualFiles = builder.indexes.virtualFileIndex.getVirtualFiles(entity.id)
    assertEquals(2, virtualFiles.size)
    assertTrue(virtualFiles.contains(entity.fileProperty))
    assertTrue(virtualFiles.contains(entity.secondFileProperty))
  }

  @Test
  fun `add entity with vfu list`() {
    val fileUrlList = listOf("/user/a.txt", "/user/opt/app/a.txt", "/user/opt/app/b.txt")
    val builder = createEmptyBuilder()
    val entity =
      builder addEntity ListVFUEntity("hello", fileUrlList.map { virtualFileManager.storeAndGet(it) }, SampleEntitySource("test"))
    assertEquals(fileUrlList, entity.fileProperty.map { it.url }.sorted())
    assertEquals(fileUrlList.size, builder.indexes.virtualFileIndex.getVirtualFiles((entity as WorkspaceEntityBase).id).size)
  }

  @Test
  fun `add entity to diff`() {
    val fileUrlA = "/user/opt/app/a.txt"
    val fileUrlB = "/user/opt/app/b.txt"
    val builder = createEmptyBuilder()
    val entityA = builder addEntity VFUEntity("bar", virtualFileManager.storeAndGet(fileUrlA), SampleEntitySource("test"))
    entityA as WorkspaceEntityBase
    assertEquals(fileUrlA, entityA.fileProperty.url)
    assertEquals(entityA.fileProperty, builder.indexes.virtualFileIndex.getVirtualFiles(entityA.id).first())

    val diff = createBuilderFrom(builder.toSnapshot())
    val entityB = diff addEntity VFUEntity("foo", virtualFileManager.storeAndGet(fileUrlB), SampleEntitySource("test"))
    entityB as WorkspaceEntityBase
    assertEquals(fileUrlB, entityB.fileProperty.url)
    assertEquals(entityA.fileProperty, diff.indexes.virtualFileIndex.getVirtualFiles(entityA.id).first())
    assertEquals(entityB.fileProperty, diff.indexes.virtualFileIndex.getVirtualFiles(entityB.id).first())

    assertTrue(builder.indexes.virtualFileIndex.getVirtualFiles(entityB.id).isEmpty())
    builder.applyChangesFrom(diff)

    assertEquals(entityA.fileProperty, builder.indexes.virtualFileIndex.getVirtualFiles(entityA.id).first())
    assertEquals(entityB.fileProperty, builder.indexes.virtualFileIndex.getVirtualFiles(entityB.id).first())
  }

  @Test
  fun `mutating a builder does not change the index of the snapshot it was created from`() {
    // `vfu2EntityId` is copied shallowly in `startWrite`, so a builder and the snapshot it came from share
    // the inner per-url maps until the builder copies one on write. Entities sharing a single url exercise
    // that sharing: both records live in the same inner map.
    val sharedVfu = virtualFileManager.storeAndGet("/user/opt/app/shared.txt")
    val builder = createEmptyBuilder()
    builder addEntity VFUEntity("first", sharedVfu, SampleEntitySource("test"))
    builder addEntity VFUEntity("second", sharedVfu, SampleEntitySource("test"))

    val snapshot = builder.toSnapshot() as ImmutableEntityStorageImpl
    assertEquals(2, snapshot.getVirtualFileUrlIndex().findEntitiesByUrl(sharedVfu).count())

    val diff = createBuilderFrom(snapshot)
    diff.removeEntity(diff.entities(VFUEntity::class.java).single { it.data == "first" })

    assertEquals(1, diff.getVirtualFileUrlIndex().findEntitiesByUrl(sharedVfu).count())
    assertEquals(2, snapshot.getVirtualFileUrlIndex().findEntitiesByUrl(sharedVfu).count())
    snapshot.indexes.virtualFileIndex.assertConsistency()

    // The other direction: adding a record for a url the snapshot already indexes.
    val addingDiff = createBuilderFrom(snapshot)
    addingDiff addEntity VFUEntity("third", sharedVfu, SampleEntitySource("test"))

    assertEquals(3, addingDiff.getVirtualFileUrlIndex().findEntitiesByUrl(sharedVfu).count())
    assertEquals(2, snapshot.getVirtualFileUrlIndex().findEntitiesByUrl(sharedVfu).count())
    snapshot.indexes.virtualFileIndex.assertConsistency()
  }

  @Test
  fun `remove entity from diff`() {
    val fileUrlA = "/user/opt/app/a.txt"
    val fileUrlB = "/user/opt/app/b.txt"
    val builder = createEmptyBuilder()
    val entityA = builder addEntity VFUEntity("bar", virtualFileManager.storeAndGet(fileUrlA), SampleEntitySource("test"))
    val entityB = builder addEntity VFUEntity("foo", virtualFileManager.storeAndGet(fileUrlB), SampleEntitySource("test"))
    entityA as WorkspaceEntityBase
    entityB as WorkspaceEntityBase
    assertEquals(entityA.fileProperty, builder.indexes.virtualFileIndex.getVirtualFiles(entityA.id).first())
    assertEquals(entityB.fileProperty, builder.indexes.virtualFileIndex.getVirtualFiles(entityB.id).first())

    val diff = createBuilderFrom(builder.toSnapshot())
    assertEquals(entityA.fileProperty, diff.indexes.virtualFileIndex.getVirtualFiles(entityA.id).first())
    assertEquals(entityB.fileProperty, diff.indexes.virtualFileIndex.getVirtualFiles(entityB.id).first())

    diff.removeEntity(entityB.from(diff))
    assertEquals(entityA.fileProperty, diff.indexes.virtualFileIndex.getVirtualFiles(entityA.id).first())
    assertTrue(diff.indexes.virtualFileIndex.getVirtualFiles(entityB.id).isEmpty())
    assertEquals(entityB.fileProperty, builder.indexes.virtualFileIndex.getVirtualFiles(entityB.id).first())
    builder.applyChangesFrom(diff)

    assertEquals(entityA.fileProperty, builder.indexes.virtualFileIndex.getVirtualFiles(entityA.id).first())
    assertTrue(builder.indexes.virtualFileIndex.getVirtualFiles(entityB.id).isEmpty())
  }

  @Test
  fun `update entity in diff`() {
    val fileUrlA = "/user/opt/app/a.txt"
    val fileUrlB = "/user/opt/app/b.txt"
    val fileUrlC = "/user/opt/app/c.txt"
    val builder = createEmptyBuilder()
    val entityA = builder addEntity VFUEntity("bar", virtualFileManager.storeAndGet(fileUrlA), SampleEntitySource("test"))
    var entityB = builder addEntity VFUEntity("foo", virtualFileManager.storeAndGet(fileUrlB), SampleEntitySource("test"))
    entityA as WorkspaceEntityBase
    entityB as WorkspaceEntityBase
    assertEquals(entityA.fileProperty, builder.indexes.virtualFileIndex.getVirtualFiles(entityA.id).first())
    assertEquals(entityB.fileProperty, builder.indexes.virtualFileIndex.getVirtualFiles(entityB.id).first())

    val diff = createBuilderFrom(builder.toSnapshot())
    assertEquals(entityA.fileProperty, diff.indexes.virtualFileIndex.getVirtualFiles(entityA.id).first())
    var virtualFile = diff.indexes.virtualFileIndex.getVirtualFiles(entityB.id)
    assertNotNull(virtualFile)
    assertEquals(fileUrlB, entityB.fileProperty.url)
    assertEquals(entityB.fileProperty, virtualFile.first())

    entityB = diff.modifyVFUEntity((entityB as VFUEntity).from(diff)) {
      fileProperty = virtualFileManager.storeAndGet(fileUrlC)
    }
    assertEquals(entityA.fileProperty, diff.indexes.virtualFileIndex.getVirtualFiles(entityA.id).first())

    entityB as WorkspaceEntityBase
    virtualFile = diff.indexes.virtualFileIndex.getVirtualFiles(entityB.id)
    assertNotNull(virtualFile)
    assertEquals(fileUrlC, entityB.fileProperty.url)
    assertEquals(fileUrlC, virtualFile.first().url)
    assertNotEquals(fileUrlB, entityB.fileProperty.url)
    assertEquals(entityB.fileProperty, virtualFile.first())
    builder.applyChangesFrom(diff)

    assertEquals(entityA.fileProperty, builder.indexes.virtualFileIndex.getVirtualFiles(entityA.id).first())
    virtualFile = builder.indexes.virtualFileIndex.getVirtualFiles(entityB.id)
    assertNotNull(virtualFile)
    assertEquals(fileUrlC, entityB.fileProperty.url)
    assertEquals(fileUrlC, virtualFile.first().url)
    assertNotEquals(fileUrlB, entityB.fileProperty.url)
    assertEquals(entityB.fileProperty, virtualFile.first())
  }

  private class VfuGenerator(private val manager: VirtualFileUrlManager) {
    private var _counter = 0
    val counter: Int
      get() = _counter

    fun getVfus(n: Int): List<VirtualFileUrl> {
      return (0..<n).map {
        manager.storeAndGet("/user/opt/app/${_counter++}.txt")
      }
    }

    fun getVfu(): VirtualFileUrl {
      return manager.storeAndGet("/user/opt/app/${_counter++}.txt")
    }
  }

  @Test
  fun `add entity with data classes`() {
    val builder = createEmptyBuilder()
    val vfuGenerator = VfuGenerator(virtualFileManager)
    val dataClasses = (1..3).map {
      val singleUrl = vfuGenerator.getVfu()
      val fiveUrls = vfuGenerator.getVfus(5)
      DataClassWithVfus(singleUrl, fiveUrls)
    }
    val entity = builder addEntity EntityWithDataClassWithVfu(
      dataClasses.first(),
      dataClasses.drop(1),
      SampleEntitySource("test")
    )
    val virtualFiles = builder.indexes.virtualFileIndex.getVirtualFiles((entity as WorkspaceEntityBase).id)
    assertTrue(virtualFiles.isNotEmpty())
    assertEquals(vfuGenerator.counter, virtualFiles.size)
  }

  @Test
  fun `change entity with data classes`() {
    val builder = createEmptyBuilder()
    val vfuGenerator = VfuGenerator(virtualFileManager)
    val dataClasses = (1..3).map {
      val singleUrl = vfuGenerator.getVfu()
      val fiveUrls = vfuGenerator.getVfus(5)
      DataClassWithVfus(singleUrl, fiveUrls)
    }
    val entity = builder addEntity EntityWithDataClassWithVfu(
      dataClasses.first(),
      dataClasses.drop(1),
      SampleEntitySource("test")
    )

    val snapshot = builder.toSnapshot() as ImmutableEntityStorageImpl
    val vfuToChange = dataClasses.last().vfus.last()
    assertEquals(1, snapshot.getVirtualFileUrlIndex().findEntitiesByUrl(vfuToChange).count())

    val newBuilder = snapshot.toBuilder()
    val newVfu = vfuGenerator.getVfu()
    val newEntity = newBuilder.modifyEntityWithDataClassWithVfu(entity) {
      val theDataClass = listOfDataClass.removeLast()
      val changed = theDataClass.copy(vfus = theDataClass.vfus.dropLast(1) + newVfu)
      listOfDataClass.add(changed)
    }

    val newSnapshot = newBuilder.toSnapshot() as ImmutableEntityStorageImpl
    assertEquals(1, newSnapshot.getVirtualFileUrlIndex().findEntitiesByUrl(newVfu).count())
    assertEquals(newEntity, newSnapshot.getVirtualFileUrlIndex().findEntitiesByUrl(newVfu).single())
    assertEquals(0, newSnapshot.getVirtualFileUrlIndex().findEntitiesByUrl(vfuToChange).count())

    val virtualFiles = newSnapshot.indexes.virtualFileIndex.getVirtualFiles((newEntity as WorkspaceEntityBase).id)
    assertTrue(virtualFiles.isNotEmpty())
    assertEquals(vfuGenerator.counter - 1, virtualFiles.size)
  }

  @Test
  fun `add entity with unindexed vfus`() {
    val builder = createEmptyBuilder()
    val vfuGenerator = VfuGenerator(virtualFileManager)
    val indexedVfu = vfuGenerator.getVfu()
    val indexedDataClass = DataClassWithVfus(vfuGenerator.getVfu(), vfuGenerator.getVfus(2))
    val indexedCount = vfuGenerator.counter
    val unindexedVfu = vfuGenerator.getVfu()
    val unindexedDataClass = DataClassWithVfus(vfuGenerator.getVfu(), vfuGenerator.getVfus(2))

    val entity =
      builder addEntity EntityWithUnindexedVfu(indexedVfu, unindexedVfu, indexedDataClass, unindexedDataClass, SampleEntitySource("test"))
    entity as WorkspaceEntityBase

    val virtualFiles = builder.indexes.virtualFileIndex.getVirtualFiles(entity.id)
    assertEquals(indexedCount, virtualFiles.size)
    assertTrue(virtualFiles.contains(indexedVfu))
    assertTrue(virtualFiles.contains(indexedDataClass.vfus.first()))
    assertFalse(virtualFiles.contains(unindexedVfu))
    assertFalse(virtualFiles.contains(unindexedDataClass.vfus.first()))

    val snapshot = builder.toSnapshot()
    val vfuIndex = snapshot.getVirtualFileUrlIndex()
    assertEquals(1, vfuIndex.findEntitiesByUrl(indexedVfu).count())
    assertEquals(0, vfuIndex.findEntitiesByUrl(unindexedVfu).count())
    assertEquals(1, vfuIndex.findEntitiesByUrl(indexedDataClass.vfus.first()).count())
    assertEquals(0, vfuIndex.findEntitiesByUrl(unindexedDataClass.vfus.first()).count())
    assertEquals(1, vfuIndex.findEntitiesByUrl(indexedDataClass.vfu).count())
    assertEquals(0, vfuIndex.findEntitiesByUrl(unindexedDataClass.vfu).count())
  }

  @Test
  fun `new urls are the urls that the original storage does not hold`() {
    val oldUrl = virtualFileManager.storeAndGet("/user/opt/app/old.txt")
    val newUrl = virtualFileManager.storeAndGet("/user/opt/app/new.txt")
    val sourceUrl = virtualFileManager.storeAndGet("/user/opt/app/source.xml")
    val original = createEmptyBuilder()
    original addEntity VFUEntity("old", oldUrl, SampleEntitySource("test"))

    val builder = original.toSnapshot().toBuilder() as MutableEntityStorageInstrumentation
    builder.trackNewVirtualFileUrls()
    builder.removeEntity(builder.entities(VFUEntity::class.java).single())
    builder addEntity VFUEntity("old again", oldUrl, SampleEntitySource("test"))
    builder addEntity VFUEntity("new", newUrl, VFUEntitySource(sourceUrl))

    assertEquals(setOf(newUrl), builder.getNewVirtualFileUrlsSet())
  }

  @Test
  fun `new urls include the urls of applied changes`() {
    val newUrl = virtualFileManager.storeAndGet("/user/opt/app/new.txt")
    val changes = createEmptyBuilder()
    changes addEntity VFUEntity("new", newUrl, SampleEntitySource("test"))

    val builder = createEmptyBuilder().toSnapshot().toBuilder() as MutableEntityStorageInstrumentation
    builder.trackNewVirtualFileUrls()
    builder.applyChangesFrom(changes)

    assertEquals(setOf(newUrl), builder.getNewVirtualFileUrlsSet())
  }

  @Test
  fun `a builder collects no new urls by default`() {
    val builder = createEmptyBuilder()
    builder addEntity VFUEntity("new", virtualFileManager.storeAndGet("/user/opt/app/new.txt"), SampleEntitySource("test"))

    assertEquals(emptySet(), builder.getNewVirtualFileUrlsSet())
  }

  @Test
  fun singleUrlUsesUrlValueWithoutPropertyName() {
    val index = VirtualFileIndex.MutableVirtualFileIndex.from(VirtualFileIndex())
    val entityId = createEntityId(0, 1)
    val url = virtualFileManager.storeAndGet("/user/opt/app/1.txt")

    index.index(entityId, setOf(url))

    assertEquals(url, index.entityId2VirtualFileUrl[entityId])
    assertTrue(index.vfu2EntityId[url]!!.contains(entityId))
    index.assertConsistency()
  }

  @Test
  fun `replacing URL set updates both indexes and removes empty entries`() {
    val index = VirtualFileIndex.MutableVirtualFileIndex.from(VirtualFileIndex())
    val entityId = createEntityId(0, 1)
    val url1 = virtualFileManager.storeAndGet("/user/opt/app/1.txt")
    val url2 = virtualFileManager.storeAndGet("/user/opt/app/2.txt")
    val url3 = virtualFileManager.storeAndGet("/user/opt/app/3.txt")
    val url4 = virtualFileManager.storeAndGet("/user/opt/app/4.txt")

    index.index(entityId, setOf(url1, url2))
    assertTrue(index.entityId2VirtualFileUrl[entityId] is Pair<*, *>)
    assertEquals(setOf(url1, url2), index.getVirtualFiles(entityId))
    index.assertConsistency()

    index.index(entityId, setOf(url2, url3))
    assertTrue(index.entityId2VirtualFileUrl[entityId] is Pair<*, *>)
    assertEquals(setOf(url2, url3), index.getVirtualFiles(entityId))
    assertNull(index.vfu2EntityId[url1])
    assertTrue(index.vfu2EntityId[url2]!!.contains(entityId))
    assertTrue(index.vfu2EntityId[url3]!!.contains(entityId))
    index.assertConsistency()

    index.index(entityId, setOf(url2, url3, url4))
    assertTrue(index.entityId2VirtualFileUrl[entityId] is Set<*>)
    assertEquals(setOf(url2, url3, url4), index.getVirtualFiles(entityId))
    assertNull(index.vfu2EntityId[url1])
    assertTrue(index.vfu2EntityId[url2]!!.contains(entityId))
    assertTrue(index.vfu2EntityId[url3]!!.contains(entityId))
    assertTrue(index.vfu2EntityId[url4]!!.contains(entityId))
    index.assertConsistency()

    index.index(entityId, emptySet())
    assertNull(index.entityId2VirtualFileUrl[entityId])
    assertNull(index.vfu2EntityId[url2])
    assertNull(index.vfu2EntityId[url3])
    index.assertConsistency()
  }

  @Test
  fun `single and new URL updates preserve index and tracking`() {
    val index = VirtualFileIndex.MutableVirtualFileIndex.from(VirtualFileIndex())
    val entityId = createEntityId(0, 1)
    val secondEntityId = createEntityId(0, 2)
    val url1 = virtualFileManager.storeAndGet("/user/opt/app/1.txt")
    val url2 = virtualFileManager.storeAndGet("/user/opt/app/2.txt")
    val url3 = virtualFileManager.storeAndGet("/user/opt/app/3.txt")
    val url4 = virtualFileManager.storeAndGet("/user/opt/app/4.txt")
    val url5 = virtualFileManager.storeAndGet("/user/opt/app/5.txt")
    index.trackNewUrls()
    val vfuSet = HashSet<VirtualFileUrl>()

    index.index(entityId, setOf(url1))
    index.assertConsistency()
    vfuSet.add(url1)
    assertEquals(setOf(url1), index.getNewUrls())

    index.index(entityId, setOf(url1))
    index.assertConsistency()
    assertEquals(vfuSet, index.getVirtualFiles(entityId))
    assertEquals(vfuSet, index.getNewUrls())

    index.index(entityId, setOf(url2))
    index.assertConsistency()
    // A URL that left the index again can be in the result, so url1 stays
    vfuSet.add(url2)
    assertNull(index.vfu2EntityId[url1])
    assertTrue(index.vfu2EntityId[url2]!!.contains(entityId))
    assertEquals(vfuSet, index.getNewUrls())

    index.index(entityId, setOf(url3))
    index.assertConsistency()
    vfuSet.add(url3)
    assertNull(index.vfu2EntityId[url2])
    assertTrue(index.vfu2EntityId[url3]!!.contains(entityId))
    assertEquals(vfuSet, index.getNewUrls())

    index.index(entityId, emptySet())
    index.assertConsistency()
    assertNull(index.entityId2VirtualFileUrl[entityId])
    assertNull(index.vfu2EntityId[url3])
    assertEquals(vfuSet, index.getNewUrls())

    index.index(secondEntityId, setOf(url4, url4, url5))
    index.assertConsistency()
    vfuSet.add(url4)
    vfuSet.add(url5)
    assertEquals(setOf(url4, url5), index.getVirtualFiles(secondEntityId))
    assertEquals(1, index.vfu2EntityId[url4]!!.size)
    assertTrue(index.vfu2EntityId[url4]!!.contains(secondEntityId))
    assertTrue(index.vfu2EntityId[url5]!!.contains(secondEntityId))
    assertEquals(vfuSet, index.getNewUrls())
  }

  @Test
  fun `serialization round trip preserves Set for three URLs`() {
    val urls = (1..3).map { virtualFileManager.storeAndGet("/user/opt/app/$it.txt") }
    val builder = createEmptyBuilder()
    val entity = builder addEntity ListVFUEntity("hello", urls, SampleEntitySource("test"))
    val entityId = (entity as WorkspaceEntityBase).id

    val snapshot = builder.toSnapshot() as ImmutableEntityStorageImpl
    assertTrue(snapshot.indexes.virtualFileIndex.entityId2VirtualFileUrl[entityId] is Set<*>)

    val (_, deserialized) = SerializationRoundTripChecker.verifyPSerializationRoundTrip(snapshot, virtualFileManager)
    deserialized as ImmutableEntityStorageImpl
    assertTrue(deserialized.indexes.virtualFileIndex.entityId2VirtualFileUrl[entityId] is Set<*>)
    assertEquals(urls.toSet(), deserialized.indexes.virtualFileIndex.getVirtualFiles(entityId))
  }

  @Test
  fun `serialization round trip preserves Pair for two URLs`() {
    val fileUrl = virtualFileManager.storeAndGet("/user/opt/app/a.txt")
    val secondUrl = virtualFileManager.storeAndGet("/user/opt/app/b.txt")
    val builder = createEmptyBuilder()
    val entity = builder addEntity VFUWithTwoPropertiesEntity("hello", fileUrl, secondUrl, SampleEntitySource("test"))
    val entityId = (entity as WorkspaceEntityBase).id

    val snapshot = builder.toSnapshot() as ImmutableEntityStorageImpl
    assertTrue(snapshot.indexes.virtualFileIndex.entityId2VirtualFileUrl[entityId] is Pair<*, *>)

    val (_, deserialized) = SerializationRoundTripChecker.verifyPSerializationRoundTrip(snapshot, virtualFileManager)
    deserialized as ImmutableEntityStorageImpl
    assertTrue(deserialized.indexes.virtualFileIndex.entityId2VirtualFileUrl[entityId] is Pair<*, *>)
    assertEquals(setOf(fileUrl, secondUrl), deserialized.indexes.virtualFileIndex.getVirtualFiles(entityId))
  }

  @Test
  fun `serialization round trip preserves VirtualFileUrl for a single URLs`() {
    val fileUrl = virtualFileManager.storeAndGet("/user/opt/app/a.txt")
    val builder = createEmptyBuilder()
    val entity = builder addEntity VFUEntity("hello", fileUrl, SampleEntitySource("test"))
    val entityId = (entity as WorkspaceEntityBase).id

    val snapshot = builder.toSnapshot() as ImmutableEntityStorageImpl
    assertTrue(snapshot.indexes.virtualFileIndex.entityId2VirtualFileUrl[entityId] is VirtualFileUrl)

    val (_, deserialized) = SerializationRoundTripChecker.verifyPSerializationRoundTrip(snapshot, virtualFileManager)
    deserialized as ImmutableEntityStorageImpl
    assertTrue(deserialized.indexes.virtualFileIndex.entityId2VirtualFileUrl[entityId] is VirtualFileUrl)
    assertEquals(setOf(fileUrl), deserialized.indexes.virtualFileIndex.getVirtualFiles(entityId))
  }
  
  private fun MutableEntityStorageInstrumentation.getNewVirtualFileUrlsSet(): Set<VirtualFileUrl> = (this.getVirtualFileUrlIndex() as VirtualFileIndex.MutableVirtualFileIndex).getNewUrls()
}
