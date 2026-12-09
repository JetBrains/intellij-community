// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:OptIn(EntityStorageInstrumentationApi::class)

package com.intellij.platform.workspace.storage.testEntities.entities.impl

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
import com.intellij.platform.workspace.storage.testEntities.entities.ExtensionChildSymbolicId
import com.intellij.platform.workspace.storage.testEntities.entities.ExtensionChildWithSymbolicId
import com.intellij.platform.workspace.storage.testEntities.entities.ExtensionChildWithSymbolicIdBuilder

@GeneratedCodeApiVersion(3)
@GeneratedCodeImplVersion(7)
@OptIn(WorkspaceEntityInternalApi::class)
internal class ExtensionChildWithSymbolicIdImpl(private val dataSource: ExtensionChildWithSymbolicIdData) : ExtensionChildWithSymbolicId,
                                                                                                            WorkspaceEntityBase(dataSource) {
  override val symbolicId: ExtensionChildSymbolicId = super.symbolicId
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
  override val entitySource: EntitySource
    get() {
      readField("entitySource")
      return dataSource.entitySource
    }

  internal class Builder(result: ExtensionChildWithSymbolicIdData?) :
    ModifiableWorkspaceEntityBase<ExtensionChildWithSymbolicId, ExtensionChildWithSymbolicIdData>(result),
    ExtensionChildWithSymbolicIdBuilder {
    internal constructor() : this(ExtensionChildWithSymbolicIdData())

    override fun checkInitialization() {
      if (!getEntityData().isEntitySourceInitialized()) {
        error("Field WorkspaceEntity#entitySource should be initialized")
      }
      if (!getEntityData().isNameInitialized()) {
        error("Field ExtensionChildWithSymbolicId#name should be initialized")
      }
      if (!getEntityData().isDataInitialized()) {
        error("Field ExtensionChildWithSymbolicId#data should be initialized")
      }
    }

    override fun relabel(dataSource: WorkspaceEntity, parents: Set<WorkspaceEntity>?) {
      dataSource as ExtensionChildWithSymbolicId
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

    override fun getEntityClass(): Class<ExtensionChildWithSymbolicId> = ExtensionChildWithSymbolicId::class.java
  }
}

@OptIn(WorkspaceEntityInternalApi::class)
internal class ExtensionChildWithSymbolicIdData : WorkspaceEntityData<ExtensionChildWithSymbolicId>() {
  lateinit var name: String
  lateinit var data: String
  internal fun isNameInitialized(): Boolean = ::name.isInitialized
  internal fun isDataInitialized(): Boolean = ::data.isInitialized
  override fun newInstance(): ExtensionChildWithSymbolicId = ExtensionChildWithSymbolicIdImpl(this)
  override fun newBuilderInstance(): ModifiableWorkspaceEntityBase<ExtensionChildWithSymbolicId, *> =
    ExtensionChildWithSymbolicIdImpl.Builder(null)

  override fun getMetadata(): EntityMetadata {
    return MetadataStorageImpl.getMetadataByTypeFqn("com.intellij.platform.workspace.storage.testEntities.entities.ExtensionChildWithSymbolicId") as EntityMetadata
  }

  override fun getEntityInterface(): Class<out WorkspaceEntity> {
    return ExtensionChildWithSymbolicId::class.java
  }

  override fun createDetachedEntity(parents: List<WorkspaceEntityBuilder<*>>): WorkspaceEntityBuilder<*> {
    return ExtensionChildWithSymbolicId(name, data, entitySource)
  }

  override fun equals(other: Any?): Boolean {
    if (other == null) return false
    if (this.javaClass != other.javaClass) return false
    other as ExtensionChildWithSymbolicIdData
    if (this.entitySource != other.entitySource) return false
    if (this.name != other.name) return false
    if (this.data != other.data) return false
    return true
  }

  override fun equalsIgnoringEntitySource(other: Any?): Boolean {
    if (other == null) return false
    if (this.javaClass != other.javaClass) return false
    other as ExtensionChildWithSymbolicIdData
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
