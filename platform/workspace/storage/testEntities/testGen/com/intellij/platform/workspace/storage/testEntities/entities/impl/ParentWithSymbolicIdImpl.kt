// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:OptIn(EntityStorageInstrumentationApi::class)

package com.intellij.platform.workspace.storage.testEntities.entities.impl

import com.intellij.platform.workspace.storage.ConnectionId
import com.intellij.platform.workspace.storage.EntitySource
import com.intellij.platform.workspace.storage.GeneratedCodeApiVersion
import com.intellij.platform.workspace.storage.GeneratedCodeImplVersion
import com.intellij.platform.workspace.storage.WorkspaceEntity
import com.intellij.platform.workspace.storage.WorkspaceEntityBuilder
import com.intellij.platform.workspace.storage.WorkspaceEntityInternalApi
import com.intellij.platform.workspace.storage.impl.ModifiableWorkspaceEntityBase
import com.intellij.platform.workspace.storage.impl.WorkspaceEntityBase
import com.intellij.platform.workspace.storage.impl.WorkspaceEntityData
import com.intellij.platform.workspace.storage.instrumentation.EntityStorageInstrumentationApi
import com.intellij.platform.workspace.storage.metadata.model.EntityMetadata
import com.intellij.platform.workspace.storage.testEntities.entities.ExtensionChildWithSymbolicId
import com.intellij.platform.workspace.storage.testEntities.entities.ExtensionChildWithSymbolicIdBuilder
import com.intellij.platform.workspace.storage.testEntities.entities.ParentSymbolicId
import com.intellij.platform.workspace.storage.testEntities.entities.ParentWithSymbolicId
import com.intellij.platform.workspace.storage.testEntities.entities.ParentWithSymbolicIdBuilder

@GeneratedCodeApiVersion(3)
@GeneratedCodeImplVersion(7)
@OptIn(WorkspaceEntityInternalApi::class)
internal class ParentWithSymbolicIdImpl(private val dataSource: ParentWithSymbolicIdData) : ParentWithSymbolicId,
                                                                                            WorkspaceEntityBase(dataSource) {
  private companion object {
    internal val CHILD_CONNECTION_ID: ConnectionId = ConnectionId.create(ParentWithSymbolicId::class.java,
                                                                         ExtensionChildWithSymbolicId::class.java,
                                                                         ConnectionId.ConnectionType.ONE_TO_ONE,
                                                                         true)
    private val connections = listOf<ConnectionId>(CHILD_CONNECTION_ID)
  }

  override val symbolicId: ParentSymbolicId = super.symbolicId
  override val name: String
    get() {
      readField("name")
      return dataSource.name
    }
  override val data: String
    get() {
      readField("data")
      return dataSource.data
    }
  override val child: ExtensionChildWithSymbolicId?
    get() = getChild(CHILD_CONNECTION_ID)
  override val entitySource: EntitySource
    get() {
      readField("entitySource")
      return dataSource.entitySource
    }

  override fun connectionIdList(): List<ConnectionId> {
    return connections
  }

  internal class Builder(result: ParentWithSymbolicIdData?) :
    ModifiableWorkspaceEntityBase<ParentWithSymbolicId, ParentWithSymbolicIdData>(result), ParentWithSymbolicIdBuilder {
    internal constructor() : this(ParentWithSymbolicIdData())

    override fun checkInitialization() {
      if (!getEntityData().isEntitySourceInitialized()) {
        error("Field WorkspaceEntity#entitySource should be initialized")
      }
      if (!getEntityData().isNameInitialized()) {
        error("Field ParentWithSymbolicId#name should be initialized")
      }
      if (!getEntityData().isDataInitialized()) {
        error("Field ParentWithSymbolicId#data should be initialized")
      }
    }

    override fun connectionIdList(): List<ConnectionId> {
      return connections
    }

    override fun relabel(dataSource: WorkspaceEntity, parents: Set<WorkspaceEntity>?) {
      dataSource as ParentWithSymbolicId
      if (this.entitySource != dataSource.entitySource) this.entitySource = dataSource.entitySource
      if (this.name != dataSource.name) this.name = dataSource.name
      if (this.data != dataSource.data) this.data = dataSource.data
      updateChildToParentReferences(parents)
    }

    override var name: String
      get() = getEntityData().name
      set(value) {
        checkModificationAllowed()
        getEntityData(true).name = value
        addChangedProperty("name")
      }
    override var data: String
      get() = getEntityData().data
      set(value) {
        checkModificationAllowed()
        getEntityData(true).data = value
        addChangedProperty("data")
      }
    override var child: ExtensionChildWithSymbolicIdBuilder?
      get() = getChild(CHILD_CONNECTION_ID) as? ExtensionChildWithSymbolicIdBuilder?
      set(value) {
        changeChild(value, CHILD_CONNECTION_ID)
        addChangedProperty("child")
      }

    override fun getEntityClass(): Class<ParentWithSymbolicId> = ParentWithSymbolicId::class.java
  }
}

@OptIn(WorkspaceEntityInternalApi::class)
internal class ParentWithSymbolicIdData : WorkspaceEntityData<ParentWithSymbolicId>() {
  lateinit var name: String
  lateinit var data: String
  internal fun isNameInitialized(): Boolean = ::name.isInitialized
  internal fun isDataInitialized(): Boolean = ::data.isInitialized
  override fun newInstance(): ParentWithSymbolicId = ParentWithSymbolicIdImpl(this)
  override fun newBuilderInstance(): ModifiableWorkspaceEntityBase<ParentWithSymbolicId, *> = ParentWithSymbolicIdImpl.Builder(null)
  override fun getMetadata(): EntityMetadata {
    return MetadataStorageImpl.getMetadataByTypeFqn("com.intellij.platform.workspace.storage.testEntities.entities.ParentWithSymbolicId") as EntityMetadata
  }

  override fun getEntityInterface(): Class<out WorkspaceEntity> {
    return ParentWithSymbolicId::class.java
  }

  override fun createDetachedEntity(parents: List<WorkspaceEntityBuilder<*>>): WorkspaceEntityBuilder<*> {
    return ParentWithSymbolicId(name, data, entitySource)
  }

  override fun equals(other: Any?): Boolean {
    if (other == null) return false
    if (this.javaClass != other.javaClass) return false
    other as ParentWithSymbolicIdData
    if (this.entitySource != other.entitySource) return false
    if (this.name != other.name) return false
    if (this.data != other.data) return false
    return true
  }

  override fun equalsIgnoringEntitySource(other: Any?): Boolean {
    if (other == null) return false
    if (this.javaClass != other.javaClass) return false
    other as ParentWithSymbolicIdData
    if (this.name != other.name) return false
    if (this.data != other.data) return false
    return true
  }

  override fun hashCode(): Int {
    var result = entitySource.hashCode()
    result = 31 * result + name.hashCode()
    result = 31 * result + data.hashCode()
    return result
  }

  override fun hashCodeIgnoringEntitySource(): Int {
    var result = javaClass.hashCode()
    result = 31 * result + name.hashCode()
    result = 31 * result + data.hashCode()
    return result
  }
}
