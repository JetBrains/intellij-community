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
import com.intellij.platform.workspace.storage.testEntities.entities.OptionalOneToOneChildEntity
import com.intellij.platform.workspace.storage.testEntities.entities.OptionalOneToOneChildEntityBuilder
import com.intellij.platform.workspace.storage.testEntities.entities.OptionalOneToOneParentEntity
import com.intellij.platform.workspace.storage.testEntities.entities.OptionalOneToOneParentEntityBuilder

@GeneratedCodeApiVersion(3)
@GeneratedCodeImplVersion(7)
@OptIn(WorkspaceEntityInternalApi::class)
internal class OptionalOneToOneParentEntityImpl(private val dataSource: OptionalOneToOneParentEntityData) : OptionalOneToOneParentEntity,
                                                                                                            WorkspaceEntityBase(dataSource) {
  private companion object {
    internal val CHILD_CONNECTION_ID: ConnectionId = ConnectionId.create(OptionalOneToOneParentEntity::class.java,
                                                                         OptionalOneToOneChildEntity::class.java,
                                                                         ConnectionId.ConnectionType.ONE_TO_ONE,
                                                                         true)
    private val connections = listOf<ConnectionId>(CHILD_CONNECTION_ID)
  }

  override val child: OptionalOneToOneChildEntity?
    get() = getChild(CHILD_CONNECTION_ID)
  override val entitySource: EntitySource
    get() {
      readField("entitySource")
      return dataSource.entitySource
    }

  override fun connectionIdList(): List<ConnectionId> {
    return connections
  }

  internal class Builder(result: OptionalOneToOneParentEntityData?) :
    ModifiableWorkspaceEntityBase<OptionalOneToOneParentEntity, OptionalOneToOneParentEntityData>(result),
    OptionalOneToOneParentEntityBuilder {
    internal constructor() : this(OptionalOneToOneParentEntityData())

    override fun checkInitialization() {
      if (!getEntityData().isEntitySourceInitialized()) {
        error("Field WorkspaceEntity#entitySource should be initialized")
      }
    }

    override fun connectionIdList(): List<ConnectionId> {
      return connections
    }

    override fun relabel(dataSource: WorkspaceEntity, parents: Set<WorkspaceEntity>?) {
      dataSource as OptionalOneToOneParentEntity
      if (this.entitySource != dataSource.entitySource) this.entitySource = dataSource.entitySource
      updateChildToParentReferences(parents)
    }

    override var child: OptionalOneToOneChildEntityBuilder?
      get() = getChild(CHILD_CONNECTION_ID) as? OptionalOneToOneChildEntityBuilder?
      set(value) {
        changeChild(value, CHILD_CONNECTION_ID)
        addChangedProperty("child")
      }

    override fun getEntityClass(): Class<OptionalOneToOneParentEntity> = OptionalOneToOneParentEntity::class.java
  }
}

@OptIn(WorkspaceEntityInternalApi::class)
internal class OptionalOneToOneParentEntityData : WorkspaceEntityData<OptionalOneToOneParentEntity>() {
  override fun newInstance(): OptionalOneToOneParentEntity = OptionalOneToOneParentEntityImpl(this)
  override fun newBuilderInstance(): ModifiableWorkspaceEntityBase<OptionalOneToOneParentEntity, *> =
    OptionalOneToOneParentEntityImpl.Builder(null)

  override fun getMetadata(): EntityMetadata {
    return MetadataStorageImpl.getMetadataByTypeFqn("com.intellij.platform.workspace.storage.testEntities.entities.OptionalOneToOneParentEntity") as EntityMetadata
  }

  override fun getEntityInterface(): Class<out WorkspaceEntity> {
    return OptionalOneToOneParentEntity::class.java
  }

  override fun createDetachedEntity(parents: List<WorkspaceEntityBuilder<*>>): WorkspaceEntityBuilder<*> {
    return OptionalOneToOneParentEntity(entitySource)
  }

  override fun equals(other: Any?): Boolean {
    if (other == null) return false
    if (this.javaClass != other.javaClass) return false
    other as OptionalOneToOneParentEntityData
    if (this.entitySource != other.entitySource) return false
    return true
  }

  override fun equalsIgnoringEntitySource(other: Any?): Boolean {
    if (other == null) return false
    if (this.javaClass != other.javaClass) return false
    other as OptionalOneToOneParentEntityData
    return true
  }

  override fun hashCode(): Int {
    var result = entitySource.hashCode()
    return result
  }

  override fun hashCodeIgnoringEntitySource(): Int {
    var result = javaClass.hashCode()
    return result
  }
}
