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
import com.intellij.platform.workspace.storage.testEntities.entities.TripleBotManyEntity
import com.intellij.platform.workspace.storage.testEntities.entities.TripleBotManyEntityBuilder
import com.intellij.platform.workspace.storage.testEntities.entities.TripleBotSingleEntity
import com.intellij.platform.workspace.storage.testEntities.entities.TripleBotSingleEntityBuilder
import com.intellij.platform.workspace.storage.testEntities.entities.TripleMidEntity
import com.intellij.platform.workspace.storage.testEntities.entities.TripleMidEntityBuilder
import com.intellij.platform.workspace.storage.testEntities.entities.TripleMidId
import com.intellij.platform.workspace.storage.testEntities.entities.TripleTopEntity
import com.intellij.platform.workspace.storage.testEntities.entities.TripleTopEntityBuilder
import com.intellij.platform.workspace.storage.testEntities.entities.TripleTopId

@GeneratedCodeApiVersion(3)
@GeneratedCodeImplVersion(7)
@OptIn(WorkspaceEntityInternalApi::class)
internal class TripleMidEntityImpl(private val dataSource: TripleMidEntityData) : TripleMidEntity, WorkspaceEntityBase(dataSource) {
  internal companion object {
    internal val PARENT_CONNECTION_ID: ConnectionId =
      ConnectionId.create(TripleTopEntity::class.java, TripleMidEntity::class.java, ConnectionId.ConnectionType.ONE_TO_MANY, false)
    internal val BOTMANYCHILDREN_CONNECTION_ID: ConnectionId =
      ConnectionId.create(TripleMidEntity::class.java, TripleBotManyEntity::class.java, ConnectionId.ConnectionType.ONE_TO_MANY, false)
    internal val BOTSINGLECHILD_CONNECTION_ID: ConnectionId =
      ConnectionId.create(TripleMidEntity::class.java, TripleBotSingleEntity::class.java, ConnectionId.ConnectionType.ONE_TO_ONE, false)
    private val connections = listOf<ConnectionId>(PARENT_CONNECTION_ID, BOTMANYCHILDREN_CONNECTION_ID, BOTSINGLECHILD_CONNECTION_ID)
    internal val CONNECTIONS_IN_SYMBOLIC_ID: Set<ConnectionId> = setOf(PARENT_CONNECTION_ID)
  }

  override val symbolicId: TripleMidId = TripleMidId(dataSource.name, dataSource.parentSymbolicId_Synthetic)
  override val name: String
    get() {
      readField("name")
      return dataSource.name
    }
  override val parent: TripleTopEntity
    get() = getParent(PARENT_CONNECTION_ID) ?: error("Parent parent not found for TripleMidEntity")
  override val botManyChildren: List<TripleBotManyEntity>
    get() = getChildren(BOTMANYCHILDREN_CONNECTION_ID) ?: error("Children list botManyChildren not found for TripleMidEntity")
  override val botSingleChild: TripleBotSingleEntity?
    get() = getChild(BOTSINGLECHILD_CONNECTION_ID)
  override val entitySource: EntitySource
    get() {
      readField("entitySource")
      return dataSource.entitySource
    }

  override fun connectionIdList(): List<ConnectionId> {
    return connections
  }

  internal class Builder(result: TripleMidEntityData?) : ModifiableWorkspaceEntityBase<TripleMidEntity, TripleMidEntityData>(result),
                                                         TripleMidEntityBuilder {
    internal constructor() : this(TripleMidEntityData())

    override fun checkInitialization() {
      if (!getEntityData().isEntitySourceInitialized()) {
        error("Field WorkspaceEntity#entitySource should be initialized")
      }
      if (!getEntityData().isNameInitialized()) {
        error("Field TripleMidEntity#name should be initialized")
      }
      if (getParent(PARENT_CONNECTION_ID) == null) {
        error("Field TripleMidEntity#parent should be initialized")
      }
      if (!getEntityData().isParentSymbolicId_SyntheticInitialized()) {
        error("Field TripleMidEntity#parent should be initialized")
      }
    }

    override fun connectionIdList(): List<ConnectionId> {
      return connections
    }

    override fun relabel(dataSource: WorkspaceEntity, parents: Set<WorkspaceEntity>?) {
      dataSource as TripleMidEntity
      if (this.entitySource != dataSource.entitySource) this.entitySource = dataSource.entitySource
      if (this.name != dataSource.name) this.name = dataSource.name
      updateChildToParentReferences(parents)
    }

    override var name: String
      get() = getEntityData().name
      set(value) {
        checkModificationAllowed()
        getEntityData(true).name = value
        propertyChanged()
      }
    override var parent: TripleTopEntityBuilder
      get() = getParent(PARENT_CONNECTION_ID) as? TripleTopEntityBuilder ?: error("parent is null for TripleMidEntity")
      set(value) {
        changeParentOfMany(value, PARENT_CONNECTION_ID)
        propertyChanged()
      }
    override var botManyChildren: List<TripleBotManyEntityBuilder>
      @Suppress("UNCHECKED_CAST")
      get() = getChildren(BOTMANYCHILDREN_CONNECTION_ID) as List<TripleBotManyEntityBuilder>
      set(value) {
        changeChildren(value, BOTMANYCHILDREN_CONNECTION_ID)
        propertyChanged()
      }
    override var botSingleChild: TripleBotSingleEntityBuilder?
      get() = getChild(BOTSINGLECHILD_CONNECTION_ID) as? TripleBotSingleEntityBuilder?
      set(value) {
        changeChild(value, BOTSINGLECHILD_CONNECTION_ID)
        propertyChanged()
      }

    override fun getEntityClass(): Class<TripleMidEntity> = TripleMidEntity::class.java
    override fun calculateSymbolicId() {
      val _parentAsBase = parent as ModifiableWorkspaceEntityBase<*, *>
      _parentAsBase.calculateSymbolicId()
      getEntityData(true).parentSymbolicId_Synthetic = parent.symbolicId
    }
  }
}

@OptIn(WorkspaceEntityInternalApi::class)
internal class TripleMidEntityData : WorkspaceEntityData<TripleMidEntity>(), SoftLinkable, WithDependentSymbolicId {
  lateinit var name: String
  lateinit var parentSymbolicId_Synthetic: TripleTopId
  internal fun isNameInitialized(): Boolean = ::name.isInitialized
  internal fun isParentSymbolicId_SyntheticInitialized(): Boolean = ::parentSymbolicId_Synthetic.isInitialized
  override fun updateParentSymbolicId(connectionId: ConnectionId, parentId: SymbolicEntityId<*>): Boolean {
    if (connectionId != TripleMidEntityImpl.PARENT_CONNECTION_ID || parentSymbolicId_Synthetic == parentId) {
      return false
    }
    parentSymbolicId_Synthetic = parentId as TripleTopId
    return true
  }

  override fun connectionsInSymbolicId(): Set<ConnectionId> {
    return TripleMidEntityImpl.CONNECTIONS_IN_SYMBOLIC_ID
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
      newLink as TripleTopId
    }
    else {
      null
    }
    if (parentSymbolicId_Synthetic_data != null) {
      parentSymbolicId_Synthetic = parentSymbolicId_Synthetic_data
    }
    return changed
  }

  override fun newInstance(): TripleMidEntity = TripleMidEntityImpl(this)
  override fun newBuilderInstance(): ModifiableWorkspaceEntityBase<TripleMidEntity, *> = TripleMidEntityImpl.Builder(null)
  override fun getMetadata(): EntityMetadata {
    return MetadataStorageImpl.getMetadataByTypeFqn("com.intellij.platform.workspace.storage.testEntities.entities.TripleMidEntity") as EntityMetadata
  }

  override fun getEntityInterface(): Class<out WorkspaceEntity> {
    return TripleMidEntity::class.java
  }

  override fun createDetachedEntity(parents: List<WorkspaceEntityBuilder<*>>): WorkspaceEntityBuilder<*> {
    return TripleMidEntity(name, entitySource) {
      parents.filterIsInstance<TripleTopEntityBuilder>().singleOrNull()?.let { this.parent = it }
    }
  }

  override fun getRequiredParents(): List<Class<out WorkspaceEntity>> {
    val res = mutableListOf<Class<out WorkspaceEntity>>()
    res.add(TripleTopEntity::class.java)
    return res
  }

  override fun equals(other: Any?): Boolean {
    if (other == null) return false
    if (this.javaClass != other.javaClass) return false
    other as TripleMidEntityData
    if (this.entitySource != other.entitySource) return false
    if (this.name != other.name) return false
    if (this.parentSymbolicId_Synthetic != other.parentSymbolicId_Synthetic) return false
    return true
  }

  override fun equalsIgnoringEntitySource(other: Any?): Boolean {
    if (other == null) return false
    if (this.javaClass != other.javaClass) return false
    other as TripleMidEntityData
    if (this.name != other.name) return false
    if (this.parentSymbolicId_Synthetic != other.parentSymbolicId_Synthetic) return false
    return true
  }

  override fun hashCode(): Int {
    var result = entitySource.hashCode()
    result = 31 * result + name.hashCode()
    return result
  }

  override fun hashCodeIgnoringEntitySource(): Int {
    var result = javaClass.hashCode()
    result = 31 * result + name.hashCode()
    return result
  }
}
