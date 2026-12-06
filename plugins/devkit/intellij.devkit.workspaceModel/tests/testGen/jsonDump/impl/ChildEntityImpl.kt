// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:OptIn(EntityStorageInstrumentationApi::class)

package com.intellij.devkit.workspaceModel.jsonDump.impl

import com.intellij.devkit.workspaceModel.jsonDump.BaseTestEntity
import com.intellij.devkit.workspaceModel.jsonDump.BaseTestEntityBuilder
import com.intellij.devkit.workspaceModel.jsonDump.ChildEntity
import com.intellij.devkit.workspaceModel.jsonDump.ChildEntityBuilder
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

@GeneratedCodeApiVersion(3)
@GeneratedCodeImplVersion(7)
@OptIn(WorkspaceEntityInternalApi::class)
internal class ChildEntityImpl(private val dataSource: ChildEntityData) : ChildEntity, WorkspaceEntityBase(dataSource) {
  private companion object {
    internal val PARENT_CONNECTION_ID: ConnectionId =
      ConnectionId.create(BaseTestEntity::class.java, ChildEntity::class.java, ConnectionId.ConnectionType.ONE_TO_MANY, false)
    private val connections = listOf<ConnectionId>(PARENT_CONNECTION_ID)
  }

  override val childName: String
    get() {
      readField("childName")
      return dataSource.childName
    }
  override val parent: BaseTestEntity
    get() = getParent(PARENT_CONNECTION_ID) ?: error("Parent parent not found for ChildEntity")
  override val entitySource: EntitySource
    get() {
      readField("entitySource")
      return dataSource.entitySource
    }

  override fun connectionIdList(): List<ConnectionId> {
    return connections
  }

  internal class Builder(result: ChildEntityData?) : ModifiableWorkspaceEntityBase<ChildEntity, ChildEntityData>(result),
                                                     ChildEntityBuilder {
    internal constructor() : this(ChildEntityData())

    override fun checkInitialization() {
      if (!getEntityData().isEntitySourceInitialized()) {
        error("Field WorkspaceEntity#entitySource should be initialized")
      }
      if (!getEntityData().isChildNameInitialized()) {
        error("Field ChildEntity#childName should be initialized")
      }
      if (getParent(PARENT_CONNECTION_ID) == null) {
        error("Field ChildEntity#parent should be initialized")
      }
    }

    override fun connectionIdList(): List<ConnectionId> {
      return connections
    }

    override fun relabel(dataSource: WorkspaceEntity, parents: Set<WorkspaceEntity>?) {
      dataSource as ChildEntity
      if (this.entitySource != dataSource.entitySource) this.entitySource = dataSource.entitySource
      if (this.childName != dataSource.childName) this.childName = dataSource.childName
      updateChildToParentReferences(parents)
    }

    override var childName: String
      get() = getEntityData().childName
      set(value) {
        checkModificationAllowed()
        getEntityData(true).childName = value
        addChangedProperty("childName")
      }
    override var parent: BaseTestEntityBuilder
      get() = getParent(PARENT_CONNECTION_ID) as? BaseTestEntityBuilder ?: error("parent is null for ChildEntity")
      set(value) {
        changeParentOfMany(value, PARENT_CONNECTION_ID)
        addChangedProperty("parent")
      }

    override fun getEntityClass(): Class<ChildEntity> = ChildEntity::class.java
  }
}

@OptIn(WorkspaceEntityInternalApi::class)
internal class ChildEntityData : WorkspaceEntityData<ChildEntity>() {
  lateinit var childName: String
  internal fun isChildNameInitialized(): Boolean = ::childName.isInitialized
  override fun newInstance(): ChildEntity = ChildEntityImpl(this)
  override fun newBuilderInstance(): ModifiableWorkspaceEntityBase<ChildEntity, *> = ChildEntityImpl.Builder(null)
  override fun getMetadata(): EntityMetadata {
    return MetadataStorageImpl.getMetadataByTypeFqn("com.intellij.devkit.workspaceModel.jsonDump.ChildEntity") as EntityMetadata
  }

  override fun getEntityInterface(): Class<out WorkspaceEntity> {
    return ChildEntity::class.java
  }

  override fun createDetachedEntity(parents: List<WorkspaceEntityBuilder<*>>): WorkspaceEntityBuilder<*> {
    return ChildEntity(childName, entitySource) {
      parents.filterIsInstance<BaseTestEntityBuilder>().singleOrNull()?.let { this.parent = it }
    }
  }

  override fun getRequiredParents(): List<Class<out WorkspaceEntity>> {
    val res = mutableListOf<Class<out WorkspaceEntity>>()
    res.add(BaseTestEntity::class.java)
    return res
  }

  override fun equals(other: Any?): Boolean {
    if (other == null) return false
    if (this.javaClass != other.javaClass) return false
    other as ChildEntityData
    if (this.entitySource != other.entitySource) return false
    if (this.childName != other.childName) return false
    return true
  }

  override fun equalsIgnoringEntitySource(other: Any?): Boolean {
    if (other == null) return false
    if (this.javaClass != other.javaClass) return false
    other as ChildEntityData
    if (this.childName != other.childName) return false
    return true
  }

  override fun hashCode(): Int {
    var result = entitySource.hashCode()
    result = 31 * result + childName.hashCode()
    return result
  }

  override fun hashCodeIgnoringEntitySource(): Int {
    var result = javaClass.hashCode()
    result = 31 * result + childName.hashCode()
    return result
  }
}
