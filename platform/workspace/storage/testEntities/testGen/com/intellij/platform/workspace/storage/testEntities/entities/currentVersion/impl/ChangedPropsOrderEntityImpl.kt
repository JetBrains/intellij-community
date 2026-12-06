// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:OptIn(EntityStorageInstrumentationApi::class)

package com.intellij.platform.workspace.storage.testEntities.entities.currentVersion.impl

import com.intellij.platform.workspace.storage.EntitySource
import com.intellij.platform.workspace.storage.GeneratedCodeApiVersion
import com.intellij.platform.workspace.storage.GeneratedCodeImplVersion
import com.intellij.platform.workspace.storage.WorkspaceEntity
import com.intellij.platform.workspace.storage.WorkspaceEntityBuilder
import com.intellij.platform.workspace.storage.WorkspaceEntityInternalApi
import com.intellij.platform.workspace.storage.impl.ModifiableWorkspaceEntityBase
import com.intellij.platform.workspace.storage.impl.WorkspaceEntityBase
import com.intellij.platform.workspace.storage.impl.WorkspaceEntityData
import com.intellij.platform.workspace.storage.impl.containers.MutableWorkspaceList
import com.intellij.platform.workspace.storage.impl.containers.toMutableWorkspaceList
import com.intellij.platform.workspace.storage.instrumentation.EntityStorageInstrumentationApi
import com.intellij.platform.workspace.storage.metadata.model.EntityMetadata
import com.intellij.platform.workspace.storage.testEntities.entities.currentVersion.ChangedPropsOrderDataClass
import com.intellij.platform.workspace.storage.testEntities.entities.currentVersion.ChangedPropsOrderEntity
import com.intellij.platform.workspace.storage.testEntities.entities.currentVersion.ChangedPropsOrderEntityBuilder

@GeneratedCodeApiVersion(3)
@GeneratedCodeImplVersion(7)
@OptIn(WorkspaceEntityInternalApi::class)
internal class ChangedPropsOrderEntityImpl(private val dataSource: ChangedPropsOrderEntityData) : ChangedPropsOrderEntity,
                                                                                                  WorkspaceEntityBase(dataSource) {
  override val version: Int
    get() {
      readField("version")
      return dataSource.version
    }
  override val string: String
    get() {
      readField("string")
      return dataSource.string
    }
  override val data: ChangedPropsOrderDataClass
    get() {
      readField("data")
      return dataSource.data
    }
  override val list: List<Set<Int>>
    get() {
      readField("list")
      return dataSource.list
    }
  override val entitySource: EntitySource
    get() {
      readField("entitySource")
      return dataSource.entitySource
    }

  internal class Builder(result: ChangedPropsOrderEntityData?) :
    ModifiableWorkspaceEntityBase<ChangedPropsOrderEntity, ChangedPropsOrderEntityData>(result), ChangedPropsOrderEntityBuilder {
    internal constructor() : this(ChangedPropsOrderEntityData())

    override fun checkInitialization() {
      if (!getEntityData().isEntitySourceInitialized()) {
        error("Field WorkspaceEntity#entitySource should be initialized")
      }
      if (!getEntityData().isStringInitialized()) {
        error("Field ChangedPropsOrderEntity#string should be initialized")
      }
      if (!getEntityData().isDataInitialized()) {
        error("Field ChangedPropsOrderEntity#data should be initialized")
      }
      if (!getEntityData().isListInitialized()) {
        error("Field ChangedPropsOrderEntity#list should be initialized")
      }
    }

    override fun afterModification() {
      val collection_list = getEntityData().list
      if (collection_list is MutableWorkspaceList<*>) {
        collection_list.cleanModificationUpdateAction()
      }
    }

    override fun relabel(dataSource: WorkspaceEntity, parents: Set<WorkspaceEntity>?) {
      dataSource as ChangedPropsOrderEntity
      if (this.entitySource != dataSource.entitySource) this.entitySource = dataSource.entitySource
      if (this.version != dataSource.version) this.version = dataSource.version
      if (this.string != dataSource.string) this.string = dataSource.string
      if (this.data != dataSource.data) this.data = dataSource.data
      if (this.list != dataSource.list) this.list = dataSource.list.toMutableList()
      updateChildToParentReferences(parents)
    }

    override var version: Int
      get() = getEntityData().version
      set(value) {
        checkModificationAllowed()
        getEntityData(true).version = value
        addChangedProperty("version")
      }
    override var string: String
      get() = getEntityData().string
      set(value) {
        checkModificationAllowed()
        getEntityData(true).string = value
        addChangedProperty("string")
      }
    override var data: ChangedPropsOrderDataClass
      get() = getEntityData().data
      set(value) {
        checkModificationAllowed()
        getEntityData(true).data = value
        addChangedProperty("data")
      }
    private val listUpdater: (value: List<Set<Int>>) -> Unit = { value ->
      addChangedProperty("list")
    }
    override var list: MutableList<Set<Int>>
      get() {
        val collection_list = getEntityData().list
        if (collection_list !is MutableWorkspaceList) return collection_list
        if (outOfDiffOrModifiable()) {
          collection_list.setModificationUpdateAction(listUpdater)
        }
        else {
          collection_list.cleanModificationUpdateAction()
        }
        return collection_list
      }
      set(value) {
        checkModificationAllowed()
        getEntityData(true).list = value
        listUpdater.invoke(value)
      }

    override fun getEntityClass(): Class<ChangedPropsOrderEntity> = ChangedPropsOrderEntity::class.java
  }
}

@OptIn(WorkspaceEntityInternalApi::class)
internal class ChangedPropsOrderEntityData : WorkspaceEntityData<ChangedPropsOrderEntity>() {
  var version: Int = 0
  lateinit var string: String
  lateinit var data: ChangedPropsOrderDataClass
  lateinit var list: MutableList<Set<Int>>
  internal fun isStringInitialized(): Boolean = ::string.isInitialized
  internal fun isDataInitialized(): Boolean = ::data.isInitialized
  internal fun isListInitialized(): Boolean = ::list.isInitialized
  override fun newInstance(): ChangedPropsOrderEntity = ChangedPropsOrderEntityImpl(this)
  override fun newBuilderInstance(): ModifiableWorkspaceEntityBase<ChangedPropsOrderEntity, *> = ChangedPropsOrderEntityImpl.Builder(null)
  override fun getMetadata(): EntityMetadata {
    return MetadataStorageImpl.getMetadataByTypeFqn("com.intellij.platform.workspace.storage.testEntities.entities.currentVersion.ChangedPropsOrderEntity") as EntityMetadata
  }

  override fun clone(): ChangedPropsOrderEntityData {
    val clonedEntity = super.clone()
    clonedEntity as ChangedPropsOrderEntityData
    clonedEntity.list = clonedEntity.list.toMutableWorkspaceList()
    return clonedEntity
  }

  override fun getEntityInterface(): Class<out WorkspaceEntity> {
    return ChangedPropsOrderEntity::class.java
  }

  override fun createDetachedEntity(parents: List<WorkspaceEntityBuilder<*>>): WorkspaceEntityBuilder<*> {
    return ChangedPropsOrderEntity(version, string, data, list, entitySource)
  }

  override fun equals(other: Any?): Boolean {
    if (other == null) return false
    if (this.javaClass != other.javaClass) return false
    other as ChangedPropsOrderEntityData
    if (this.entitySource != other.entitySource) return false
    if (this.version != other.version) return false
    if (this.string != other.string) return false
    if (this.data != other.data) return false
    if (this.list != other.list) return false
    return true
  }

  override fun equalsIgnoringEntitySource(other: Any?): Boolean {
    if (other == null) return false
    if (this.javaClass != other.javaClass) return false
    other as ChangedPropsOrderEntityData
    if (this.version != other.version) return false
    if (this.string != other.string) return false
    if (this.data != other.data) return false
    if (this.list != other.list) return false
    return true
  }

  override fun hashCode(): Int {
    var result = entitySource.hashCode()
    result = 31 * result + version.hashCode()
    result = 31 * result + string.hashCode()
    result = 31 * result + data.hashCode()
    result = 31 * result + list.hashCode()
    return result
  }

  override fun hashCodeIgnoringEntitySource(): Int {
    var result = javaClass.hashCode()
    result = 31 * result + version.hashCode()
    result = 31 * result + string.hashCode()
    result = 31 * result + data.hashCode()
    result = 31 * result + list.hashCode()
    return result
  }
}
