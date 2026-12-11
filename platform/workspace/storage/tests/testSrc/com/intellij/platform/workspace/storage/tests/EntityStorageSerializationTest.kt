// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.workspace.storage.tests

import com.intellij.platform.workspace.storage.SerializationResult
import com.intellij.platform.workspace.storage.entities
import com.intellij.platform.workspace.storage.impl.ImmutableEntityStorageImpl
import com.intellij.platform.workspace.storage.impl.MutableEntityStorageImpl
import com.intellij.platform.workspace.storage.impl.assertConsistency
import com.intellij.platform.workspace.storage.impl.serialization.EntityStorageSerializerImpl
import com.intellij.platform.workspace.storage.impl.url.VirtualFileUrlManagerImpl
import com.intellij.platform.workspace.storage.testEntities.entities.ChildEntity
import com.intellij.platform.workspace.storage.testEntities.entities.CollectionFieldEntity
import com.intellij.platform.workspace.storage.testEntities.entities.Container
import com.intellij.platform.workspace.storage.testEntities.entities.DeepContainer
import com.intellij.platform.workspace.storage.testEntities.entities.DeepSealedOne
import com.intellij.platform.workspace.storage.testEntities.entities.DescriptorInstance
import com.intellij.platform.workspace.storage.testEntities.entities.EntityWithSoftLinks
import com.intellij.platform.workspace.storage.testEntities.entities.MySealedClassOne
import com.intellij.platform.workspace.storage.testEntities.entities.MySealedClassTwo
import com.intellij.platform.workspace.storage.testEntities.entities.MySealedInterfaceOne
import com.intellij.platform.workspace.storage.testEntities.entities.MySealedInterfaceTwo
import com.intellij.platform.workspace.storage.testEntities.entities.MySource
import com.intellij.platform.workspace.storage.testEntities.entities.OneEntityWithSymbolicId
import com.intellij.platform.workspace.storage.testEntities.entities.ParentEntity
import com.intellij.platform.workspace.storage.testEntities.entities.ProjectModelTestEntity
import com.intellij.platform.workspace.storage.testEntities.entities.SampleEntity
import com.intellij.platform.workspace.storage.testEntities.entities.SampleEntitySource
import com.intellij.platform.workspace.storage.testEntities.entities.SealedContainer
import com.intellij.platform.workspace.storage.testEntities.entities.TooDeepContainer
import com.intellij.platform.workspace.storage.testEntities.entities.WithSealedEntity
import com.intellij.platform.workspace.storage.testEntities.entities.modifySampleEntity
import com.intellij.platform.workspace.storage.url.VirtualFileUrlManager
import com.intellij.workspaceModel.ide.impl.WorkspaceModelCacheSerializer.PluginAwareEntityTypesResolver
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class EntityStorageSerializationTest {
  private lateinit var virtualFileManager: VirtualFileUrlManager

  @BeforeEach
  fun setUp() {
    virtualFileManager = VirtualFileUrlManagerImpl()
  }

  @Test
  fun `simple model serialization`() {
    val builder = createEmptyBuilder()
    builder addEntity SampleEntity(false, "MyEntity", ArrayList(), HashMap(), virtualFileManager.storeAndGet("file:///tmp"),
                                   SampleEntitySource("test"))

    SerializationRoundTripChecker.verifyPSerializationRoundTrip(builder.toSnapshot(), virtualFileManager)
  }

  @Test
  fun `serialization works after the warm up`() {
    EntityStorageSerializerImpl.warmUp(PluginAwareEntityTypesResolver)

    val builder = createEmptyBuilder()
    builder addEntity SampleEntity(false, "MyEntity", ArrayList(), HashMap(), virtualFileManager.storeAndGet("file:///tmp"),
                                   SampleEntitySource("test"))

    SerializationRoundTripChecker.verifyPSerializationRoundTrip(builder.toSnapshot(), virtualFileManager)
  }

  @Test
  fun `entity properties serialization`() {
    val builder = createEmptyBuilder()
    mutableSetOf("c", "d")
    VirtualFileUrlManagerImpl()
    builder addEntity SampleEntity(false, stringProperty = "MyEntity",
                                   stringListProperty = mutableListOf("a", "b"),
                                   stringMapProperty = HashMap(), fileProperty = virtualFileManager.storeAndGet("file:///tmp"),
                                   entitySource = SampleEntitySource("test"))

    SerializationRoundTripChecker.verifyPSerializationRoundTrip(builder.toSnapshot(), virtualFileManager)
  }

  @Test
  fun `serialization works with kotlin buildList and other collections`() {
    val virtualFileManager: VirtualFileUrlManager = VirtualFileUrlManagerImpl()
    val builder = createEmptyBuilder()
    val stringListProperty = buildList {
      this.add("a")
      this.add("b")
    }
    val stringMapProperty = buildMap {
      put("ab", "bc")
      put("bc", "ce")
    }
    val entity = SampleEntity(false, "MyEntity", stringListProperty,
                              stringMapProperty, virtualFileManager.storeAndGet("file:///tmp"), SampleEntitySource("test"))
    builder.addEntity(entity)

    val setProperty = buildSet {
      this.add(1)
      this.add(2)
      this.add(2)
    }
    builder.addEntity(CollectionFieldEntity(setProperty, listOf("one", "two", "three"), MySource))
    builder.addEntity(CollectionFieldEntity(setOf(1, 2, 3, 3, 4), listOf("one", "two", "three"), MySource))

    val serializer = EntityStorageSerializerImpl(PluginAwareEntityTypesResolver, VirtualFileUrlManagerImpl(), ijBuildVersion = "")

    withTempFile { file ->
      val result = serializer.serializeCache(file, builder.toSnapshot())
      assertTrue(result is SerializationResult.Success)
    }
  }

  @Test
  fun `serialization fails on unknown lists in dataclasses`() {

    val builder = createEmptyBuilder()


    val entity = builder addEntity OneEntityWithSymbolicId("Data", MySource)
    val symbolicId = entity.symbolicId

    val weirdList = object : ArrayList<Container>() {
    }
    weirdList.add(Container(symbolicId))

    val softLinkEntity = EntityWithSoftLinks(symbolicId,
                                             listOf(symbolicId),
                                             Container(symbolicId),
                                             listOf(Container(symbolicId)),
                                             listOf(TooDeepContainer(listOf(DeepContainer(weirdList, symbolicId)))),
                                             SealedContainer.BigContainer(symbolicId),
                                             listOf(SealedContainer.SmallContainer(symbolicId)),
                                             "Hello",
                                             listOf("Hello"),
                                             DeepSealedOne.DeepSealedTwo.DeepSealedThree.DeepSealedFour(symbolicId),
                                             MySource
    )

    builder addEntity softLinkEntity

    val serializer = EntityStorageSerializerImpl(PluginAwareEntityTypesResolver, VirtualFileUrlManagerImpl(), ijBuildVersion = "")

    withTempFile { file ->
      val result = serializer.serializeCache(file, builder.toSnapshot())
      assertFalse(result is SerializationResult.Success)
    }
  }

  @Test
  fun `entity uuid serialization`() {
    val virtualFileManager: VirtualFileUrlManager = VirtualFileUrlManagerImpl()
    val builder = createEmptyBuilder()
    val entity = SampleEntity(false, "MyEntity", emptyList(),
                              emptyMap(), virtualFileManager.storeAndGet("file:///tmp"), SampleEntitySource("test")) {
      randomUUID = UUID.fromString("58e0a7d7-eebc-11d8-9669-0800200c9a66")
    }
    builder.addEntity(entity)

    SerializationRoundTripChecker.verifyPSerializationRoundTrip(builder.toSnapshot(), virtualFileManager)
  }

  @Test
  fun `serialization with version changing`() {
    val builder = createEmptyBuilder()
    builder addEntity SampleEntity(false, "MyEntity", ArrayList(), HashMap(), VirtualFileUrlManagerImpl().storeAndGet("file:///tmp"),
                                   SampleEntitySource("test"))

    val serializer = EntityStorageSerializerImpl(PluginAwareEntityTypesResolver, VirtualFileUrlManagerImpl(), ijBuildVersion = "")
    val deserializer = EntityStorageSerializerImpl(PluginAwareEntityTypesResolver, VirtualFileUrlManagerImpl(), ijBuildVersion = "")
      .also { it.serializerDataFormatVersion = "XYZ" }

    withTempFile { file ->
      serializer.serializeCache(file, builder.toSnapshot())

      val deserialized = (deserializer.deserializeCache(file).getOrThrow() as? MutableEntityStorageImpl)?.toSnapshot()
      Assertions.assertNull(deserialized)
    }
  }

  @Test
  fun `serialization with ij build version changing`() {
    val builder = createEmptyBuilder()
    builder addEntity ParentEntity("Data", MySource) {
      this.child = ChildEntity("Child", MySource)
    }

    val serializer = EntityStorageSerializerImpl(PluginAwareEntityTypesResolver, VirtualFileUrlManagerImpl(), ijBuildVersion = "One")
    val deserializer =
      EntityStorageSerializerImpl(PluginAwareEntityTypesResolver, VirtualFileUrlManagerImpl(), ijBuildVersion = "Two")

    withTempFile { file ->
      serializer.serializeCache(file, builder.toSnapshot())

      val deserialized = (deserializer.deserializeCache(file).getOrThrow() as? MutableEntityStorageImpl)?.toSnapshot()
      assertNotNull(deserialized)
      assertEquals("Data", deserialized.entities<ParentEntity>().single().parentData)
    }
  }

  @Test
  fun `broken serialization without ij build version changing`() {
    val builder = createEmptyBuilder()
    builder addEntity ParentEntity("Data", MySource) {
      this.child = ChildEntity("Child", MySource)
    }

    val serializer = EntityStorageSerializerImpl(PluginAwareEntityTypesResolver, VirtualFileUrlManagerImpl(), ijBuildVersion = "One")
    val deserializer =
      EntityStorageSerializerImpl(PluginAwareEntityTypesResolver, VirtualFileUrlManagerImpl(), ijBuildVersion = "One")

    withTempFile { file ->
      builder.refs.oneToOneContainer.clear()
      assertThrows<Throwable> {
        // Check that we really broke the builder
        builder.assertConsistency()
      }
      val brokenSnapshot = builder.toSnapshot()
      serializer.serializeCache(file, brokenSnapshot)

      val cacheDeserializationResult = deserializer.deserializeCache(file)
      assertTrue(cacheDeserializationResult.isSuccess)
      val deserialized = cacheDeserializationResult.getOrThrow()
      // Check the missed issue
      assertThrows<Throwable> {
        deserialized!!.assertConsistency()
      }
    }
  }

  @Test
  fun `broken serialization with ij build version changing`() {
    val builder = createEmptyBuilder()
    builder addEntity ParentEntity("Data", MySource) {
      this.child = ChildEntity("Child", MySource)
    }

    val serializer = EntityStorageSerializerImpl(PluginAwareEntityTypesResolver, VirtualFileUrlManagerImpl(), ijBuildVersion = "One")
    val deserializer =
      EntityStorageSerializerImpl(PluginAwareEntityTypesResolver, VirtualFileUrlManagerImpl(), ijBuildVersion = "Two")

    withTempFile { file ->
      builder.refs.oneToOneContainer.clear()
      assertThrows<Throwable> {
        // Check that we really broke the builder
        builder.assertConsistency()
      }
      val brokenSnapshot = builder.toSnapshot()
      serializer.serializeCache(file, brokenSnapshot)

      val cacheDeserializationResult = deserializer.deserializeCache(file)
      assertTrue(cacheDeserializationResult.isFailure)
    }
  }

  @Test
  fun `serializer version`() {
    // The kryo registration table below records `virtualFileUrlImplementationClass`,
    // and this test is the canary which forces a serialization version bump.
    val serializer = EntityStorageSerializerImpl(PluginAwareEntityTypesResolver, VirtualFileUrlManagerImpl(), ijBuildVersion = "")

    val (kryo, _) = serializer.createKryo()

    val registration = (10..1_000)
      .mapNotNull {
        kryo.getRegistration(it)?.type?.name?.replace("$",
                                                      "#") // '$' is not convenient to be saved in expected string, so let's replace it with '#'
      }
      .joinToString(separator = "\n")

    assertEquals(expectedKryoRegistration, registration,
                 """
                   |Have you changed kryo registration? Update the version number! (And this test)
                   |Existing result:
                   |=========
                   |
                   |$registration
                   |
                   |=========
                 """.trimMargin())
  }

  @Test
  fun `immutable serializer version prefix`() {
    val serializer = EntityStorageSerializerImpl(PluginAwareEntityTypesResolver, VirtualFileUrlManagerImpl(), ijBuildVersion = "")

    val serializationVersionNumber = "[1-9][0-9]*".toRegex().find(serializer.serializerDataFormatVersion)?.value
    val serializationVersionPrefix = serializationVersionNumber?.let {
      serializer.serializerDataFormatVersion.substringBefore(serializationVersionNumber)
    }

    assertEquals(usedCacheVersionPrefixes.last(), serializationVersionPrefix,
                 "Have you changed serialization version prefix? Add the new prefix to the usedCacheVersionPrefixes list!")

    assertContentEquals(usedCacheVersionPrefixes, usedCacheVersionPrefixes.distinct(),
                        "Version prefix of the cache ${serializationVersionPrefix} was used previously. Add the new version prefix!")
  }

  @Test
  fun `serialize empty lists`() {
    val virtualFileManager = VirtualFileUrlManagerImpl()
    val serializer = EntityStorageSerializerImpl(PluginAwareEntityTypesResolver, virtualFileManager, ijBuildVersion = "")

    val builder = createEmptyBuilder()

    // Do not replace ArrayList() with emptyList(). This must be a new object for this test
    builder addEntity CollectionFieldEntity(emptySet(), ArrayList(), MySource)

    withTempFile { file ->
      serializer.serializeCache(file, builder.toSnapshot())
    }
  }

  @Test
  fun `serialize abstract`() {
    val virtualFileManager = VirtualFileUrlManagerImpl()
    val serializer = EntityStorageSerializerImpl(PluginAwareEntityTypesResolver, virtualFileManager, ijBuildVersion = "")

    val builder = createEmptyBuilder()

    builder addEntity SampleEntity(false, "myString", ArrayList(), HashMap(), VirtualFileUrlManagerImpl().storeAndGet("file:///tmp"),
                                   SampleEntitySource("test"))

    withTempFile { file ->
      val result = serializer.serializeCache(file, builder.toSnapshot())
      assertTrue(result is SerializationResult.Success)
    }
  }

  @Test
  fun `serialize rider like`() {
    val virtualFileManager = VirtualFileUrlManagerImpl()
    val serializer = EntityStorageSerializerImpl(PluginAwareEntityTypesResolver, virtualFileManager, ijBuildVersion = "")

    val builder = createEmptyBuilder()

    builder.addEntity(ProjectModelTestEntity("info", DescriptorInstance("info"), MySource))

    withTempFile { file ->
      val result = serializer.serializeCache(file, builder.toSnapshot())
      assertTrue(result is SerializationResult.Success)
    }
  }

  @Test
  fun `cache loaded without the change log equals the cache loaded with it`() {
    val serializer = EntityStorageSerializerImpl(PluginAwareEntityTypesResolver, virtualFileManager, ijBuildVersion = "")

    val builder = createEmptyBuilder()
    builder addEntity SampleEntity(false, "MyEntity", ArrayList(), HashMap(), virtualFileManager.storeAndGet("file:///tmp"),
                                   SampleEntitySource("test"))
    builder addEntity ParentEntity("Data", MySource) {
      this.child = ChildEntity("Child", MySource)
    }

    withTempFile { file ->
      serializer.serializeCache(file, builder.toSnapshot())

      val withChangeLog = serializer.deserializeCache(file, populateChangeLog = true).getOrThrow() as MutableEntityStorageImpl
      val withoutChangeLog = serializer.deserializeCache(file, populateChangeLog = false).getOrThrow() as MutableEntityStorageImpl
      assertTrue(withChangeLog.hasChanges())
      assertFalse(withoutChangeLog.hasChanges())

      val expected = withChangeLog.toSnapshot() as ImmutableEntityStorageImpl
      val actual = withoutChangeLog.toSnapshot() as ImmutableEntityStorageImpl
      actual.assertConsistency()
      SerializationRoundTripChecker.assertStorageEquals(expected, actual)
    }
  }

  @Test
  fun `snapshot of a cache loaded without the change log keeps a later change of the builder`() {
    val serializer = EntityStorageSerializerImpl(PluginAwareEntityTypesResolver, virtualFileManager, ijBuildVersion = "")

    val builder = createEmptyBuilder()
    builder addEntity SampleEntity(false, "MyEntity", ArrayList(), HashMap(), virtualFileManager.storeAndGet("file:///tmp"),
                                   SampleEntitySource("test"))

    withTempFile { file ->
      serializer.serializeCache(file, builder.toSnapshot())

      val loaded = serializer.deserializeCache(file, populateChangeLog = false).getOrThrow() as MutableEntityStorageImpl
      loaded addEntity SampleEntity(false, "Added", ArrayList(), HashMap(), virtualFileManager.storeAndGet("file:///tmp/added"),
                                    SampleEntitySource("test"))
      assertEquals(1, loaded.collectChanges().values.sumOf { it.size })

      val snapshot = loaded.toSnapshot() as ImmutableEntityStorageImpl
      snapshot.assertConsistency()
      assertEquals(setOf("MyEntity", "Added"), snapshot.entities<SampleEntity>().map { it.stringProperty }.toSet())
    }
  }

  @Test
  fun `snapshot of a cache loaded without the change log keeps a modify and a remove of cached entities`() {
    val serializer = EntityStorageSerializerImpl(PluginAwareEntityTypesResolver, virtualFileManager, ijBuildVersion = "")

    val builder = createEmptyBuilder()
    builder addEntity SampleEntity(false, "ToModify", ArrayList(), HashMap(), virtualFileManager.storeAndGet("file:///tmp/modify"),
                                   SampleEntitySource("test"))
    builder addEntity SampleEntity(false, "ToRemove", ArrayList(), HashMap(), virtualFileManager.storeAndGet("file:///tmp/remove"),
                                   SampleEntitySource("test"))
    builder addEntity ParentEntity("Data", MySource) {
      this.child = ChildEntity("Child", MySource)
    }

    withTempFile { file ->
      serializer.serializeCache(file, builder.toSnapshot())

      val loaded = serializer.deserializeCache(file, populateChangeLog = false).getOrThrow() as MutableEntityStorageImpl
      val toModify = loaded.entities<SampleEntity>().single { it.stringProperty == "ToModify" }
      loaded.modifySampleEntity(toModify) { stringProperty = "Modified" }
      loaded.removeEntity(loaded.entities<SampleEntity>().single { it.stringProperty == "ToRemove" })
      loaded.removeEntity(loaded.entities<ParentEntity>().single())
      assertTrue(loaded.hasChanges())

      val snapshot = loaded.toSnapshot() as ImmutableEntityStorageImpl
      snapshot.assertConsistency()
      assertEquals(setOf("Modified"), snapshot.entities<SampleEntity>().map { it.stringProperty }.toSet())
      assertEquals(0, snapshot.entities<ParentEntity>().count())
      assertEquals(0, snapshot.entities<ChildEntity>().count())
    }
  }

  @Test
  fun `read broken cache`() {
    val virtualFileManager = VirtualFileUrlManagerImpl()
    val serializer = EntityStorageSerializerImpl(PluginAwareEntityTypesResolver, virtualFileManager, ijBuildVersion = "")

    val builder = createEmptyBuilder()

    builder addEntity SampleEntity(false, "myString", ArrayList(), HashMap(), VirtualFileUrlManagerImpl().storeAndGet("file:///tmp"),
                                   SampleEntitySource("test"))

    withTempFile { file ->
      serializer.serializeCache(file, builder.toSnapshot())

      // Remove random byte from a serialised store
      Files.write(file, Files.readAllBytes(file).filterIndexed { i, _ -> i != 3 }.toByteArray())
      val result = serializer.deserializeCache(file)
      Assertions.assertNull(result.getOrNull())
    }
  }

  @Test
  fun `empty entity family serialization`() {
    val builder = createEmptyBuilder()

    val entity = builder addEntity SampleEntity(
      false, stringProperty = "MyEntity",
      stringListProperty = mutableListOf("a", "b"),
      stringMapProperty = HashMap(), fileProperty = virtualFileManager.storeAndGet("file:///tmp"),
      entitySource = SampleEntitySource("test")
    )

    builder addEntity CollectionFieldEntity(hashSetOf(1, 2, 3), arrayListOf("1", "2", "3"), MySource)

    builder.removeEntity(entity)

    SerializationRoundTripChecker.verifyPSerializationRoundTrip(builder.toSnapshot(), virtualFileManager)
  }

  @Test
  fun `entities with sealed classes and interfaces`() {
    val builder = createEmptyBuilder()

    builder addEntity WithSealedEntity(
      listOf(MySealedClassOne("1"), MySealedClassTwo("2")),
      listOf(MySealedInterfaceOne("1"), MySealedInterfaceTwo("2")),
      MySource,
    )

    val (_, deserialized) = SerializationRoundTripChecker.verifyPSerializationRoundTrip(builder.toSnapshot(), virtualFileManager)
    val withSealedEntity = deserialized.entities<WithSealedEntity>().single()

    assertEquals("1", (withSealedEntity.classes.first() as MySealedClassOne).info)
    assertEquals("2", (withSealedEntity.classes.last() as MySealedClassTwo).info)
    assertEquals("1", (withSealedEntity.interfaces.first() as MySealedInterfaceOne).info)
    assertEquals("2", (withSealedEntity.interfaces.last() as MySealedInterfaceTwo).info)
  }

  @Test
  fun `duplicate final value objects are interned on deserialization`() {
    val builder = createEmptyBuilder()

    val source1 = SampleEntitySource("shared-source")
    val source2 = SampleEntitySource("shared-source")
    Assertions.assertNotSame(source1, source2)

    builder addEntity SampleEntity(false, "First", ArrayList(), HashMap(), virtualFileManager.storeAndGet("file:///tmp/1"), source1)
    builder addEntity SampleEntity(true, "Second", ArrayList(), HashMap(), virtualFileManager.storeAndGet("file:///tmp/2"), source2)

    val sharedRef = MySealedClassTwo("shared")
    builder addEntity WithSealedEntity(
      listOf(MySealedClassOne("dup"), MySealedClassOne("dup"), MySealedClassTwo("shared"), sharedRef, sharedRef),
      listOf(MySealedInterfaceOne("iface"), MySealedInterfaceOne("iface")),
      MySource,
    )

    val (_, deserialized) = SerializationRoundTripChecker.verifyPSerializationRoundTrip(builder.toSnapshot(), virtualFileManager)

    val deserializedSources = deserialized.entities<SampleEntity>().map { it.entitySource }.toList()
    assertEquals(2, deserializedSources.size)
    Assertions.assertSame(deserializedSources[0], deserializedSources[1])

    val withSealed = deserialized.entities<WithSealedEntity>().single()
    Assertions.assertSame(withSealed.classes[0], withSealed.classes[1])
    Assertions.assertSame(withSealed.classes[2], withSealed.classes[3])
    Assertions.assertSame(withSealed.classes[3], withSealed.classes[4])
    Assertions.assertSame(withSealed.interfaces[0], withSealed.interfaces[1])
  }
}

/**
 * Stores previously used serialization version prefixes in the [EntityStorageSerializerImpl.serializerDataFormatVersion] to check immutability
 */
private val usedCacheVersionPrefixes: List<String> = listOf("v", "version")

// Use '#' instead of '$' to separate the subclass of the class
private val expectedKryoRegistration = """
  com.intellij.platform.workspace.storage.impl.url.VirtualFileUrlImpl
  com.google.common.collect.HashMultimap
  com.intellij.platform.workspace.storage.impl.containers.Int2IntWithDefaultMap
  com.intellij.platform.workspace.storage.ConnectionId
  com.intellij.platform.workspace.storage.impl.ImmutableEntitiesBarrel
  com.intellij.platform.workspace.storage.impl.ChildEntityId
  com.intellij.platform.workspace.storage.impl.ParentEntityId
  it.unimi.dsi.fastutil.objects.ObjectOpenHashSet
  com.intellij.platform.workspace.storage.impl.indices.SymbolicIdInternalIndex
  com.intellij.platform.workspace.storage.impl.indices.EntityStorageInternalIndex
  com.intellij.platform.workspace.storage.impl.indices.ImmutableMultimapStorageIndex
  com.intellij.platform.workspace.storage.impl.containers.BidirectionalLongMultiMap
  it.unimi.dsi.fastutil.objects.Object2ObjectOpenCustomHashMap
  com.intellij.platform.workspace.storage.impl.serialization.TypeInfo
  java.util.List
  java.util.Set
  java.util.Map
  [Ljava.lang.Object;
  kotlin.collections.ArrayDeque
  kotlin.collections.EmptyList
  kotlin.collections.EmptyMap
  kotlin.collections.EmptySet
  kotlin.collections.builders.ListBuilder
  kotlin.collections.builders.MapBuilder
  kotlin.collections.builders.SetBuilder
  java.util.ArrayList
  java.util.LinkedList
  java.util.Stack
  java.util.Vector
  java.util.HashSet
  java.util.EnumSet
  java.util.TreeSet
  java.util.HashMap
  java.util.TreeMap
  java.util.EnumMap
  java.util.Hashtable
  java.util.WeakHashMap
  java.util.IdentityHashMap
  java.util.concurrent.ConcurrentHashMap
  com.intellij.util.SmartList
  java.util.LinkedHashMap
  com.intellij.platform.workspace.storage.impl.containers.BidirectionalSetMap
  com.intellij.util.containers.BidirectionalMultiMap
  com.google.common.collect.HashBiMap
  java.util.LinkedHashSet
  com.intellij.platform.workspace.storage.impl.containers.LinkedBidirectionalMap
  it.unimi.dsi.fastutil.objects.Object2ObjectOpenHashMap
  kotlinx.collections.immutable.implementations.immutableMap.PersistentHashMap
  kotlinx.collections.immutable.implementations.immutableSet.PersistentHashSet
  com.intellij.platform.workspace.storage.impl.containers.MutableWorkspaceList
  com.intellij.platform.workspace.storage.impl.containers.MutableWorkspaceSet
  java.util.Arrays#ArrayList
  [B
  com.intellij.platform.workspace.storage.impl.ImmutableEntityFamily
  com.intellij.platform.workspace.storage.impl.indices.VirtualFileIndex
  [I
  kotlin.Pair
  com.intellij.platform.workspace.storage.impl.indices.TwoPropertiesVfu
  com.intellij.platform.workspace.storage.impl.serialization.SerializableEntityId
  com.intellij.platform.workspace.storage.impl.RefsTable
  com.intellij.platform.workspace.storage.impl.references.ImmutableOneToOneContainer
  com.intellij.platform.workspace.storage.impl.references.ImmutableOneToManyContainer
  com.intellij.platform.workspace.storage.impl.references.ImmutableAbstractOneToOneContainer
  com.intellij.platform.workspace.storage.impl.references.ImmutableOneToAbstractManyContainer
  com.intellij.platform.workspace.storage.impl.containers.MutableIntIntUniqueBiMap
  com.intellij.platform.workspace.storage.impl.containers.MutableNonNegativeIntIntBiMap
  com.intellij.platform.workspace.storage.impl.containers.MutableNonNegativeIntIntMultiMap#ByList
  com.intellij.platform.workspace.storage.impl.ChangeEntry#AddEntity
  com.intellij.platform.workspace.storage.impl.ChangeEntry#RemoveEntity
  com.intellij.platform.workspace.storage.impl.ChangeEntry#ReplaceEntity
  com.intellij.platform.workspace.storage.impl.ChangeEntry#ReplaceEntity#Data
  com.intellij.platform.workspace.storage.impl.ChangeEntry#ReplaceEntity#References
  com.intellij.platform.workspace.storage.impl.serialization.CacheMetadata
  com.intellij.platform.workspace.storage.impl.serialization.CacheMetadata#Id
  com.intellij.platform.workspace.storage.impl.serialization.CacheMetadata#SerializableTypeMetadata
  com.intellij.platform.workspace.storage.metadata.model.StorageTypeMetadata
  com.intellij.platform.workspace.storage.metadata.model.EntityMetadata
  com.intellij.platform.workspace.storage.metadata.model.StorageClassMetadata
  com.intellij.platform.workspace.storage.metadata.model.FinalClassMetadata
  com.intellij.platform.workspace.storage.metadata.model.FinalClassMetadata#ClassMetadata
  com.intellij.platform.workspace.storage.metadata.model.FinalClassMetadata#ObjectMetadata
  com.intellij.platform.workspace.storage.metadata.model.FinalClassMetadata#EnumClassMetadata
  com.intellij.platform.workspace.storage.metadata.model.FinalClassMetadata#KnownClass
  com.intellij.platform.workspace.storage.metadata.model.ExtendableClassMetadata
  com.intellij.platform.workspace.storage.metadata.model.ExtendableClassMetadata#AbstractClassMetadata
  com.intellij.platform.workspace.storage.metadata.model.PropertyMetadata
  com.intellij.platform.workspace.storage.metadata.model.OwnPropertyMetadata
  com.intellij.platform.workspace.storage.metadata.model.ExtPropertyMetadata
  com.intellij.platform.workspace.storage.metadata.model.ValueTypeMetadata
  com.intellij.platform.workspace.storage.metadata.model.ValueTypeMetadata#ParameterizedType
  com.intellij.platform.workspace.storage.metadata.model.ValueTypeMetadata#SimpleType
  com.intellij.platform.workspace.storage.metadata.model.ValueTypeMetadata#SimpleType#PrimitiveType
  com.intellij.platform.workspace.storage.metadata.model.ValueTypeMetadata#SimpleType#CustomType
  com.intellij.platform.workspace.storage.metadata.model.ValueTypeMetadata#EntityReference
  com.intellij.platform.workspace.storage.ConnectionId#ConnectionType
  java.util.Collections#UnmodifiableCollection
  java.util.Collections#UnmodifiableSet
  java.util.Collections#UnmodifiableRandomAccessList
  java.util.Collections#UnmodifiableMap
  java.util.Collections#EmptyList
  java.util.Collections#EmptyMap
  java.util.Collections#EmptySet
  java.util.Collections#SingletonList
  java.util.Collections#SingletonMap
  java.util.Collections#SingletonSet
  com.intellij.util.containers.ContainerUtilRt#EmptyList
  com.intellij.util.containers.MostlySingularMultiMap#EmptyMap
  com.intellij.util.containers.MultiMap#EmptyMap
  java.util.UUID
""".trimIndent()

private inline fun withTempFile(task: (file: Path) -> Unit) {
  val file = Files.createTempFile("", "")
  try {
    task(file)
  }
  finally {
    Files.deleteIfExists(file)
  }
}
