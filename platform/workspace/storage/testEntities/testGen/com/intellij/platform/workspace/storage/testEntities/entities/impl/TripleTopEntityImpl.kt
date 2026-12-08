// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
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
import com.intellij.platform.workspace.storage.testEntities.entities.TripleMidEntity
import com.intellij.platform.workspace.storage.testEntities.entities.TripleMidEntityBuilder
import com.intellij.platform.workspace.storage.testEntities.entities.TripleTopEntity
import com.intellij.platform.workspace.storage.testEntities.entities.TripleTopEntityBuilder
import com.intellij.platform.workspace.storage.testEntities.entities.TripleTopId

@GeneratedCodeApiVersion(3)
@GeneratedCodeImplVersion(7)
@OptIn(WorkspaceEntityInternalApi::class)
internal class TripleTopEntityImpl(private val dataSource: TripleTopEntityData) : TripleTopEntity, WorkspaceEntityBase(dataSource) {
  private companion object {
    internal val MIDCHILDREN_CONNECTION_ID: ConnectionId =
      ConnectionId.create(TripleTopEntity::class.java, TripleMidEntity::class.java, ConnectionId.ConnectionType.ONE_TO_MANY, false)
    private val connections = listOf<ConnectionId>(MIDCHILDREN_CONNECTION_ID)
  }

  override val symbolicId: TripleTopId = super.symbolicId
  override val name: String
    get() {
      readField("name")
      return dataSource.name
    }
  override val midChildren: List<TripleMidEntity>
    get() = getChildren(MIDCHILDREN_CONNECTION_ID) ?: error("Children list midChildren not found for TripleTopEntity")
  override val entitySource: EntitySource
    get() {
      readField("entitySource")
      return dataSource.entitySource
    }

  override fun connectionIdList(): List<ConnectionId> {
    return connections
  }

  internal class Builder(result: TripleTopEntityData?) : ModifiableWorkspaceEntityBase<TripleTopEntity, TripleTopEntityData>(result),
                                                         TripleTopEntityBuilder {
    internal constructor() : this(TripleTopEntityData())

    override fun checkInitialization() {
      if (!getEntityData().isEntitySourceInitialized()) {
        error("Field WorkspaceEntity#entitySource should be initialized")
      }
      if (!getEntityData().isNameInitialized()) {
        error("Field TripleTopEntity#name should be initialized")
      }
    }

    override fun connectionIdList(): List<ConnectionId> {
      return connections
    }

    override fun relabel(dataSource: WorkspaceEntity, parents: Set<WorkspaceEntity>?) {
      dataSource as TripleTopEntity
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
    override var midChildren: List<TripleMidEntityBuilder>
      @Suppress("UNCHECKED_CAST")
      get() = getChildren(MIDCHILDREN_CONNECTION_ID) as List<TripleMidEntityBuilder>
      set(value) {
        changeChildren(value, MIDCHILDREN_CONNECTION_ID)
        propertyChanged()
      }

    override fun getEntityClass(): Class<TripleTopEntity> = TripleTopEntity::class.java
  }
}

@OptIn(WorkspaceEntityInternalApi::class)
internal class TripleTopEntityData : WorkspaceEntityData<TripleTopEntity>() {
  lateinit var name: String
  internal fun isNameInitialized(): Boolean = ::name.isInitialized
  override fun newInstance(): TripleTopEntity = TripleTopEntityImpl(this)
  override fun newBuilderInstance(): ModifiableWorkspaceEntityBase<TripleTopEntity, *> = TripleTopEntityImpl.Builder(null)
  override fun getMetadata(): EntityMetadata {
    return MetadataStorageImpl.getMetadataByTypeFqn("com.intellij.platform.workspace.storage.testEntities.entities.TripleTopEntity") as EntityMetadata
  }

  override fun getEntityInterface(): Class<out WorkspaceEntity> {
    return TripleTopEntity::class.java
  }

  override fun createDetachedEntity(parents: List<WorkspaceEntityBuilder<*>>): WorkspaceEntityBuilder<*> {
    return TripleTopEntity(name, entitySource)
  }

  override fun equals(other: Any?): Boolean {
    if (other == null) return false
    if (this.javaClass != other.javaClass) return false
    other as TripleTopEntityData
    if (this.entitySource != other.entitySource) return false
    if (this.name != other.name) return false
    return true
  }

  override fun equalsIgnoringEntitySource(other: Any?): Boolean {
    if (other == null) return false
    if (this.javaClass != other.javaClass) return false
    other as TripleTopEntityData
    if (this.name != other.name) return false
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
