// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("ReplacePutWithAssignment")

package com.intellij.platform.workspace.storage.impl.serialization

import com.esotericsoftware.kryo.kryo5.Kryo
import com.esotericsoftware.kryo.kryo5.KryoException
import com.esotericsoftware.kryo.kryo5.io.Input
import com.esotericsoftware.kryo.kryo5.io.Output
import com.esotericsoftware.kryo.kryo5.objenesis.strategy.StdInstantiatorStrategy
import com.esotericsoftware.kryo.kryo5.util.MapReferenceResolver
import com.intellij.openapi.diagnostic.logger
import com.intellij.platform.diagnostic.telemetry.JPS
import com.intellij.platform.diagnostic.telemetry.TelemetryManager
import com.intellij.platform.diagnostic.telemetry.helpers.Milliseconds
import com.intellij.platform.diagnostic.telemetry.helpers.MillisecondsMeasurer
import com.intellij.platform.workspace.storage.EntitySource
import com.intellij.platform.workspace.storage.EntityStorageSerializer
import com.intellij.platform.workspace.storage.EntityTypesResolver
import com.intellij.platform.workspace.storage.ImmutableEntityStorage
import com.intellij.platform.workspace.storage.MutableEntityStorage
import com.intellij.platform.workspace.storage.SerializationResult
import com.intellij.platform.workspace.storage.impl.ImmutableEntitiesBarrel
import com.intellij.platform.workspace.storage.impl.ImmutableEntityStorageImpl
import com.intellij.platform.workspace.storage.impl.ImmutableStorageIndexes
import com.intellij.platform.workspace.storage.impl.KryoInput
import com.intellij.platform.workspace.storage.impl.KryoOutput
import com.intellij.platform.workspace.storage.impl.MutableEntityStorageImpl
import com.intellij.platform.workspace.storage.impl.RefsTable
import com.intellij.platform.workspace.storage.impl.assertConsistency
import com.intellij.platform.workspace.storage.impl.containers.BidirectionalLongMultiMap
import com.intellij.platform.workspace.storage.impl.containers.Object2IntWithDefaultMap
import com.intellij.platform.workspace.storage.impl.containers.Object2LongWithDefaultMap
import com.intellij.platform.workspace.storage.impl.indices.EntityIdWithProperty
import com.intellij.platform.workspace.storage.impl.indices.EntityStorageInternalIndex
import com.intellij.platform.workspace.storage.impl.indices.ImmutableMultimapStorageIndex
import com.intellij.platform.workspace.storage.impl.indices.SymbolicIdInternalIndex
import com.intellij.platform.workspace.storage.impl.indices.VirtualFileIndex
import com.intellij.platform.workspace.storage.impl.serialization.registration.StorageClassesRegistrar
import com.intellij.platform.workspace.storage.impl.serialization.registration.StorageRegistrar
import com.intellij.platform.workspace.storage.impl.serialization.registration.registerEntitiesClasses
import com.intellij.platform.workspace.storage.impl.serialization.serializer.StorageSerializerUtil
import com.intellij.platform.workspace.storage.impl.url.VirtualFileUrlManagerImpl
import com.intellij.platform.workspace.storage.metadata.diff.ComparisonResult
import com.intellij.platform.workspace.storage.url.UrlRelativizer
import com.intellij.platform.workspace.storage.url.VirtualFileUrl
import com.intellij.platform.workspace.storage.url.VirtualFileUrlManager
import io.opentelemetry.api.metrics.Meter
import it.unimi.dsi.fastutil.objects.Object2ObjectOpenCustomHashMap
import kotlinx.collections.immutable.PersistentMap
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.TestOnly
import java.nio.file.Path

private val LOG = logger<EntityStorageSerializerImpl>()

@ApiStatus.Internal
public class EntityStorageSerializerImpl(
  private val typesResolver: EntityTypesResolver,
  private val virtualFileManager: VirtualFileUrlManager,
  private val urlRelativizer: UrlRelativizer? = null,
  private val ijBuildVersion: String,
) : EntityStorageSerializer {
  public companion object {
    public const val STORAGE_SERIALIZATION_VERSION: String = "version14"

    private val loadCacheMetadataFromFileTimeMs = MillisecondsMeasurer()

    private fun setupOpenTelemetryReporting(meter: Meter) {
      val loadCacheMetadataFromFileTimeCounter = meter.counterBuilder("workspaceModel.load.cache.metadata.from.file.ms").buildObserver()

      meter.batchCallback(
        { loadCacheMetadataFromFileTimeCounter.record(loadCacheMetadataFromFileTimeMs.asMilliseconds()) },
        loadCacheMetadataFromFileTimeCounter
      )
    }

    init {
      setupOpenTelemetryReporting(TelemetryManager.getMeter(JPS))
    }

    /**
     * Creates a Kryo instance with the storage classes registered and drops it,
     * so the classes that serialization needs are loaded and initialized before the first cache load.
     * Each serialization still creates its own Kryo instance: an instance keeps the state of one call and is not thread-safe.
     */
    public fun warmUp(typesResolver: EntityTypesResolver) {
      EntityStorageSerializerImpl(typesResolver = typesResolver, virtualFileManager = VirtualFileUrlManagerImpl(), ijBuildVersion = "")
        .createKryo()
    }
  }

  private val interner: StorageInterner = StorageInternerImpl()


  @set:TestOnly
  override var serializerDataFormatVersion: String = STORAGE_SERIALIZATION_VERSION

  internal fun createKryo(): Triple<Kryo, Object2IntWithDefaultMap<TypeInfo>, StorageSerializerUtil> {
    val kryo = Kryo(InternAwareReferenceResolver())

    kryo.setAutoReset(false)
    kryo.references = true
    kryo.instantiatorStrategy = StdInstantiatorStrategy()

    val classCache = Object2IntWithDefaultMap<TypeInfo>()
    val storageSerializerUtil = StorageSerializerUtil(
      typesResolver,
      virtualFileManager,
      interner,
      urlRelativizer,
      classCache
    )
    val registrar: StorageRegistrar = StorageClassesRegistrar(storageSerializerUtil, typesResolver)

    registrar.registerClasses(kryo)

    return Triple(kryo, classCache, storageSerializerUtil)
  }

  private fun writeIndexes(kryo: Kryo, output: Output, indexes: ImmutableStorageIndexes, storageSerializerUtil: StorageSerializerUtil) {
    kryo.writeObject(output, indexes.softLinks)

    kryo.writeObject(output, indexes.virtualFileIndex.entityId2VirtualFileUrl, storageSerializerUtil.getEntityId2VfuPersistentMapSerializer())
    kryo.writeObject(output, indexes.virtualFileIndex.vfu2EntityId)
    kryo.writeObject(output, indexes.virtualFileIndex.entityId2JarDir)

    kryo.writeObject(output, indexes.entitySourceIndex)
    kryo.writeObject(output, indexes.symbolicIdIndex)
  }

  override fun serializeCache(file: Path, storage: ImmutableEntityStorage): SerializationResult {
    LOG.debug("Start serializing workspace model cache: ${file}")
    storage as ImmutableEntityStorageImpl

    val output = createKryoOutput(file)
    return try {
      val (kryo, classCache, storageSerializerUtil) = createKryo()

      // Save versions
      output.writeString(serializerDataFormatVersion)
      output.writeString(ijBuildVersion)

      var time = System.nanoTime()
      val startTime = time

      val cacheMetadata = getCacheMetadata(storage, typesResolver)
      kryo.writeObject(output, cacheMetadata) // Serialize all Entities, Entity Source and Symbolic id metadata from the storage
      time = logAndResetTime(time) { measuredTime -> "Writing cache metadata: ${String.format("%,d", measuredTime)} ns" }

      registerEntitiesClasses(kryo, cacheMetadata, typesResolver, classCache)
      time = logAndResetTime(time) { measuredTime -> "Writing entity classes: ${String.format("%,d", measuredTime)} ns" }

      // Write entity data and references
      kryo.writeClassAndObject(output, storage.entitiesByType)
      kryo.writeObject(output, storage.refs)
      time = logAndResetTime(time) { measuredTime -> "Writing entity data and references: ${String.format("%,d", measuredTime)} ns" }

      // Write indexes
      writeIndexes(kryo, output, storage.indexes, storageSerializerUtil)
      time = logAndResetTime(time) { measuredTime -> "Writing indices: ${String.format("%,d", measuredTime)} ns" }

      logAndResetTime(startTime) { measuredTime -> "Total serialization time: ${String.format("%,d", measuredTime)} ns" }
      SerializationResult.Success(output.total())
    }
    catch (e: Exception) {
      output.reset()
      SerializationResult.Fail(e)
    }
    finally {
      closeOutput(output)
    }
  }

  override fun deserializeCache(file: Path): Result<MutableEntityStorage?> = deserializeCache(file, populateChangeLog = true)

  /**
   * @param populateChangeLog `true` records an add event for each entity in the change log of the builder.
   * Pass `false` only when the caller does not read the changes of the builder, for example, when it only calls `toSnapshot`.
   */
  @Suppress("UNCHECKED_CAST")
  public fun deserializeCache(file: Path, populateChangeLog: Boolean): Result<MutableEntityStorage?> {
    LOG.debug("Start deserializing workspace model cache: ${file}")
    val deserializedCache = createKryoInput(file).use { input ->
      val (kryo, classCache, storageSerializerUtil) = createKryo()

      try { // Read version
        if (!checkCacheVersionIdentical(input)) {
          return Result.success(null)
        }
        val cacheIjBuildVersion = input.readString()

        var time = System.nanoTime()
        val startTime = time
        val metadataDeserializationStartTimeMs = Milliseconds.now()

        val (comparisonResult, cacheMetadata) = compareCacheMetadata(kryo, input)
        if (!comparisonResult.areEquals) {
          LOG.info("Cache isn't loaded. Reason:\n${comparisonResult.info}")
          return Result.success(null)
        }

        loadCacheMetadataFromFileTimeMs.addElapsedTime(metadataDeserializationStartTimeMs)

        time = logAndResetTime(time) { measuredTime -> "Read cache metadata and compare it with the existing metadata: ${String.format("%,d", measuredTime)} ns" }


        registerEntitiesClasses(kryo, cacheMetadata, typesResolver, classCache)
        time = logAndResetTime(time) { measuredTime -> "Read and register classes: ${String.format("%,d", measuredTime)} ns" }


        // Read entity data and references
        val entitiesBarrel = kryo.readClassAndObject(input) as ImmutableEntitiesBarrel
        val refsTable = kryo.readObject(input, RefsTable::class.java)

        time = logAndResetTime(time) { measuredTime -> "Read data and references: ${String.format("%,d", measuredTime)} ns" }

        // Read indexes
        val softLinks = kryo.readObject(input, ImmutableMultimapStorageIndex::class.java)

        time = logAndResetTime(time) { measuredTime -> "Read soft links: ${String.format("%,d", measuredTime)} ns" }
        
        val entityId2VirtualFileUrlInfo = kryo.readObject(input, PersistentMap::class.java, storageSerializerUtil.getEntityId2VfuPersistentMapSerializer()) as PersistentMap<Long, Any>
        val vfu2VirtualFileUrlInfo = kryo.readObject(input,
                                                     Object2ObjectOpenCustomHashMap::class.java) as Object2ObjectOpenCustomHashMap<VirtualFileUrl, Object2LongWithDefaultMap<EntityIdWithProperty>>
        val entityId2JarDir = kryo.readObject(input, BidirectionalLongMultiMap::class.java) as BidirectionalLongMultiMap<VirtualFileUrl>

        val virtualFileIndex = VirtualFileIndex(entityId2VirtualFileUrlInfo, vfu2VirtualFileUrlInfo, entityId2JarDir)

        time = logAndResetTime(time) { measuredTime -> "Read virtual file index: ${String.format("%,d", measuredTime)} ns" }

        val entitySourceIndex = kryo.readObject(input, EntityStorageInternalIndex::class.java) as EntityStorageInternalIndex<EntitySource>

        time = logAndResetTime(time) { measuredTime -> "Read entity source index: ${String.format("%,d", measuredTime)} ns" }

        val symbolicIdIndex = kryo.readObject(input, SymbolicIdInternalIndex::class.java)

        time = logAndResetTime(time) { measuredTime -> "Persistent id index: ${String.format("%,d", measuredTime)} ns" }

        val storageIndexes = ImmutableStorageIndexes(softLinks, virtualFileIndex, entitySourceIndex, symbolicIdIndex)

        val storage = ImmutableEntityStorageImpl(entitiesBarrel, refsTable, storageIndexes)
        val builder = MutableEntityStorageImpl(storage)

        if (populateChangeLog) { // todo: looks like it can be dropped completely
          builder.entitiesByType.entityFamilies.forEach { family ->
            family?.entities?.asSequence()?.filterNotNull()?.forEach { entityData ->
              builder.changeLog.addAddEvent(entityData.createEntityId(), entityData)
            }
          }
        }

        if (LOG.isTraceEnabled || cacheIjBuildVersion != ijBuildVersion) {
          try {
            builder.assertConsistency()
          }
          catch (e: Throwable) {
            return Result.failure(e)
          }
          LOG.info("Builder loaded from caches has no consistency issues. Current version of IJ: $ijBuildVersion. IJ version from cache: $cacheIjBuildVersion")
        }

        logAndResetTime(startTime) { measuredTime -> "Total deserialization time: ${String.format("%,d", measuredTime)} ns" }
        builder
      }
      catch (e: Exception) {
        return Result.failure(e)
      }
    }
    return Result.success(deserializedCache)
  }

  private fun checkCacheVersionIdentical(input: Input): Boolean {
    val cacheVersion = input.readString()
    if (cacheVersion != serializerDataFormatVersion) {
      LOG.info("Cache isn't loaded. Current version of cache: $serializerDataFormatVersion, version of cache file: $cacheVersion")
      return false
    }
    return true
  }

  private fun compareCacheMetadata(kryo: Kryo, input: Input): Pair<ComparisonResult, CacheMetadata> {
    val cacheMetadata = kryo.readObject(input, CacheMetadata::class.java)
    return compareWithCurrentEntitiesMetadata(cacheMetadata, typesResolver) to cacheMetadata
  }

  internal val Class<*>.typeInfo: TypeInfo
    get() = getTypeInfo(this, interner, typesResolver)


  private fun createKryoOutput(file: Path): Output {
    val output = KryoOutput(file)
    output.variableLengthEncoding = false
    return output
  }

  private fun createKryoInput(file: Path): Input {
    val input = KryoInput(file)
    input.variableLengthEncoding = false
    return input
  }


  private fun closeOutput(output: Output) {
    try {
      output.close()
    }
    catch (e: KryoException) {
      LOG.warn("Exception at project serialization", e)
    }
  }

  private fun logAndResetTime(time: Long, measuredTimeToText: (Long) -> String): Long {
    LOG.debug(measuredTimeToText.invoke(System.nanoTime() - time))
    return System.nanoTime()
  }

  @TestOnly
  public fun calculateCacheDiff(file: Path): String {
    createKryoInput(file).use { input ->
      val (kryo, _) = createKryo()

      checkCacheVersionIdentical(input)
      input.readString() // Just reading the version of IJ build

      val (comparisonResult, _) = compareCacheMetadata(kryo, input)
      return comparisonResult.info
    }
  }
}

internal class UnsupportedEntitiesVersionException : Exception("Version of the entities in cache is not supported")

internal class InternAwareReferenceResolver : MapReferenceResolver() {
  internal var lastAllocatedReadId: Int = -1
    private set

  override fun nextReadId(type: Class<*>?): Int {
    val id = super.nextReadId(type)
    lastAllocatedReadId = id
    return id
  }

  internal fun replaceReadObjectIfSame(id: Int, expected: Any, replacement: Any) {
    if (id >= 0 && id < readObjects.size && readObjects.get(id) === expected) {
      readObjects.set(id, replacement)
    }
  }
}
