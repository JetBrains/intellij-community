// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.workspace.storage.impl

import com.google.common.collect.HashBiMap
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.diagnostic.trace
import com.intellij.platform.workspace.storage.ConnectionId
import com.intellij.platform.workspace.storage.WorkspaceEntity
import com.intellij.platform.workspace.storage.WorkspaceEntityWithSymbolicId
import com.intellij.platform.workspace.storage.impl.exceptions.ApplyChangesFromException
import kotlinx.collections.immutable.PersistentSet
import java.util.Random

internal class ApplyChangesFromOperation(val target: MutableEntityStorageImpl, val diff: MutableEntityStorageImpl) {

  internal val replaceMap = HashBiMap.create<NotThisEntityId, ThisEntityId>()
  private val diffLog = diff.changeLog.changeLog
  private val rejectedEntities = HashSet<NotThisEntityId>()
  private val addedEntityParents = HashMap<NotThisEntityId, Map<ConnectionId, ParentEntityId>>()

  var shaker = -1L

  private fun ChangeLog.shake(): Collection<MutableMap.MutableEntry<EntityId, ChangeEntry>> {
    return if (shaker != -1L && this.entries.size > 1) {
      this.entries.shuffled(Random(shaker))
    } else {
      this.entries
    }
  }

  fun applyChangesFrom() {
    if (target === diff) LOG.error("Trying to apply diff to itself")

    if (LOG.isTraceEnabled) {
      target.assertConsistency()
      diff.assertConsistency()
      LOG.trace("Before starting applyChangesFrom no consistency issues were found")
    }

    collectRejectedEntities()

    for ([entityId, change] in diffLog.shake()) {
      when (change) {
        is ChangeEntry.AddEntity -> {
          LOG.trace { "applyChangesFrom: newEntity" }

          val sourceEntityId = change.entityData.createEntityId().notThis()
          val sourceParents = addedEntityParents.remove(sourceEntityId) ?: diff.refs.getParentRefsOfChild(sourceEntityId.id.asChild())
          if (sourceEntityId in rejectedEntities) continue
          if (hasMissingNonNullableParent(sourceParents)) {
            rejectAddedEntity(sourceEntityId)
            continue
          }

          checkSymbolicId(change.entityData, null)

          // Adding new entity
          val targetEntityData: WorkspaceEntityData<out WorkspaceEntity>
          val targetEntityId: ThisEntityId
          val idFromReplaceMap = replaceMap[sourceEntityId]
          if (idFromReplaceMap != null) {
            // Okay, we need to add the entity at the particular id
            targetEntityData = target.entitiesByType.cloneAndAddAt(change.entityData, idFromReplaceMap.id)
            targetEntityId = idFromReplaceMap
          }
          else {
            // Add new entity to store (without references)
            targetEntityData = target.entitiesByType.cloneAndAdd(change.entityData, change.clazz)
            targetEntityId = targetEntityData.createEntityId().asThis()
            replaceMap[sourceEntityId] = targetEntityId
          }
          // Restore links to soft references
          if (targetEntityData is SoftLinkable) {
            target.indexes.updateSoftLinksIndex(targetEntityData)
            target.trackChangedSoftLinks()
          }
          // Keep adding "add" event before updating children and parents. Otherwise, we'll get a weird behaviour when we try to add
          //   "add" event on top of "modify" event that was generated while adding references.
          target.changeLog.addAddEvent(targetEntityId.id, targetEntityData)

          addRestoreChildren(sourceEntityId, targetEntityId)

          // Restore parent references
          addRestoreParents(sourceParents, targetEntityId)

          target.indexes.updateIndices(change.entityData.createEntityId(), targetEntityData, diff)
        }
        is ChangeEntry.RemoveEntity -> {
          LOG.trace { "applyChangesFrom: remove entity. ${change.id}" }
          val sourceEntityId = change.id.asThis()

          // This sourceEntityId is definitely not presented in replaceMap as a key, so we can just remove this entity from target
          //   with this id. But there is a case when some different entity from source builder will get this id if there was a gup before.
          //   So we should check if entity at this id was added in this transaction. If replaceMap has a value with this entity id
          //   this means that this entity was added in this transaction and there was a gup before and we should not remove anything.
          if (!replaceMap.containsValue(sourceEntityId)) {
            target.indexes.entityRemoved(sourceEntityId.id)
            if (target.entityDataById(sourceEntityId.id) != null) {
              // As we generate a remove event for each cascade removed entities, we can remove entities one by one
              target.removeSingleEntity(sourceEntityId.id, true, true)
            }
          }
        }
        is ChangeEntry.ReplaceEntity -> {
          LOG.trace { "applyChangesFrom: replace entity" }
          replaceOperation(entityId, change)
        }
      }
    }
    target.indexes.applyExternalMappingChanges(diff, replaceMap, target)
    for (sourceEntityId in rejectedEntities) {
      val targetEntityId = replaceMap[sourceEntityId] ?: continue
      target.indexes.externalMappings.values.forEach { it.remove(targetEntityId.id) }
      if (target.entityDataById(targetEntityId.id) == null) {
        target.changeLog.changeLog.remove(targetEntityId.id)
      }
    }

    // Assert consistency
    if (!target.brokenConsistency && !diff.brokenConsistency) {
      target.assertConsistencyInStrictMode("Check after add Diff")
    }
    else {
      target.brokenConsistency = true
    }
  }

  private fun addRestoreParents(sourceParents: Map<ConnectionId, ParentEntityId>, targetEntityId: ThisEntityId) {
    for ([connectionId, sourceParentId] in sourceParents) {
      val targetParentId: ThisEntityId? = if (diffLog[sourceParentId.id] is ChangeEntry.AddEntity) {
        if (sourceParentId.id.notThis() in rejectedEntities) null
        else replaceMap[sourceParentId.id.notThis()] ?: run {
          // target entity isn't added to the current builder yet. Add a placeholder
          val placeholderId = target.entitiesByType.book(sourceParentId.id.clazz).asThis()
          replaceMap[sourceParentId.id.notThis()] = placeholderId
          placeholderId
        }
      }
      else {
        if (target.entityDataById(sourceParentId.id) != null) sourceParentId.id.asThis() else null
      }
      if (targetParentId != null) {

        // For one-to-one connections it's necessary to remove the obsolete children to avoid "entity leaks" and the state of broken store
        if (connectionId.isOneToOne && !connectionId.isParentNullable) {
          val obsoleteChild = if (connectionId.connectionType == ConnectionId.ConnectionType.ABSTRACT_ONE_TO_ONE) {
            target.extractOneToAbstractOneChild<WorkspaceEntityBase>(connectionId, targetParentId.id)
          }
          else {
            target.extractOneToOneChild<WorkspaceEntityBase>(connectionId, targetParentId.id)
          }
          if (obsoleteChild != null && obsoleteChild.id != targetEntityId.id) {
            target.removeEntity(obsoleteChild)
          }
        }

        val operations = target.refs.replaceParentOfChild(connectionId, targetEntityId.id.asChild(), targetParentId.id.asParent())
        target.createReplaceEventsForUpdates(operations, connectionId)
      }
    }
  }

  /**
   * Restore children references and add events for that
   */
  private fun addRestoreChildren(sourceEntityId: NotThisEntityId, targetEntityId: ThisEntityId) {
    // Restore children references
    val allSourceChildren = diff.refs.getChildrenRefsOfParentBy(sourceEntityId.id.asParent())
    for ((connectionId, sourceChildrenIds) in allSourceChildren) {
      val targetChildrenIds = mutableListOf<ChildEntityId>()
      for (sourceChildId in sourceChildrenIds) {
        if (sourceChildId.id.notThis() in rejectedEntities) continue
        if (diffLog[sourceChildId.id] is ChangeEntry.AddEntity) {
          // target particular entity is added in the same transaction.
          val possibleTargetChildId = replaceMap[sourceChildId.id.notThis()]
          if (possibleTargetChildId != null) {
            // Entity was already added to the structure
            targetChildrenIds += possibleTargetChildId.id.asChild()
          }
          else {
            // target entity isn't added yet. Add a placeholder
            val placeholderId = target.entitiesByType.book(sourceChildId.id.clazz).asThis()
            replaceMap[sourceChildId.id.notThis()] = placeholderId
            targetChildrenIds += placeholderId.id.asChild()
          }
        }
        else {
          if (target.entityDataById(sourceChildId.id) != null) {
            targetChildrenIds += sourceChildId
          }
        }
      }
      val modifications = target.refs.replaceChildrenOfParent(connectionId, targetEntityId.id.asParent(), targetChildrenIds)
      target.createReplaceEventsForUpdates(modifications, connectionId)
    }
  }

  private fun replaceOperation(entityId: EntityId, change: ChangeEntry.ReplaceEntity) {
    val sourceEntityId = entityId.notThis()

    val targetEntityId = replaceMap.getOrDefault(sourceEntityId, sourceEntityId.id.asThis())

    // We don't modify entity that doesn't exist in target version of storage
    val existingTargetEntityData = target.entityDataById(targetEntityId.id) ?: return
    val newTargetEntityData = change.data?.newData?.clone() ?: existingTargetEntityData.clone()
    newTargetEntityData.id = targetEntityId.id.arrayId

    if (change.data != null) {
      checkSymbolicId(change.data.newData, newTargetEntityData.createEntityId())
    }

    val originalEntityData = target.getOriginalEntityData(targetEntityId.id)

    target.indexes.updateIndices(sourceEntityId.id, newTargetEntityData, diff)

    val newEntityId = newTargetEntityData.createEntityId()
    val oldSymbolicId = (target.entityDataById(newEntityId)?.createEntity(target) as? WorkspaceEntityWithSymbolicId)?.symbolicId

    /// Replace entity data. id should not be changed
    target.entitiesByType.replaceById(newTargetEntityData, sourceEntityId.id.clazz)

    // Restore soft references
    target.indexes.updateSymbolicIdIndexes(target, newTargetEntityData.createEntity(target), oldSymbolicId, newTargetEntityData)
    target.trackChangedSoftLinks()

    val addedChildrenMap = HashMap<ConnectionId, MutableList<ChildEntityId>>()
    change.references?.newChildren?.forEach { addedChildrenMap.getOrPut(it.first) { ArrayList() }.add(it.second) }

    val removedChildrenMap = HashMap<ConnectionId, MutableList<ChildEntityId>>()
    change.references?.removedChildren?.forEach { removedChildrenMap.getOrPut(it.first) { ArrayList() }.add(it.second) }

    val childrenOrdering = change.references?.childrenOrdering

    replaceRestoreChildren(sourceEntityId.id.asParent(), newEntityId.asParent(), addedChildrenMap, removedChildrenMap, childrenOrdering)

    replaceRestoreParents(change, newEntityId)

    target.changeLog.addReplaceDataEvent(sourceEntityId.id, newTargetEntityData, originalEntityData, true)
  }

  private fun replaceRestoreChildren(
    sourceEntityId: ParentEntityId,
    newEntityId: ParentEntityId,
    addedChildrenMap: Map<ConnectionId, List<ChildEntityId>>,
    removedChildrenMap: Map<ConnectionId, List<ChildEntityId>>,
    childrenOrdering: Map<ConnectionId, PersistentSet<ChildEntityId>>?,
  ) {
    // Children from target store with connectionIds of affected references
    val existingChildrenOfAffectedIds: MutableMap<ConnectionId, List<ChildEntityId>> = HashMap()
    addedChildrenMap.keys.forEach { connectionId ->
      val existingChildren = target.refs.getChildrenByParent(connectionId, newEntityId)
      existingChildrenOfAffectedIds[connectionId] = existingChildren
    }
    removedChildrenMap.keys.forEach { connectionId ->
      val existingChildren = target.refs.getChildrenByParent(connectionId, newEntityId)
      existingChildrenOfAffectedIds[connectionId] = existingChildren
    }
    childrenOrdering?.keys?.forEach { connectionId ->
      val existingChildren = target.refs.getChildrenByParent(connectionId, newEntityId)
      existingChildrenOfAffectedIds[connectionId] = existingChildren
    }

    for ([connectionId, children] in existingChildrenOfAffectedIds) {
      // Take current children....
      // We use linked hash set because we'd like to preserve the order of children, but at the same time
      //   we'd like to quickly clear the list from duplicates
      val mutableChildren = LinkedHashSet<ChildEntityId>().also { it.addAll(children) }

      val addedChildren = addedChildrenMap[connectionId] ?: emptyList()
      val updatedAddedChildren = addedChildren.mapNotNull { childrenMapper(it) }
      if (connectionId.isOneToOne && updatedAddedChildren.isNotEmpty()) {
        removeObsoleteOneToOneChildren(connectionId, newEntityId, updatedAddedChildren.single())
      }
      if (connectionId.isOneToOne && updatedAddedChildren.isNotEmpty()) {
        mutableChildren.clear()
        mutableChildren.add(updatedAddedChildren.single())
      }
      else {
        // Firstly, we remove the children references that already exist
        //  This is needed to preserve the ordering of children that exist in diff builder (practically, order in updatedAddedChildren)
        mutableChildren.removeAll(updatedAddedChildren)
        mutableChildren.addAll(updatedAddedChildren)
      }

      val removedChildren = removedChildrenMap[connectionId] ?: emptyList()
      for (removedChild in removedChildren) {
        val childChange = diffLog[removedChild.id] as? ChangeEntry.ReplaceEntity
        val newParentId = childChange?.references?.newParents?.get(connectionId)
        if (newParentId != null && isMissingNonNullableParent(connectionId, newParentId)) continue
        // This method may return false if this child is already removed
        mutableChildren.remove(childrenMapper(removedChild))
      }

      val newChildrenToSet = if (childrenOrdering != null) {
        val ordering = childrenOrdering[connectionId]
        if (ordering != null) {
          val mappedOrderedChildren = ordering.mapNotNull { childrenMapper(it) }
          mutableChildren.orderByPatternAndDestroySource(mappedOrderedChildren)
        }
        else mutableChildren.toList() // Looking forward to the ordered collections
      }
      else mutableChildren.toList()
      // .... Update if something changed
      if (children != newChildrenToSet) {
        val modifications = target.refs.replaceChildrenOfParent(connectionId, newEntityId, newChildrenToSet)
        target.createReplaceEventsForUpdates(modifications, connectionId)
      }
    }
  }

  // All elements from the pattern must exist in set
  // All elements that are not found in pattern are pushed to the end of list
  private fun LinkedHashSet<ChildEntityId>.orderByPatternAndDestroySource(pattern: List<ChildEntityId>): List<ChildEntityId> {
    val mutableChildrenToOrder = this
    val result = ArrayList<ChildEntityId>(this.size)
    val sorted = ArrayList<ChildEntityId>()
    for (patternItem in pattern) {
      if (patternItem in mutableChildrenToOrder) {
        sorted.add(patternItem)
      }
    }
    mutableChildrenToOrder.removeAll(pattern)
    result.addAll(mutableChildrenToOrder)
    // We add sorted items at the end because the children can be updated in two ways: update children or update parent
    // If we update children, we generate ordering for all children. If we update parent, we generate ordering for a single child and
    //  it's always at the end
    result.addAll(sorted)
    return result
  }

  private fun childrenMapper(child: ChildEntityId): ChildEntityId? {
    if (child.id.notThis() in rejectedEntities) return null
    return if (diffLog[child.id] is ChangeEntry.AddEntity) {
      val possibleNewChildId = replaceMap[child.id.notThis()]
      if (possibleNewChildId != null) {
        possibleNewChildId.id.asChild()
      }
      else {
        val bookedChildId = target.entitiesByType.book(child.id.clazz)
        replaceMap[child.id.notThis()] = bookedChildId.asThis()
        bookedChildId.asChild()
      }
    }
    else {
      if (replaceMap.inverse()[child.id.asThis()] == null && target.entityDataById(child.id) != null) {
        child
      }
      else null
    }
  }

  private fun replaceRestoreParents(
    change: ChangeEntry.ReplaceEntity,
    newEntityId: EntityId,
  ) {
    val removedParents = change.references?.removedParents?.mapValues { it.value } ?: emptyMap()
    val newParents = change.references?.newParents?.mapValues { it.value } ?: emptyMap()
    val modifiableNewParents = newParents.toMutableMap()

    val newChildEntityId = newEntityId.asChild()
    val existingParents = target.refs.getParentRefsOfChild(newChildEntityId)
    for ([connectionId, existingParent] in existingParents) {
      val newParentId = newParents[connectionId]
      if (newParentId != null && isMissingNonNullableParent(connectionId, newParentId)) {
        val message = "Cannot restore some dependencies; $connectionId"
        LOG.error(message, ApplyChangesFromException(message))
        modifiableNewParents.remove(connectionId)
        continue
      }

      if (connectionId in removedParents) {
        // target child doesn't have a parent anymore
        if (!connectionId.canRemoveParent() && connectionId !in newParents) {
          val message = "Cannot restore some dependencies; $connectionId"
          LOG.error(message, ApplyChangesFromException(message))
        }
        else {
          val modifications = target.refs.removeParentToChildRef(connectionId, existingParent, newChildEntityId)
          target.createReplaceEventsForUpdates(modifications, connectionId)
        }
      }
      if (connectionId in newParents) {
        val newParent = newParents[connectionId]!!
        if (diffLog[newParent.id] is ChangeEntry.AddEntity) {
          if (newParent.id.notThis() in rejectedEntities) {
            if (connectionId !in removedParents) {
              val modifications = target.refs.removeParentToChildRef(connectionId, existingParent, newChildEntityId)
              target.createReplaceEventsForUpdates(modifications, connectionId)
            }
          }
          else {
            var possibleNewParent = replaceMap[newParent.id.notThis()]
            if (possibleNewParent == null) {
              possibleNewParent = target.entitiesByType.book(newParent.id.clazz).asThis()
              replaceMap[newParent.id.notThis()] = possibleNewParent
            }
            val modifications = target.refs.replaceParentOfChild(connectionId, newEntityId.asChild(), possibleNewParent.id.asParent())
            target.createReplaceEventsForUpdates(modifications, connectionId)
          }
        }
        else {
          if (target.entityDataById(newParent.id) != null) {
            removeObsoleteOneToOneChildren(connectionId, newParent, newChildEntityId)
            val modifications = target.refs.replaceParentOfChild(connectionId, newEntityId.asChild(), newParent)
            target.createReplaceEventsForUpdates(modifications, connectionId)
          }
          else {
            val modifications = target.refs.removeParentToChildRef(connectionId, existingParent, newChildEntityId)
            target.createReplaceEventsForUpdates(modifications, connectionId)
          }
        }
        modifiableNewParents.remove(connectionId)
      }
    }

    // Any new parents? Add them
    for ([connectionId, parentId] in modifiableNewParents) {
      if (diffLog[parentId.id] is ChangeEntry.AddEntity) {
        if (parentId.id.notThis() in rejectedEntities) continue
        var possibleNewParent = replaceMap[parentId.id.notThis()]
        if (possibleNewParent == null) {
          possibleNewParent = target.entitiesByType.book(parentId.id.clazz).asThis()
          replaceMap[parentId.id.notThis()] = possibleNewParent
        }
        val modifications = target.refs.replaceParentOfChild(connectionId, newEntityId.asChild(), possibleNewParent.id.asParent())
        target.createReplaceEventsForUpdates(modifications, connectionId)
      }
      else {
        if (target.entityDataById(parentId.id) != null) {
          removeObsoleteOneToOneChildren(connectionId, parentId, newChildEntityId)
          val modifications = target.refs.replaceParentOfChild(connectionId, newEntityId.asChild(), parentId)
          target.createReplaceEventsForUpdates(modifications, connectionId)
        }
      }
    }
  }

  private fun isMissingNonNullableParent(connectionId: ConnectionId, parentId: ParentEntityId): Boolean {
    return !connectionId.canRemoveParent() && isMissingParent(parentId)
  }

  private fun hasMissingNonNullableParent(sourceParents: Map<ConnectionId, ParentEntityId>): Boolean {
    return sourceParents.any { [connectionId, parentId] ->
      isMissingNonNullableParent(connectionId, parentId)
    }
  }

  /**
   * Finds the added entities that the target cannot accept before the first change is applied.
   * The result of a change that refers to such an entity then does not depend on the order of the changes.
   */
  private fun collectRejectedEntities() {
    for (change in diffLog.values) {
      if (change !is ChangeEntry.AddEntity) continue
      val sourceEntityId = change.entityData.createEntityId().notThis()
      addedEntityParents[sourceEntityId] = diff.refs.getParentRefsOfChild(sourceEntityId.id.asChild())
    }
    do {
      var changed = false
      for ([sourceEntityId, sourceParents] in addedEntityParents) {
        if (sourceEntityId !in rejectedEntities && hasMissingNonNullableParent(sourceParents)) {
          rejectedEntities.add(sourceEntityId)
          changed = true
        }
      }
    }
    while (changed)
  }

  private fun isMissingParent(parentId: ParentEntityId): Boolean {
    return if (diffLog[parentId.id] is ChangeEntry.AddEntity) {
      parentId.id.notThis() in rejectedEntities
    }
    else target.entityDataById(parentId.id) == null
  }

  private fun rejectAddedEntity(sourceEntityId: NotThisEntityId) {
    rejectedEntities.add(sourceEntityId)
    val targetEntityId = replaceMap[sourceEntityId] ?: target.entitiesByType.book(sourceEntityId.id.clazz).asThis().also {
      replaceMap[sourceEntityId] = it
    }
    removeRejectedSubtree(targetEntityId)
  }

  private fun removeRejectedSubtree(rootEntityId: ThisEntityId) {
    val subtree = LinkedHashSet<EntityId>()

    fun collectSubtree(entityId: EntityId) {
      if (!subtree.add(entityId)) return
      val children = target.refs.getChildrenRefsOfParentBy(entityId.asParent())
      for (childId in children.values.flatten()) {
        replaceMap.inverse()[childId.id.asThis()]?.let(rejectedEntities::add)
        collectSubtree(childId.id)
      }
    }

    collectSubtree(rootEntityId.id)
    for (entityId in subtree) {
      if (target.entityDataById(entityId) != null) {
        target.removeEntityByEntityId(entityId, entityFilter = { false })
      }
    }
    for (entityId in subtree) {
      removeReferencesForRejectedEntity(entityId)
    }
  }

  private fun removeReferencesForRejectedEntity(entityId: EntityId) {
    val childId = entityId.asChild()
    for ([connectionId, parentId] in target.refs.getParentRefsOfChild(childId)) {
      val modifications = target.refs.removeParentToChildRef(connectionId, parentId, childId)
      target.createReplaceEventsForUpdates(modifications, connectionId)
    }

    val parentId = entityId.asParent()
    for ([connectionId, children] in target.refs.getChildrenRefsOfParentBy(parentId)) {
      for (childId in children) {
        val modifications = target.refs.removeParentToChildRef(connectionId, parentId, childId)
        target.createReplaceEventsForUpdates(modifications, connectionId)
      }
    }
  }

  /**
   * Removes the children that [newChildId] replaces in a one-to-one connection with a non-nullable parent.
   * A child that the diff moves to another parent stays.
   */
  private fun removeObsoleteOneToOneChildren(connectionId: ConnectionId, parentId: ParentEntityId, newChildId: ChildEntityId) {
    if (!connectionId.isOneToOne || connectionId.isParentNullable) return
    for (obsoleteChildId in target.refs.getChildrenByParent(connectionId, parentId)) {
      if (obsoleteChildId == newChildId) continue
      val obsoleteChildChange = diffLog[obsoleteChildId.id] as? ChangeEntry.ReplaceEntity
      if (obsoleteChildChange?.references?.newParents?.containsKey(connectionId) == true) continue
      val obsoleteChild = target.entityDataById(obsoleteChildId.id)?.createEntity(target) as? WorkspaceEntityBase ?: continue
      target.removeEntity(obsoleteChild)
    }
  }

  private fun checkSymbolicId(entityData: WorkspaceEntityData<out WorkspaceEntity>, newEntityId: EntityId?) {
    val newSymbolicId = (entityData.createEntity(diff) as? WorkspaceEntityWithSymbolicId)?.symbolicId
    if (newSymbolicId != null) {
      val existingIds = target.indexes.symbolicIdIndex.getIdsByEntry(newSymbolicId)
      if (existingIds != null) {
        val existingIdCheck = if (newEntityId != null) existingIds != newEntityId else true
        if (existingIdCheck) {
          // target symbolic id exists already.
          val existingEntityData = target.entityDataByIdOrDie(existingIds)
          LOG.debug("Removing existing entity... $existingIds")
          target.removeEntity(existingEntityData.createEntity(target))
          val message = """
                                  Symbolic ID already exists. Removing old entity
                                  Symbolic ID: $newSymbolicId
                                  Existing entity data: $existingEntityData
                                  New entity data: $entityData
                                  """.trimIndent()
          LOG.error(message, ApplyChangesFromException(message))
        }
      }
    }
  }

  companion object {
    private val LOG = logger<ApplyChangesFromOperation>()
  }
}