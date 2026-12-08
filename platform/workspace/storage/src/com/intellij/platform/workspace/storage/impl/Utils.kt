// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.workspace.storage.impl

import com.intellij.platform.workspace.storage.ConnectionId
import com.intellij.platform.workspace.storage.EntityStorage
import com.intellij.platform.workspace.storage.MutableEntityStorage
import com.intellij.platform.workspace.storage.SymbolicEntityId
import com.intellij.platform.workspace.storage.WorkspaceEntity
import com.intellij.platform.workspace.storage.WorkspaceEntityWithSymbolicId
import com.intellij.platform.workspace.storage.instrumentation.Modification
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap

// Just a wrapper for entity id in THIS store
@JvmInline
internal value class ThisEntityId(val id: EntityId) {
  override fun toString(): String {
    return "ThisEntityId(id=${id.asString()})"
  }
}

// Just a wrapper for entity id in some other store
@JvmInline
internal value class NotThisEntityId(val id: EntityId) {
  override fun toString(): String {
    return "NotThisEntityId(id=${id.asString()})"
  }
}

internal fun EntityId.asThis(): ThisEntityId = ThisEntityId(this)
internal fun EntityId.notThis(): NotThisEntityId = NotThisEntityId(this)

internal fun currentStackTrace(depth: Int): String = Throwable().stackTrace.take(depth).joinToString(separator = "\n") { it.toString() }

/**
 * This function checks if we try to add an entity as a child to itself.
 * It can't verify a circular dependency, and it's performed via a third entity
 */
internal fun checkCircularDependency(connectionId: ConnectionId, childId: Int, parentId: Int, storage: AbstractEntityStorage) {
  if (connectionId.parentClass == connectionId.childClass && childId == parentId) {
    val parentEntityId = createEntityId(parentId, connectionId.parentClass)
    val entityData = storage.entityDataByIdOrDie(parentEntityId)
    val entityPresentation = (entityData.createEntity(storage) as? WorkspaceEntityWithSymbolicId)?.symbolicId?.toString() ?: entityData.toString()
    error("""Trying to make a circular dependency in entities by setting an entity as a child of itself.
          |Entity class: ${connectionId.parentClass.findWorkspaceEntity()}
          |Entity: $entityPresentation
        """.trimMargin())
  }
}

/**
 * This function checks if we try to add an entity as a child to itself.
 * It can't verify a circular dependency, and it's performed via a third entity
 */
internal fun checkCircularDependency(childId: EntityId, parentId: EntityId, storage: AbstractEntityStorage) {
  if (childId == parentId) {
    val entityData = storage.entityDataByIdOrDie(parentId)
    val entityPresentation = (entityData.createEntity(storage) as? WorkspaceEntityWithSymbolicId)?.symbolicId?.toString() ?: entityData.toString()
    error("""Trying to make a circular dependency in entities by setting an entity as a child of itself.
          |Entity class: ${parentId.clazz.findWorkspaceEntity()}
          |Entity: $entityPresentation
        """.trimMargin())
  }
}

internal fun WorkspaceEntity.asBase(): WorkspaceEntityBase = this as WorkspaceEntityBase
internal fun <T : WorkspaceEntity> WorkspaceEntity.Builder<T>.asBase(): ModifiableWorkspaceEntityBase<T, *> = this as ModifiableWorkspaceEntityBase<T, *>

internal val EntityStorage.mutable: MutableEntityStorage
  get() = this as MutableEntityStorage

/**
 * Create replace events from the list of modifications for [connectionId]
 */
internal fun MutableEntityStorageImpl.createReplaceEventsForUpdates(updates: Collection<Modification>, connectionId: ConnectionId) {
  var parentSymbolicIdCache: Long2ObjectOpenHashMap<SymbolicEntityId<*>>? = null
  val useCache = updates.size > 1
  updates.forEach { update ->
    when (update) {
      is Modification.Add -> {
        parentSymbolicIdCache = updateParentSymbolicIdForChild(update.child, update.parent, connectionId, parentSymbolicIdCache, useCache)

        changeLog.addReplaceEventForNewChild(update.parent, connectionId, update.child.asChild(), incModificationCounter = true)

        changeLog.addReplaceEventForNewParent(update.child, connectionId, update.parent.asParent(), false)
      }
      is Modification.Remove -> {
        changeLog.addReplaceEventForRemovedChild(update.parent, connectionId, update.child.asChild(), incModificationCounter = true)

        changeLog.addReplaceEventForRemovedParent(update.child, connectionId, update.parent.asParent(), false)
      }
    }
  }
}

private fun MutableEntityStorageImpl.updateParentSymbolicIdForChild(
  childId: EntityId,
  parentId: EntityId,
  connectionId: ConnectionId,
  parentSymbolicIdCache: Long2ObjectOpenHashMap<SymbolicEntityId<*>>?,
  useCache: Boolean,
): Long2ObjectOpenHashMap<SymbolicEntityId<*>>? {
  val childData = entityDataById(childId) ?: return parentSymbolicIdCache
  if (childData !is WithDependentSymbolicId) return parentSymbolicIdCache
  if (connectionId !in childData.connectionsInSymbolicId()) return parentSymbolicIdCache

  var cache = parentSymbolicIdCache
  val parentSymbolicId = cache?.get(parentId)
                         ?: (entityDataById(parentId)?.createEntity(this) as? WorkspaceEntityWithSymbolicId)?.symbolicId?.also {
                           if (useCache) {
                             (cache ?: Long2ObjectOpenHashMap<SymbolicEntityId<*>>().also { cache = it }).put(parentId, it)
                           }
                         } ?: return cache

  @Suppress("UNCHECKED_CAST")
  val copiedData = entitiesByType.getEntityDataForModification(childId) as WorkspaceEntityData<WorkspaceEntity>
  copiedData as WithDependentSymbolicId
  if (!copiedData.updateParentSymbolicId(connectionId, parentSymbolicId)) {
    return cache
  }

  val beforeSymbolicId = indexes.symbolicIdIndex.getEntryById(childId)
    ?: (childData.createEntity(this) as? WorkspaceEntityWithSymbolicId)?.symbolicId
  val originalEntityData = getOriginalEntityData(childId)
  // The symbolic ID of the child changed
  cache?.remove(childId)
  if (!isEntityUnderModification(childId)) {
    val updatedEntity = copiedData.createEntity(this)
    resolveDuplicateSymbolicId(childId, beforeSymbolicId, updatedEntity, copiedData)
    changeLog.addReplaceDataEvent(childId, copiedData, originalEntityData, false)
    indexes.updateSymbolicIdIndexes(this, updatedEntity, beforeSymbolicId, copiedData)
    trackChangedSoftLinks()
  }
  else {
    changeLog.addReplaceDataEvent(childId, copiedData, originalEntityData, false)
  }
  return cache
}
