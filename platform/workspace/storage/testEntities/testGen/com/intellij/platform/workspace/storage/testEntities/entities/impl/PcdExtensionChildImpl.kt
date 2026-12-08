// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:OptIn(EntityStorageInstrumentationApi::class)

package com.intellij.platform.workspace.storage.testEntities.entities.impl

import com.intellij.platform.workspace.storage.ConnectionId
import com.intellij.platform.workspace.storage.EntitySource
import com.intellij.platform.workspace.storage.GeneratedCodeApiVersion
import com.intellij.platform.workspace.storage.GeneratedCodeImplVersion
import com.intellij.platform.workspace.storage.SymbolicEntityId
import com.intellij.platform.workspace.storage.WorkspaceEntity
import com.intellij.platform.workspace.storage.WorkspaceEntityBuilder
import com.intellij.platform.workspace.storage.WorkspaceEntityInternalApi
import com.intellij.platform.workspace.storage.impl.ModifiableWorkspaceEntityBase
import com.intellij.platform.workspace.storage.impl.SoftLinkable
import com.intellij.platform.workspace.storage.impl.WithDependentSymbolicId
import com.intellij.platform.workspace.storage.impl.WorkspaceEntityBase
import com.intellij.platform.workspace.storage.impl.WorkspaceEntityData
import com.intellij.platform.workspace.storage.impl.indices.WorkspaceMutableIndex
import com.intellij.platform.workspace.storage.instrumentation.EntityStorageInstrumentationApi
import com.intellij.platform.workspace.storage.metadata.model.EntityMetadata
import com.intellij.platform.workspace.storage.testEntities.entities.PCDId1
import com.intellij.platform.workspace.storage.testEntities.entities.PCDIdExtension
import com.intellij.platform.workspace.storage.testEntities.entities.PcdExtensionChild
import com.intellij.platform.workspace.storage.testEntities.entities.PcdExtensionChildBuilder
import com.intellij.platform.workspace.storage.testEntities.entities.PcdParent1Entity
import com.intellij.platform.workspace.storage.testEntities.entities.PcdParent1EntityBuilder

@GeneratedCodeApiVersion(3)
@GeneratedCodeImplVersion(7)
@OptIn(WorkspaceEntityInternalApi::class)
internal class PcdExtensionChildImpl(private val dataSource: PcdExtensionChildData) : PcdExtensionChild, WorkspaceEntityBase(dataSource) {
  internal companion object {
    internal val PARENT_CONNECTION_ID: ConnectionId =
      ConnectionId.create(PcdParent1Entity::class.java, PcdExtensionChild::class.java, ConnectionId.ConnectionType.ONE_TO_MANY, false)
    private val connections = listOf<ConnectionId>(PARENT_CONNECTION_ID)
    internal val CONNECTIONS_IN_SYMBOLIC_ID: Set<ConnectionId> = setOf(PARENT_CONNECTION_ID)
  }

  override val symbolicId: PCDIdExtension = PCDIdExtension(dataSource.data, dataSource.parentSymbolicId_Synthetic)
  override val data: Float
    get() {
      readField("data")
      return dataSource.data
    }
  override val parent: PcdParent1Entity
    get() = getParent(PARENT_CONNECTION_ID) ?: error("Parent parent not found for PcdExtensionChild")
  override val entitySource: EntitySource
    get() {
      readField("entitySource")
      return dataSource.entitySource
    }

  override fun connectionIdList(): List<ConnectionId> {
    return connections
  }

  internal class Builder(result: PcdExtensionChildData?) : ModifiableWorkspaceEntityBase<PcdExtensionChild, PcdExtensionChildData>(result),
                                                           PcdExtensionChildBuilder {
    internal constructor() : this(PcdExtensionChildData())

    override fun checkInitialization() {
      if (!getEntityData().isEntitySourceInitialized()) {
        error("Field WorkspaceEntity#entitySource should be initialized")
      }
      if (getParent(PARENT_CONNECTION_ID) == null) {
        error("Field PcdExtensionChild#parent should be initialized")
      }
      if (!getEntityData().isParentSymbolicId_SyntheticInitialized()) {
        error("Field PcdExtensionChild#parent should be initialized")
      }
    }

    override fun connectionIdList(): List<ConnectionId> {
      return connections
    }

    override fun relabel(dataSource: WorkspaceEntity, parents: Set<WorkspaceEntity>?) {
      dataSource as PcdExtensionChild
      if (this.entitySource != dataSource.entitySource) this.entitySource = dataSource.entitySource
      if (this.data != dataSource.data) this.data = dataSource.data
      updateChildToParentReferences(parents)
    }

    override var data: Float
      get() = getEntityData().data
      set(value) {
        checkModificationAllowed()
        getEntityData(true).data = value
        propertyChanged()
      }
    override var parent: PcdParent1EntityBuilder
      get() = getParent(PARENT_CONNECTION_ID) as? PcdParent1EntityBuilder ?: error("parent is null for PcdExtensionChild")
      set(value) {
        changeParentOfMany(value, PARENT_CONNECTION_ID)
        propertyChanged()
      }

    override fun getEntityClass(): Class<PcdExtensionChild> = PcdExtensionChild::class.java
    override fun calculateSymbolicId() {
      val _parentAsBase = parent as ModifiableWorkspaceEntityBase<*, *>
      _parentAsBase.calculateSymbolicId()
      getEntityData(true).parentSymbolicId_Synthetic = parent.symbolicId
    }
  }
}

@OptIn(WorkspaceEntityInternalApi::class)
internal class PcdExtensionChildData : WorkspaceEntityData<PcdExtensionChild>(), SoftLinkable, WithDependentSymbolicId {
  var data: Float = 0f
  lateinit var parentSymbolicId_Synthetic: PCDId1
  internal fun isParentSymbolicId_SyntheticInitialized(): Boolean = ::parentSymbolicId_Synthetic.isInitialized
  override fun updateParentSymbolicId(connectionId: ConnectionId, parentId: SymbolicEntityId<*>): Boolean {
    if (connectionId != PcdExtensionChildImpl.PARENT_CONNECTION_ID || parentSymbolicId_Synthetic == parentId) {
      return false
    }
    parentSymbolicId_Synthetic = parentId as PCDId1
    return true
  }

  override fun connectionsInSymbolicId(): Set<ConnectionId> {
    return PcdExtensionChildImpl.CONNECTIONS_IN_SYMBOLIC_ID
  }

  override fun getLinks(): Set<SymbolicEntityId<*>> {
    val result = HashSet<SymbolicEntityId<*>>()
    result.add(parentSymbolicId_Synthetic)
    return result
  }

  override fun index(index: WorkspaceMutableIndex<SymbolicEntityId<*>>) {
    index.index(this, parentSymbolicId_Synthetic)
  }

  override fun updateLinksIndex(prev: Set<SymbolicEntityId<*>>, index: WorkspaceMutableIndex<SymbolicEntityId<*>>) {
    val mutablePreviousSet = HashSet(prev)
    val removedItem_parentSymbolicId_Synthetic = mutablePreviousSet.remove(parentSymbolicId_Synthetic)
    if (!removedItem_parentSymbolicId_Synthetic) {
      index.index(this, parentSymbolicId_Synthetic)
    }
    for (removed in mutablePreviousSet) {
      index.remove(this, removed)
    }
  }

  override fun updateLink(oldLink: SymbolicEntityId<*>, newLink: SymbolicEntityId<*>): Boolean {
    var changed = false
    val parentSymbolicId_Synthetic_data = if (parentSymbolicId_Synthetic == oldLink) {
      changed = true
      newLink as PCDId1
    }
    else {
      null
    }
    if (parentSymbolicId_Synthetic_data != null) {
      parentSymbolicId_Synthetic = parentSymbolicId_Synthetic_data
    }
    return changed
  }

  override fun newInstance(): PcdExtensionChild = PcdExtensionChildImpl(this)
  override fun newBuilderInstance(): ModifiableWorkspaceEntityBase<PcdExtensionChild, *> = PcdExtensionChildImpl.Builder(null)
  override fun getMetadata(): EntityMetadata {
    return MetadataStorageImpl.getMetadataByTypeFqn("com.intellij.platform.workspace.storage.testEntities.entities.PcdExtensionChild") as EntityMetadata
  }

  override fun getEntityInterface(): Class<out WorkspaceEntity> {
    return PcdExtensionChild::class.java
  }

  override fun createDetachedEntity(parents: List<WorkspaceEntityBuilder<*>>): WorkspaceEntityBuilder<*> {
    return PcdExtensionChild(data, entitySource) {
      parents.filterIsInstance<PcdParent1EntityBuilder>().singleOrNull()?.let { this.parent = it }
    }
  }

  override fun getRequiredParents(): List<Class<out WorkspaceEntity>> {
    val res = mutableListOf<Class<out WorkspaceEntity>>()
    res.add(PcdParent1Entity::class.java)
    return res
  }

  override fun equals(other: Any?): Boolean {
    if (other == null) return false
    if (this.javaClass != other.javaClass) return false
    other as PcdExtensionChildData
    if (this.entitySource != other.entitySource) return false
    if (this.data != other.data) return false
    if (this.parentSymbolicId_Synthetic != other.parentSymbolicId_Synthetic) return false
    return true
  }

  override fun equalsIgnoringEntitySource(other: Any?): Boolean {
    if (other == null) return false
    if (this.javaClass != other.javaClass) return false
    other as PcdExtensionChildData
    if (this.data != other.data) return false
    if (this.parentSymbolicId_Synthetic != other.parentSymbolicId_Synthetic) return false
    return true
  }

  override fun hashCode(): Int {
    var result = entitySource.hashCode()
    result = 31 * result + data.hashCode()
    return result
  }

  override fun hashCodeIgnoringEntitySource(): Int {
    var result = javaClass.hashCode()
    result = 31 * result + data.hashCode()
    return result
  }
}
