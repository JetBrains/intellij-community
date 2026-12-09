// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.workspace.storage.impl.indices

import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.util.SystemInfoRt
import com.intellij.openapi.util.registry.Registry
import com.intellij.openapi.util.text.StringUtilRt
import com.intellij.openapi.util.text.Strings
import com.intellij.platform.workspace.storage.WorkspaceEntity
import com.intellij.platform.workspace.storage.impl.AbstractEntityStorage
import com.intellij.platform.workspace.storage.impl.EntityId
import com.intellij.platform.workspace.storage.impl.asBase
import com.intellij.platform.workspace.storage.impl.asString
import com.intellij.platform.workspace.storage.impl.containers.BidirectionalLongMultiMap
import com.intellij.platform.workspace.storage.impl.containers.Object2LongWithDefaultMap
import com.intellij.platform.workspace.storage.impl.containers.putAll
import com.intellij.platform.workspace.storage.url.MutableVirtualFileUrlIndex
import com.intellij.platform.workspace.storage.url.VirtualFileUrl
import com.intellij.platform.workspace.storage.url.VirtualFileUrlIndex
import it.unimi.dsi.fastutil.Hash
import it.unimi.dsi.fastutil.objects.Object2ObjectOpenCustomHashMap
import it.unimi.dsi.fastutil.objects.ObjectOpenCustomHashSet
import kotlinx.collections.immutable.PersistentMap
import kotlinx.collections.immutable.PersistentSet
import kotlinx.collections.immutable.mutate
import kotlinx.collections.immutable.persistentHashMapOf
import kotlinx.collections.immutable.persistentHashSetOf
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.TestOnly

/**
 * EntityId2Vfu may contain these possible variants, due to memory optimization:
 * 1) `PersistentMap<EntityId, Pair<String, VfuInfo>>` 1 property
 * 2) `PersistentMap<EntityId, TwoPropertiesVfu>` 2 properties
 * 3) `PersistentMap<EntityId, PersistentMap<String, VfuInfo> >>` 3 and more properties
 * where `VfuInfo = VirtualFileUrl | PersistentSet<VirtualFileUrl>` 1 vfu or many vfus
 * 
 * In other words:
 * * `Property2VfuInfo = Pair<String, VfuInfo> | TwoPropertiesVfu | PersistentMap<String, VfuInfo>`
 * * `EntityId2Vfu = PersistentMap<EntityId, Property2VfuInfo>`
 * 
 * 2 properties case is important for entities like `ContentRootEntity`, `ExcludeUrlEntity`, etc. where there is one `@IndexVfu` property
 * and `entitySource` also likely has a vfu
 */
internal typealias EntityId2Vfu = PersistentMap<Long, Any>
internal typealias Vfu2EntityId = Object2ObjectOpenCustomHashMap<VirtualFileUrl, Object2LongWithDefaultMap<EntityIdWithProperty>>
internal typealias EntityId2JarDir = BidirectionalLongMultiMap<VirtualFileUrl>

@Suppress("UNCHECKED_CAST")
@ApiStatus.Internal
public open class VirtualFileIndex internal constructor(
  internal open val entityId2VirtualFileUrl: EntityId2Vfu,
  internal open val vfu2EntityId: Vfu2EntityId,
  internal open val entityId2JarDir: EntityId2JarDir,
) : VirtualFileUrlIndex {
  private lateinit var entityStorage: AbstractEntityStorage

  internal constructor() : this(persistentHashMapOf(), Vfu2EntityId(getHashingStrategy()), EntityId2JarDir())

  internal fun getVirtualFiles(id: EntityId): Set<VirtualFileUrl> {
    return entityId2VirtualFileUrl[id]?.let { property2VirtualFileUrlValue ->
      when (property2VirtualFileUrlValue) {
        is Map<*, *> -> property2VirtualFileUrlValue.values.fold(HashSet()) { result, value -> result.addAll(getVirtualFileUrl(value!!)); result }
        is TwoPropertiesVfu -> HashSet<VirtualFileUrl>().apply {
          addAll(getVirtualFileUrl(property2VirtualFileUrlValue.firstVfu))
          addAll(getVirtualFileUrl(property2VirtualFileUrlValue.secondVfu))
        }
        is Pair<*, *> -> getVirtualFileUrl(property2VirtualFileUrlValue.second!!)
        else -> throw WrongProperty2VfuInfoTypeException(property2VirtualFileUrlValue::class.java.canonicalName)
      }
    } ?: emptySet()
  }

  internal fun getVirtualFileUrlInfoByEntityId(id: EntityId): Map<String, Set<VirtualFileUrl>> {
    return entityId2VirtualFileUrl[id]?.let { property2VirtualFileUrlValue ->
      when (property2VirtualFileUrlValue) {
        is Map<*, *> -> property2VirtualFileUrlValue.entries.fold(HashMap()) { result, it ->
          result[it.key as String] = getVirtualFileUrl(it.value!!)
          result
        }
        is TwoPropertiesVfu -> mapOf(
          property2VirtualFileUrlValue.firstProperty to getVirtualFileUrl(property2VirtualFileUrlValue.firstVfu),
          property2VirtualFileUrlValue.secondProperty to getVirtualFileUrl(property2VirtualFileUrlValue.secondVfu),
        )
        is Pair<*, *> -> mapOf(property2VirtualFileUrlValue.first as String to getVirtualFileUrl(property2VirtualFileUrlValue.second!!))
        else -> throw WrongProperty2VfuInfoTypeException(property2VirtualFileUrlValue::class.java.canonicalName)
      }
    } ?: emptyMap()
  }

  private fun getVirtualFileUrl(value: Any): Set<VirtualFileUrl> {
    return when (value) {
      is Set<*> -> value as Set<VirtualFileUrl>
      is VirtualFileUrl -> setOf(value)
      else -> throw WrongVfuInfoTypeException(value::class.java.canonicalName)
    }
  }

  override fun findEntitiesByUrl(fileUrl: VirtualFileUrl): Sequence<WorkspaceEntity> = vfu2EntityId[fileUrl]?.asSequence()?.mapNotNull {
    val entityData = entityStorage.entityDataById(it.value) ?: return@mapNotNull null
    entityData.createEntity(entityStorage)
  } ?: emptySequence()

  public fun findEntitiesToPropertyNameByUrl(fileUrl: VirtualFileUrl): Sequence<Pair<WorkspaceEntity, String>> = vfu2EntityId[fileUrl]?.asSequence()?.mapNotNull {
    val entityData = entityStorage.entityDataById(it.value) ?: return@mapNotNull null
    entityData.createEntity(entityStorage) to it.key.propertyName
  } ?: emptySequence()

  public fun getIndexedJarDirectories(): Set<VirtualFileUrl> = entityId2JarDir.values

  internal fun setTypedEntityStorage(storage: AbstractEntityStorage) {
    entityStorage = storage
  }

  internal fun assertConsistency() {
    val existingVfuInFirstMap = HashSet<VirtualFileUrl>()
    entityId2VirtualFileUrl.forEach { [entityId, property2Vfu] ->
      fun assertProperty2Vfu(property: String, vfus: Any) {
        val vfuSet = if (vfus is Set<*>) (vfus as Set<VirtualFileUrl>) else setOf(vfus as VirtualFileUrl)
        for (vfu in vfuSet) {
          existingVfuInFirstMap.add(vfu)
          val property2EntityId = this.vfu2EntityId[vfu]
          assert(property2EntityId != null) {
            "VirtualFileUrl: $vfu exists in the first collection by EntityId: ${entityId.asString()} with Property: $property but absent at other"
          }

          val compositeKey = getCompositeKey(entityId, property)
          val existingEntityId = property2EntityId!!.contains(compositeKey)
          assert(existingEntityId) {
            "VirtualFileUrl: $vfu exist in both maps but EntityId: ${entityId.asString()} with Property: $property absent at other"
          }
        }
      }

      when (property2Vfu) {
        is Map<*, *> -> {
          assert(property2Vfu.size > 2) {
            "Map with ${property2Vfu.size} entries should be compacted for EntityId: ${entityId.asString()}"
          }
          property2Vfu.forEach { [property, vfus] -> assertProperty2Vfu(property as String, vfus!!) }
        }
        is TwoPropertiesVfu -> {
          assert(property2Vfu.firstProperty != property2Vfu.secondProperty) {
            "Duplicate property ${property2Vfu.firstProperty} in TwoPropertiesVfu for EntityId: ${entityId.asString()}"
          }
          assertProperty2Vfu(property2Vfu.firstProperty, property2Vfu.firstVfu)
          assertProperty2Vfu(property2Vfu.secondProperty, property2Vfu.secondVfu)
        }
        is Pair<*, *> -> assertProperty2Vfu(property2Vfu.first as String, property2Vfu.second!!)
        else -> throw WrongProperty2VfuInfoTypeException(property2Vfu::class.java.canonicalName)
      }
    }
    val existingVfuISecondMap = this.vfu2EntityId.keys
    assert(existingVfuInFirstMap.size == existingVfuISecondMap.size) {
      "Different count of VirtualFileUrls EntityId2VirtualFileUrl: ${existingVfuInFirstMap.size} Vfu2EntityId: ${existingVfuISecondMap.size}"
    }
    existingVfuInFirstMap.removeAll(existingVfuISecondMap)
    assert(existingVfuInFirstMap.isEmpty()) { "Both maps contain the same amount of VirtualFileUrls but they are different" }
  }

  internal fun getCompositeKey(entityId: EntityId, propertyName: String) = EntityIdWithProperty(entityId, propertyName)

  public class MutableVirtualFileIndex private constructor(
    /**
     * `@Suppress("RedundantVisibilityModifier")` is used to keep the `internal` modifier and make ApiChecker happy.
     * Otherwise, it thinks that these fields are exposed to the public.
     * This suppression can be removed once the IJ platform migrates to kotlin 2.0
     *
     * Do not write to [entityId2VirtualFileUrl] and [vfu2EntityId] directly! Create a dedicated method for that
     * and call [startWrite] before write.
     */
    @Suppress("RedundantVisibilityModifier") internal override var entityId2VirtualFileUrl: PersistentMap<Long, Any>,
    @Suppress("RedundantVisibilityModifier") internal override var vfu2EntityId: Vfu2EntityId,
    @Suppress("RedundantVisibilityModifier") internal override var entityId2JarDir: EntityId2JarDir,
  ) : VirtualFileIndex(entityId2VirtualFileUrl, vfu2EntityId, entityId2JarDir), MutableVirtualFileUrlIndex {


    private var freezed = true

    /**
     * URLs whose inner [Object2LongWithDefaultMap] has already been copied for the current write session
     * and is therefore safe to mutate in place.
     */
    private lateinit var urlsWithMutableInnerMap: ObjectOpenCustomHashSet<VirtualFileUrl>

    /**
     * The map of the index that this index was made from. Nothing changes it: [startWrite] makes a copy before the first write.
     */
    private val initialVfu2EntityId: Vfu2EntityId = vfu2EntityId

    /**
     * The URLs of [getNewUrls], or `null` before [trackNewUrls].
     */
    private var newUrls: ObjectOpenCustomHashSet<VirtualFileUrl>? = null

    /**
     * Starts to collect the URLs that enter this index.
     */
    @Synchronized
    internal fun trackNewUrls() {
      if (newUrls == null) newUrls = ObjectOpenCustomHashSet(vfu2EntityId.strategy())
    }

    /**
     * Returns the URLs that entered this index after [trackNewUrls] and that the initial index did not hold.
     * The URL of an entity source is not in the result. A URL that left the index again can be in the result.
     */
    @Synchronized
    internal fun getNewUrls(): List<VirtualFileUrl> = newUrls?.toList() ?: emptyList()

    @Synchronized
    override fun index(entity: WorkspaceEntity.Builder<out WorkspaceEntity>, propertyName: String, virtualFileUrl: VirtualFileUrl?) {
      index(entity.asBase().id, propertyName, virtualFileUrl)
    }

    @Synchronized
    internal fun index(id: EntityId, propertyName: String, virtualFileUrls: Collection<VirtualFileUrl>) {
      startWrite()
      val newVirtualFileUrls = HashSet(virtualFileUrls)

      fun cleanExistingVfu(existingVfu: Any): Any? {
        when (existingVfu) {
          is Set<*> -> {
            existingVfu as PersistentSet<VirtualFileUrl>
            val newVfu = existingVfu.mutate {
              it.removeIf { vfu ->
                val elementRemoved = newVirtualFileUrls.remove(vfu)
                if (!elementRemoved) removeFromVfu2EntityIdMap(id, propertyName, vfu)
                return@removeIf !elementRemoved
              }
            }
            if (newVfu.isEmpty()) return null
            if (newVfu.size == 1) return newVfu.single()
            return newVfu
          }
          is VirtualFileUrl -> {
            val elementRemoved = newVirtualFileUrls.remove(existingVfu)
            if (!elementRemoved) {
              removeFromVfu2EntityIdMap(id, propertyName, existingVfu)
              return null
            }
            return existingVfu
          }
          else -> throw WrongVfuInfoTypeException(existingVfu::class.java.canonicalName)
        }
      }

      val property2Vfu = entityId2VirtualFileUrl[id]
      if (property2Vfu != null) {
        when (property2Vfu) {
          is Map<*, *> -> {
            property2Vfu as PersistentMap<String, Any>
            val existingVfu = property2Vfu[propertyName]
            if (existingVfu != null) {
              val cleanedVfu = cleanExistingVfu(existingVfu)
              val newPropertyVfu: Any? = if (cleanedVfu == null) {
                compactProperty2Vfu(property2Vfu.removing(propertyName))
              }
              else {
                property2Vfu.putting(propertyName, cleanedVfu)
              }
              if (newPropertyVfu == null) {
                entityId2VirtualFileUrl = entityId2VirtualFileUrl.removing(id)
              }
              else {
                entityId2VirtualFileUrl = entityId2VirtualFileUrl.putting(id, newPropertyVfu)
              }
            }
          }
          is TwoPropertiesVfu -> {
            when (propertyName) {
              property2Vfu.firstProperty -> {
                val cleanedVfu = cleanExistingVfu(property2Vfu.firstVfu)
                if (cleanedVfu == null) {
                  entityId2VirtualFileUrl = entityId2VirtualFileUrl.putting(id, Pair(property2Vfu.secondProperty, property2Vfu.secondVfu))
                }
                else if (cleanedVfu !== property2Vfu.firstVfu) {
                  entityId2VirtualFileUrl = entityId2VirtualFileUrl.putting(id, property2Vfu.copy(firstVfu = cleanedVfu))
                }
              }
              property2Vfu.secondProperty -> {
                val cleanedVfu = cleanExistingVfu(property2Vfu.secondVfu)
                if (cleanedVfu == null) {
                  entityId2VirtualFileUrl = entityId2VirtualFileUrl.putting(id, Pair(property2Vfu.firstProperty, property2Vfu.firstVfu))
                }
                else if (cleanedVfu !== property2Vfu.secondVfu) {
                  entityId2VirtualFileUrl = entityId2VirtualFileUrl.putting(id, property2Vfu.copy(secondVfu = cleanedVfu))
                }
              }
            }
          }
          is Pair<*, *> -> {
            val existingPropertyName = property2Vfu.first as String
            if (existingPropertyName == propertyName) {
              val cleanedVfu = cleanExistingVfu(property2Vfu.second!!)
              if (cleanedVfu == null) {
                entityId2VirtualFileUrl = entityId2VirtualFileUrl.removing(id)
              }
              else {
                entityId2VirtualFileUrl = entityId2VirtualFileUrl.putting(id, Pair(propertyName, cleanedVfu))
              }
            }
          }
          else -> throw WrongProperty2VfuInfoTypeException(property2Vfu::class.java.canonicalName)
        }
      }

      newVirtualFileUrls.forEach { indexVirtualFileUrl(id, propertyName, it) }
    }

    @Synchronized
    internal fun indexJarDirectories(id: EntityId, virtualFileUrls: Set<VirtualFileUrl>) {
      entityId2JarDir.removeKey(id)
      if (virtualFileUrls.isEmpty()) return
      virtualFileUrls.forEach { entityId2JarDir.put(id, it) }
    }

    @Synchronized
    internal fun index(id: EntityId, propertyName: String, virtualFileUrl: VirtualFileUrl? = null) {
      startWrite()
      removeByPropertyFromIndexes(id, propertyName)
      if (virtualFileUrl == null) return
      indexVirtualFileUrl(id, propertyName, virtualFileUrl)
    }

    internal fun updateIndex(oldId: EntityId, newId: EntityId, oldIndex: VirtualFileIndex) {
      oldIndex.getVirtualFileUrlInfoByEntityId(oldId).forEach { (property, vfus) -> index(newId, property, vfus) }
      oldIndex.entityId2JarDir.getValues(oldId).apply { indexJarDirectories(newId, this.toSet()) }
    }

    @Synchronized
    internal fun removeRecordsByEntityId(id: EntityId) {
      startWrite()
      entityId2JarDir.removeKey(id)
      val removedProperty2Vfu = entityId2VirtualFileUrl[id] ?: return
      entityId2VirtualFileUrl = entityId2VirtualFileUrl.removing(id)
      when (removedProperty2Vfu) {
        is Pair<*, *> -> removeFromVfu2EntityIdMap(id, removedProperty2Vfu.first as String, removedProperty2Vfu.second!!)
        is TwoPropertiesVfu -> {
          removeFromVfu2EntityIdMap(id, removedProperty2Vfu.firstProperty, removedProperty2Vfu.firstVfu)
          removeFromVfu2EntityIdMap(id, removedProperty2Vfu.secondProperty, removedProperty2Vfu.secondVfu)
        }
        is Map<*, *> -> removedProperty2Vfu.forEach { (property, vfu) ->
          removeFromVfu2EntityIdMap(id, property as String, vfu!!)
        }
        else -> throw WrongProperty2VfuInfoTypeException(removedProperty2Vfu::class.java.canonicalName)
      }
    }

    @TestOnly
    internal fun clear() {
      startWrite()
      entityId2VirtualFileUrl = entityId2VirtualFileUrl.cleared()
      vfu2EntityId.clear()
      urlsWithMutableInnerMap.clear()
      entityId2JarDir.clear()
    }

    @TestOnly
    internal fun copyFrom(another: VirtualFileIndex) {
      startWrite()
      entityId2VirtualFileUrl = another.entityId2VirtualFileUrl
      vfu2EntityId.putAll(another.vfu2EntityId)
      urlsWithMutableInnerMap.clear()
      entityId2JarDir.putAll(another.entityId2JarDir)
    }

    private fun startWrite() {
      if (!freezed) return
      freezed = false
      vfu2EntityId = vfu2EntityId.clone()
      urlsWithMutableInnerMap = ObjectOpenCustomHashSet(vfu2EntityId.strategy())
      entityId2JarDir = entityId2JarDir.copy()
    }

    public fun toImmutable(): VirtualFileIndex {
      freezed = true
      return VirtualFileIndex(entityId2VirtualFileUrl, vfu2EntityId, entityId2JarDir)
    }

    private fun addVfuToExisting(vfu: Any, virtualFileUrl: VirtualFileUrl): Set<VirtualFileUrl> {
      when (vfu) {
        is Set<*> -> {
          return (vfu as PersistentSet<VirtualFileUrl>).adding(virtualFileUrl)
        }
        is VirtualFileUrl -> {
          return persistentHashSetOf(vfu, virtualFileUrl)
        }
        else -> throw WrongVfuInfoTypeException(vfu::class.java.canonicalName)
      }
    }

    private fun indexVirtualFileUrl(id: EntityId, propertyName: String, virtualFileUrl: VirtualFileUrl) {
      val newUrls = newUrls
      if (newUrls != null
          && propertyName != VIRTUAL_FILE_INDEX_ENTITY_SOURCE_PROPERTY
          && !initialVfu2EntityId.containsKey(virtualFileUrl)) {
        newUrls.add(virtualFileUrl)
      }

      val property2Vfu = entityId2VirtualFileUrl[id]
      
      if (property2Vfu != null) {
        val newProperty2Vfu: Any = when (property2Vfu) {
          is Map<*, *> -> {
            property2Vfu as PersistentMap<String, Any>
            val vfu = property2Vfu[propertyName]
            if (vfu == null) {
              property2Vfu.putting(propertyName, virtualFileUrl)
            }
            else {
              val newVfu = addVfuToExisting(vfu, virtualFileUrl)
              property2Vfu.putting(propertyName, newVfu)
            }
          }
          is TwoPropertiesVfu -> {
            when (propertyName) {
              property2Vfu.firstProperty -> {
                val newVfu = addVfuToExisting(property2Vfu.firstVfu, virtualFileUrl)
                property2Vfu.copy(firstVfu = newVfu)
              }
              property2Vfu.secondProperty -> {
                val newVfu = addVfuToExisting(property2Vfu.secondVfu, virtualFileUrl)
                property2Vfu.copy(secondVfu = newVfu)
              }
              else -> {
                persistentHashMapOf(
                  property2Vfu.firstProperty to property2Vfu.firstVfu,
                  property2Vfu.secondProperty to property2Vfu.secondVfu,
                  propertyName to virtualFileUrl,
                )
              }
            }
          }
          is Pair<*, *> -> {
            property2Vfu as Pair<String, Any>
            if (property2Vfu.first != propertyName) {
              TwoPropertiesVfu(property2Vfu.first, property2Vfu.second, propertyName, virtualFileUrl)
            }
            else {
              val newVfu = addVfuToExisting(property2Vfu.second, virtualFileUrl)
              Pair(propertyName, newVfu)
            }
          }
          else -> throw WrongProperty2VfuInfoTypeException(property2Vfu::class.java.canonicalName)
        }
        entityId2VirtualFileUrl = entityId2VirtualFileUrl.putting(id, newProperty2Vfu)
      }
      else {
        entityId2VirtualFileUrl = entityId2VirtualFileUrl.putting(id, Pair(propertyName, virtualFileUrl))
      }

      getOrCreateMutableInnerMap(virtualFileUrl).put(getCompositeKey(id, propertyName), id)
    }

    private fun removeByPropertyFromIndexes(id: EntityId, propertyName: String) {
      val property2vfu = entityId2VirtualFileUrl[id] ?: return
      when (property2vfu) {
        is Map<*, *> -> {
          property2vfu as PersistentMap<String, Any>
          val removedVfu = property2vfu[propertyName] ?: return
          val newProperty2Vfu = compactProperty2Vfu(property2vfu.removing(propertyName))
          if (newProperty2Vfu == null) {
            entityId2VirtualFileUrl = entityId2VirtualFileUrl.removing(id)
          }
          else {
            entityId2VirtualFileUrl = entityId2VirtualFileUrl.putting(id, newProperty2Vfu)
          }
          removeFromVfu2EntityIdMap(id, propertyName, removedVfu)
        }
        is TwoPropertiesVfu -> {
          when (propertyName) {
            property2vfu.firstProperty -> {
              entityId2VirtualFileUrl = entityId2VirtualFileUrl.putting(id, Pair(property2vfu.secondProperty, property2vfu.secondVfu))
              removeFromVfu2EntityIdMap(id, propertyName, property2vfu.firstVfu)
            }
            property2vfu.secondProperty -> {
              entityId2VirtualFileUrl = entityId2VirtualFileUrl.putting(id, Pair(property2vfu.firstProperty, property2vfu.firstVfu))
              removeFromVfu2EntityIdMap(id, propertyName, property2vfu.secondVfu)
            }
          }
        }
        is Pair<*, *> -> {
          val existingPropertyName = property2vfu.first as String
          if (existingPropertyName != propertyName) return
          entityId2VirtualFileUrl = entityId2VirtualFileUrl.removing(id)
          removeFromVfu2EntityIdMap(id, propertyName, property2vfu.second!!)
        }
        else -> throw WrongProperty2VfuInfoTypeException(property2vfu::class.java.canonicalName)
      }
    }

    private fun compactProperty2Vfu(map: PersistentMap<String, Any>): Any? {
      return when (map.size) {
        0 -> null
        // should probably not happen, since 2 should be stored in TwoPropertiesVfu, so it should not go down to 1 from map
        1 -> {
          val entry = map.entries.single()
          Pair(entry.key, entry.value)
        }
        2 -> {
          val iterator = map.entries.iterator()
          val first = iterator.next()
          val second = iterator.next()
          TwoPropertiesVfu(first.key, first.value, second.key, second.value)
        }
        else -> map
      }
    }

    private fun removeFromVfu2EntityIdMap(id: EntityId, property: String, vfus: Any) {
      when (vfus) {
        is Set<*> -> vfus.forEach { removeFromVfu2EntityIdMap(id, property, it as VirtualFileUrl) }
        is VirtualFileUrl -> removeFromVfu2EntityIdMap(id, property, vfus)
        else -> throw WrongVfuInfoTypeException(vfus::class.java.canonicalName)
      }
    }

    private fun removeFromVfu2EntityIdMap(id: EntityId, propertyName: String, vfu: VirtualFileUrl) {
      val existing = vfu2EntityId[vfu]
      if (existing == null) {
        LOG.error("The record for $id <=> ${vfu} should be available in both maps")
        return
      }
      val compositeKey = getCompositeKey(id, propertyName)
      if (!urlsWithMutableInnerMap.contains(vfu)) {
        if (!existing.contains(compositeKey)) return
        if (existing.size == 1) {
          vfu2EntityId.remove(vfu)
          return
        }
      }
      val property2EntityId = makeInnerMapMutable(vfu, existing)
      property2EntityId.removeLong(compositeKey)
      if (property2EntityId.isEmpty()) {
        vfu2EntityId.remove(vfu)
        urlsWithMutableInnerMap.remove(vfu)
      }
    }

    private fun getOrCreateMutableInnerMap(vfu: VirtualFileUrl): Object2LongWithDefaultMap<EntityIdWithProperty> {
      val existing = vfu2EntityId[vfu]
      if (existing == null) {
        val fresh = Object2LongWithDefaultMap<EntityIdWithProperty>()
        vfu2EntityId[vfu] = fresh
        urlsWithMutableInnerMap.add(vfu)
        return fresh
      }
      return makeInnerMapMutable(vfu, existing)
    }

    private fun makeInnerMapMutable(
      vfu: VirtualFileUrl,
      existing: Object2LongWithDefaultMap<EntityIdWithProperty>,
    ): Object2LongWithDefaultMap<EntityIdWithProperty> {
      if (!urlsWithMutableInnerMap.add(vfu)) return existing
      val copy = Object2LongWithDefaultMap.from(existing)
      vfu2EntityId[vfu] = copy
      return copy
    }

    public companion object {
      private val LOG = logger<MutableVirtualFileIndex>()
      private const val DEFAULT_COLLECTION_SIZE = 2

      internal const val VIRTUAL_FILE_INDEX_ENTITY_SOURCE_PROPERTY = "entitySource"
      internal fun from(other: VirtualFileIndex): MutableVirtualFileIndex {
        if (other is MutableVirtualFileIndex) other.freezed = true
        return MutableVirtualFileIndex(other.entityId2VirtualFileUrl, other.vfu2EntityId, other.entityId2JarDir)
      }
    }
  }
}

/**
 * Special case for 2 properties with vfus. Likely an entity with one @IndexVfu property and entitySource with vfu
 */
internal data class TwoPropertiesVfu(
  val firstProperty: String,
  val firstVfu: Any,
  val secondProperty: String,
  val secondVfu: Any,
)

internal data class EntityIdWithProperty(val entityId: EntityId, val propertyName: String) {
  override fun toString(): String {
    return "${entityId.asString()}_$propertyName"
  }
}

internal fun getHashingStrategy(): Hash.Strategy<VirtualFileUrl> {
  val indexSensitivityEnabled = Registry.`is`("ide.new.project.model.index.case.sensitivity", false)
  if (!indexSensitivityEnabled) return STANDARD_STRATEGY
  if (!SystemInfoRt.isFileSystemCaseSensitive) return CASE_INSENSITIVE_STRATEGY
  return STANDARD_STRATEGY
}

private val STANDARD_STRATEGY: Hash.Strategy<VirtualFileUrl> = object : Hash.Strategy<VirtualFileUrl> {
  override fun equals(firstVirtualFile: VirtualFileUrl?, secondVirtualFile: VirtualFileUrl?): Boolean {
    if (firstVirtualFile === secondVirtualFile) return true
    if (firstVirtualFile == null || secondVirtualFile == null) return false
    return firstVirtualFile == secondVirtualFile
  }

  override fun hashCode(fileUrl: VirtualFileUrl?): Int {
    if (fileUrl == null) return 0
    return fileUrl.hashCode()
  }
}

private val CASE_INSENSITIVE_STRATEGY: Hash.Strategy<VirtualFileUrl> = object : Hash.Strategy<VirtualFileUrl> {
  override fun equals(firstVirtualFile: VirtualFileUrl?, secondVirtualFile: VirtualFileUrl?): Boolean {
    return StringUtilRt.equal(firstVirtualFile?.url, secondVirtualFile?.url, false)
  }

  override fun hashCode(fileUrl: VirtualFileUrl?): Int {
    if (fileUrl == null) return 0
    return Strings.stringHashCodeInsensitive(fileUrl.url)
  }
}

private class WrongVfuInfoTypeException(encounteredType: String) :
  RuntimeException("VirtualFileUrl should be stored as an instance or in a set, but $encounteredType was found")

private class WrongProperty2VfuInfoTypeException(encounteredType: String) :
  RuntimeException("Property to VirtualFileUrl mapping should be stored as a pair, TwoPropertiesVfu, or a map, but $encounteredType was found")
