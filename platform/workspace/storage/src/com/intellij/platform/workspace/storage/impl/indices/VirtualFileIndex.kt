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
import com.intellij.platform.workspace.storage.impl.containers.putAll
import com.intellij.platform.workspace.storage.url.MutableVirtualFileUrlIndex
import com.intellij.platform.workspace.storage.url.VirtualFileUrl
import com.intellij.platform.workspace.storage.url.VirtualFileUrlIndex
import it.unimi.dsi.fastutil.Hash
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import it.unimi.dsi.fastutil.objects.Object2ObjectOpenCustomHashMap
import it.unimi.dsi.fastutil.objects.ObjectOpenCustomHashSet
import kotlinx.collections.immutable.PersistentMap
import kotlinx.collections.immutable.persistentHashMapOf
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.TestOnly

/** One `VirtualFileUrl`, a two-URL `Pair<VirtualFileUrl, VirtualFileUrl>`, or a larger `Set<VirtualFileUrl>` */
internal typealias VfuRecord = Any
/** `EntityId2Vfu` maps [EntityId] to [VfuRecord]. */
internal typealias EntityId2Vfu = PersistentMap<Long, VfuRecord>
/** `Vfu2EntityId` maps each `VirtualFileUrl` to a set of `EntityId`s. */
internal typealias Vfu2EntityId = Object2ObjectOpenCustomHashMap<VirtualFileUrl, LongOpenHashSet>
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

  internal fun getVirtualFiles(id: EntityId): Set<VirtualFileUrl> = entityId2VirtualFileUrl[id]?.let(::unpackVirtualFileUrlRecord) ?: emptySet()

  private fun unpackVirtualFileUrlRecord(value: VfuRecord): Set<VirtualFileUrl> {
    return when (value) {
      is VirtualFileUrl -> setOf(value)
      is Pair<*, *> -> setOf(value.first as VirtualFileUrl, value.second as VirtualFileUrl)
      is Set<*> -> value as Set<VirtualFileUrl>
      else -> throw WrongVfuInfoTypeException(value::class.java.canonicalName)
    }
  }

  override fun findEntitiesByUrl(fileUrl: VirtualFileUrl): Sequence<WorkspaceEntity> = vfu2EntityId[fileUrl]?.asSequence()?.mapNotNull {
    val entityData = entityStorage.entityDataById(it) ?: return@mapNotNull null
    entityData.createEntity(entityStorage)
  } ?: emptySequence()

  public fun getIndexedJarDirectories(): Set<VirtualFileUrl> = entityId2JarDir.values

  internal fun setTypedEntityStorage(storage: AbstractEntityStorage) {
    entityStorage = storage
  }

  internal fun assertConsistency() {
    val indexedUrls = ObjectOpenCustomHashSet<VirtualFileUrl>(vfu2EntityId.strategy())
    entityId2VirtualFileUrl.forEach { [entityId, urlsInfo] ->
      val urls = unpackVirtualFileUrlRecord(urlsInfo)
      assert(urls.isNotEmpty()) { "No VirtualFileUrls stored for EntityId: ${entityId.asString()}" }
      assert(urlsInfo !is Set<*> || urls.size > 2) {
        "A set with ${urls.size} URLs should be compacted for EntityId: ${entityId.asString()}"
      }
      urls.forEach { url ->
        indexedUrls.add(url)
        val entityIds = vfu2EntityId[url]
        assert(entityIds != null) {
          "VirtualFileUrl: $url exists for EntityId: ${entityId.asString()} in the first index but not the second"
        }
        assert(entityIds!!.contains(entityId)) {
          "VirtualFileUrl: $url exists in both indexes but EntityId: ${entityId.asString()} is missing from the second"
        }
      }
    }

    val reverseIndexedUrls = vfu2EntityId.keys
    assert(indexedUrls.size == reverseIndexedUrls.size) {
      "Different count of VirtualFileUrls EntityId2VirtualFileUrl: ${indexedUrls.size} Vfu2EntityId: ${reverseIndexedUrls.size}"
    }
    assert(reverseIndexedUrls.all(indexedUrls::contains)) {
      "Both indexes contain the same amount of VirtualFileUrls but they are different"
    }

    vfu2EntityId.forEach { [url, entityIds] ->
      assert(entityIds.isNotEmpty()) { "No EntityIds stored for VirtualFileUrl: $url" }
      entityIds.forEach { entityId ->
        val urlsInfo = entityId2VirtualFileUrl[entityId]
        assert(urlsInfo != null && unpackVirtualFileUrlRecord(urlsInfo).any { vfu2EntityId.strategy().equals(it, url) }) {
          "VirtualFileUrl: $url exists for EntityId: ${entityId.asString()} in the second index but not the first"
        }
      }
    }
  }

  public class MutableVirtualFileIndex private constructor(
    /**
     * `@Suppress("RedundantVisibilityModifier")` is used to keep the `internal` modifier and make ApiChecker happy.
     * Otherwise, it thinks that these fields are exposed to the public.
     * This suppression can be removed once the IJ platform migrates to kotlin 2.0
     *
     * Do not write to [entityId2VirtualFileUrl] and [vfu2EntityId] directly! Create a dedicated method for that
     * and call [startWrite] before write.
     */
    @Suppress("RedundantVisibilityModifier") internal override var entityId2VirtualFileUrl: EntityId2Vfu,
    @Suppress("RedundantVisibilityModifier") internal override var vfu2EntityId: Vfu2EntityId,
    @Suppress("RedundantVisibilityModifier") internal override var entityId2JarDir: EntityId2JarDir,
  ) : VirtualFileIndex(entityId2VirtualFileUrl, vfu2EntityId, entityId2JarDir), MutableVirtualFileUrlIndex {


    private var freezed = true

    /** URLs whose inner [LongOpenHashSet] has already been copied for the current write session. */
    private lateinit var urlsWithMutableInnerMap: ObjectOpenCustomHashSet<VirtualFileUrl>

    /** The map of the index that this index was made from. Nothing changes it: [startWrite] makes a copy before the first write. */
    private val initialVfu2EntityId: Vfu2EntityId = vfu2EntityId

    /** The URLs of [getNewUrls], or `null` before [trackNewUrls]. */
    private var newUrls: ObjectOpenCustomHashSet<VirtualFileUrl>? = null

    /** Starts to collect the URLs that enter this index. */
    @Synchronized
    internal fun trackNewUrls() {
      if (newUrls == null) newUrls = ObjectOpenCustomHashSet(vfu2EntityId.strategy())
    }

    /**
     * Returns the URLs that entered this index after [trackNewUrls] and that the initial index did not hold.
     * The URL of an entity source is not in the result. A URL that left the index again can be in the result.
     */
    @Synchronized
    internal fun getNewUrls(): Set<VirtualFileUrl> = newUrls ?: emptySet()

    @Deprecated("Use [index] method with [Set] of [VirtualFileUrl] and no [propertyName]",
                replaceWith = ReplaceWith("index(entity, setOfNotNull(virtualFileUrl))"))
    @Synchronized
    override fun index(entity: WorkspaceEntity.Builder<out WorkspaceEntity>, propertyName: String, virtualFileUrl: VirtualFileUrl?) {
      index(entity, setOfNotNull(virtualFileUrl))
    }

    @Synchronized
    override fun index(entity: WorkspaceEntity.Builder<out WorkspaceEntity>, virtualFileUrls: Set<VirtualFileUrl>) {
      index(entity.asBase().id, virtualFileUrls)
    }

    @Synchronized
    internal fun index(id: EntityId, virtualFileUrls: Set<VirtualFileUrl>) {
      val oldVirtualFileUrlRecord = entityId2VirtualFileUrl[id]
      if (virtualFileUrls.isEmpty() && oldVirtualFileUrlRecord == null) return
      if (virtualFileUrls.size == 1 && oldVirtualFileUrlRecord is VirtualFileUrl) {
        indexSingleVirtualFileUrl(id, oldVirtualFileUrlRecord, virtualFileUrls.first())
        return
      }

      val newVirtualFileUrls = ObjectOpenCustomHashSet(vfu2EntityId.strategy())
      newVirtualFileUrls.addAll(virtualFileUrls)
      val oldVirtualFileUrls = ObjectOpenCustomHashSet(vfu2EntityId.strategy())
      if (oldVirtualFileUrlRecord != null) oldVirtualFileUrls.addAll(getVirtualFiles(id))

      val urlsToAdd = newVirtualFileUrls.filterNot(oldVirtualFileUrls::contains)
      val urlsToRemove = oldVirtualFileUrls.filterNot(newVirtualFileUrls::contains)

      if (urlsToAdd.isNotEmpty() || urlsToRemove.isNotEmpty()) {
        startWrite()
      } else {
        return
      }

      entityId2VirtualFileUrl = when (newVirtualFileUrls.size) {
        0 -> entityId2VirtualFileUrl.removing(id)
        1 -> entityId2VirtualFileUrl.putting(id, newVirtualFileUrls.first())
        2 -> entityId2VirtualFileUrl.putting(id, Pair(newVirtualFileUrls.first(), newVirtualFileUrls.last()))
        else -> entityId2VirtualFileUrl.putting(id, newVirtualFileUrls)
      }

      urlsToRemove.forEach { removeFromVfu2EntityIdMap(id, it) }
      urlsToAdd.forEach { indexVirtualFileUrl(id, it) }
    }

    private fun indexSingleVirtualFileUrl(id: EntityId, oldVirtualFileUrl: VirtualFileUrl, newVirtualFileUrl: VirtualFileUrl) {
      if (oldVirtualFileUrl === newVirtualFileUrl) {
        return
      }
      startWrite()
      entityId2VirtualFileUrl = entityId2VirtualFileUrl.putting(id, newVirtualFileUrl)
      removeFromVfu2EntityIdMap(id, oldVirtualFileUrl)
      indexVirtualFileUrl(id, newVirtualFileUrl)
    }

    @Synchronized
    internal fun indexJarDirectories(id: EntityId, virtualFileUrls: Set<VirtualFileUrl>) {
      entityId2JarDir.removeKey(id)
      if (virtualFileUrls.isEmpty()) return
      virtualFileUrls.forEach { entityId2JarDir.put(id, it) }
    }

    internal fun updateIndex(oldId: EntityId, newId: EntityId, oldIndex: VirtualFileIndex) {
      index(newId, oldIndex.getVirtualFiles(oldId))
      oldIndex.entityId2JarDir.getValues(oldId).apply { indexJarDirectories(newId, this) }
    }

    @Synchronized
    internal fun removeRecordsByEntityId(id: EntityId) {
      startWrite()
      entityId2JarDir.removeKey(id)
      val removedVirtualFileUrls = getVirtualFiles(id)
      if (removedVirtualFileUrls.isEmpty()) return
      entityId2VirtualFileUrl = entityId2VirtualFileUrl.removing(id)
      removedVirtualFileUrls.forEach { removeFromVfu2EntityIdMap(id, it) }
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

    private fun indexVirtualFileUrl(id: EntityId, virtualFileUrl: VirtualFileUrl) {
      val newUrls = newUrls
      if (newUrls != null && !initialVfu2EntityId.containsKey(virtualFileUrl)) {
        newUrls.add(virtualFileUrl)
      }

      getOrCreateMutableInnerSet(virtualFileUrl).add(id)
    }

    private fun removeFromVfu2EntityIdMap(id: EntityId, vfu: VirtualFileUrl) {
      val existing = vfu2EntityId[vfu]
      if (existing == null) {
        LOG.error("The record for $id <=> ${vfu} should be available in both maps")
        return
      }
      if (!existing.contains(id)) return
      if (!urlsWithMutableInnerMap.contains(vfu)) {
        if (existing.size == 1) {
          vfu2EntityId.remove(vfu)
          return
        }
      }
      val entityIds = makeInnerSetMutable(vfu, existing)
      entityIds.remove(id)
      if (entityIds.isEmpty()) {
        vfu2EntityId.remove(vfu)
        urlsWithMutableInnerMap.remove(vfu)
      }
    }

    private fun getOrCreateMutableInnerSet(vfu: VirtualFileUrl): LongOpenHashSet {
      val existing = vfu2EntityId[vfu]
      if (existing == null) {
        val fresh = LongOpenHashSet(1)
        vfu2EntityId[vfu] = fresh
        urlsWithMutableInnerMap.add(vfu)
        return fresh
      }
      return makeInnerSetMutable(vfu, existing)
    }

    private fun makeInnerSetMutable(
      vfu: VirtualFileUrl,
      existing: LongOpenHashSet,
    ): LongOpenHashSet {
      if (!urlsWithMutableInnerMap.add(vfu)) return existing
      val copy = existing.clone()
      vfu2EntityId[vfu] = copy
      return copy
    }

    public companion object {
      private val LOG = logger<MutableVirtualFileIndex>()
      internal fun from(other: VirtualFileIndex): MutableVirtualFileIndex {
        if (other is MutableVirtualFileIndex) other.freezed = true
        return MutableVirtualFileIndex(other.entityId2VirtualFileUrl, other.vfu2EntityId, other.entityId2JarDir)
      }
    }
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
