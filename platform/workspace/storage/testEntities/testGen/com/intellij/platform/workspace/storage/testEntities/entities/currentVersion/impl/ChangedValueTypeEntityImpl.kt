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
import com.intellij.platform.workspace.storage.testEntities.entities.currentVersion.ChangedValueTypeEntity
import com.intellij.platform.workspace.storage.testEntities.entities.currentVersion.ChangedValueTypeEntityBuilder

@GeneratedCodeApiVersion(3)
@GeneratedCodeImplVersion(7)
@OptIn(WorkspaceEntityInternalApi::class)
internal class ChangedValueTypeEntityImpl(private val dataSource: ChangedValueTypeEntityData) : ChangedValueTypeEntity,
                                                                                                WorkspaceEntityBase(dataSource) {
  override val type: String
    get() {
      readField("type")
      return dataSource.type
    }
  override val someKey: String
    get() {
      readField("someKey")
      return dataSource.someKey
    }
  override val text: List<String>
    get() {
      readField("text")
      return dataSource.text
    }
  override val entitySource: EntitySource
    get() {
      readField("entitySource")
      return dataSource.entitySource
    }

  internal class Builder(result: ChangedValueTypeEntityData?) :
    ModifiableWorkspaceEntityBase<ChangedValueTypeEntity, ChangedValueTypeEntityData>(result), ChangedValueTypeEntityBuilder {
    internal constructor() : this(ChangedValueTypeEntityData())

    override fun checkInitialization() {
      if (!getEntityData().isEntitySourceInitialized()) {
        error("Field WorkspaceEntity#entitySource should be initialized")
      }
      if (!getEntityData().isTypeInitialized()) {
        error("Field ChangedValueTypeEntity#type should be initialized")
      }
      if (!getEntityData().isSomeKeyInitialized()) {
        error("Field ChangedValueTypeEntity#someKey should be initialized")
      }
      if (!getEntityData().isTextInitialized()) {
        error("Field ChangedValueTypeEntity#text should be initialized")
      }
    }

    override fun afterModification() {
      super.afterModification()
      val collection_text = getEntityData().text
      if (collection_text is MutableWorkspaceList<*>) {
        collection_text.cleanModificationUpdateAction()
      }
    }

    override fun relabel(dataSource: WorkspaceEntity, parents: Set<WorkspaceEntity>?) {
      dataSource as ChangedValueTypeEntity
      if (this.entitySource != dataSource.entitySource) this.entitySource = dataSource.entitySource
      if (this.type != dataSource.type) this.type = dataSource.type
      if (this.someKey != dataSource.someKey) this.someKey = dataSource.someKey
      if (this.text != dataSource.text) this.text = dataSource.text.toMutableList()
      updateChildToParentReferences(parents)
    }

    override var type: String
      get() = getEntityData().type
      set(value) {
        checkModificationAllowed()
        getEntityData(true).type = value
        propertyChanged()
      }
    override var someKey: String
      get() = getEntityData().someKey
      set(value) {
        checkModificationAllowed()
        getEntityData(true).someKey = value
        propertyChanged()
      }
    private val textUpdater: (value: List<String>) -> Unit = { value ->
      propertyChanged()
    }
    override var text: MutableList<String>
      get() {
        val collection_text = getEntityData().text
        if (collection_text !is MutableWorkspaceList) return collection_text
        if (outOfDiffOrModifiable()) {
          collection_text.setModificationUpdateAction(textUpdater)
        }
        else {
          collection_text.cleanModificationUpdateAction()
        }
        return collection_text
      }
      set(value) {
        checkModificationAllowed()
        getEntityData(true).text = value
        textUpdater.invoke(value)
      }

    override fun getEntityClass(): Class<ChangedValueTypeEntity> = ChangedValueTypeEntity::class.java
  }
}

@OptIn(WorkspaceEntityInternalApi::class)
internal class ChangedValueTypeEntityData : WorkspaceEntityData<ChangedValueTypeEntity>() {
  lateinit var type: String
  lateinit var someKey: String
  lateinit var text: MutableList<String>
  internal fun isTypeInitialized(): Boolean = ::type.isInitialized
  internal fun isSomeKeyInitialized(): Boolean = ::someKey.isInitialized
  internal fun isTextInitialized(): Boolean = ::text.isInitialized
  override fun newInstance(): ChangedValueTypeEntity = ChangedValueTypeEntityImpl(this)
  override fun newBuilderInstance(): ModifiableWorkspaceEntityBase<ChangedValueTypeEntity, *> = ChangedValueTypeEntityImpl.Builder(null)
  override fun getMetadata(): EntityMetadata {
    return MetadataStorageImpl.getMetadataByTypeFqn("com.intellij.platform.workspace.storage.testEntities.entities.currentVersion.ChangedValueTypeEntity") as EntityMetadata
  }

  override fun clone(): ChangedValueTypeEntityData {
    val clonedEntity = super.clone()
    clonedEntity as ChangedValueTypeEntityData
    clonedEntity.text = clonedEntity.text.toMutableWorkspaceList()
    return clonedEntity
  }

  override fun getEntityInterface(): Class<out WorkspaceEntity> {
    return ChangedValueTypeEntity::class.java
  }

  override fun createDetachedEntity(parents: List<WorkspaceEntityBuilder<*>>): WorkspaceEntityBuilder<*> {
    return ChangedValueTypeEntity(type, someKey, text, entitySource)
  }

  override fun equals(other: Any?): Boolean {
    if (other == null) return false
    if (this.javaClass != other.javaClass) return false
    other as ChangedValueTypeEntityData
    if (this.entitySource != other.entitySource) return false
    if (this.type != other.type) return false
    if (this.someKey != other.someKey) return false
    if (this.text != other.text) return false
    return true
  }

  override fun equalsIgnoringEntitySource(other: Any?): Boolean {
    if (other == null) return false
    if (this.javaClass != other.javaClass) return false
    other as ChangedValueTypeEntityData
    if (this.type != other.type) return false
    if (this.someKey != other.someKey) return false
    if (this.text != other.text) return false
    return true
  }

  override fun hashCode(): Int {
    var result = entitySource.hashCode()
    result = 31 * result + type.hashCode()
    result = 31 * result + someKey.hashCode()
    result = 31 * result + text.hashCode()
    return result
  }

  override fun hashCodeIgnoringEntitySource(): Int {
    var result = javaClass.hashCode()
    result = 31 * result + type.hashCode()
    result = 31 * result + someKey.hashCode()
    result = 31 * result + text.hashCode()
    return result
  }
}
