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
import com.intellij.platform.workspace.storage.instrumentation.EntityStorageInstrumentationApi
import com.intellij.platform.workspace.storage.metadata.model.EntityMetadata
import com.intellij.platform.workspace.storage.testEntities.entities.currentVersion.NullToNotNullEntity
import com.intellij.platform.workspace.storage.testEntities.entities.currentVersion.NullToNotNullEntityBuilder

@GeneratedCodeApiVersion(3)
@GeneratedCodeImplVersion(7)
@OptIn(WorkspaceEntityInternalApi::class)
internal class NullToNotNullEntityImpl(private val dataSource: NullToNotNullEntityData) : NullToNotNullEntity,
                                                                                          WorkspaceEntityBase(dataSource) {
  override val nullString: String
    get() {
      readField("nullString")
      return dataSource.nullString
    }
  override val notNullBoolean: Boolean
    get() {
      readField("notNullBoolean")
      return dataSource.notNullBoolean
    }
  override val notNullInt: Int
    get() {
      readField("notNullInt")
      return dataSource.notNullInt
    }
  override val entitySource: EntitySource
    get() {
      readField("entitySource")
      return dataSource.entitySource
    }

  internal class Builder(result: NullToNotNullEntityData?) :
    ModifiableWorkspaceEntityBase<NullToNotNullEntity, NullToNotNullEntityData>(result), NullToNotNullEntityBuilder {
    internal constructor() : this(NullToNotNullEntityData())

    override fun checkInitialization() {
      if (!getEntityData().isEntitySourceInitialized()) {
        error("Field WorkspaceEntity#entitySource should be initialized")
      }
      if (!getEntityData().isNullStringInitialized()) {
        error("Field NullToNotNullEntity#nullString should be initialized")
      }
    }

    override fun relabel(dataSource: WorkspaceEntity, parents: Set<WorkspaceEntity>?) {
      dataSource as NullToNotNullEntity
      if (this.entitySource != dataSource.entitySource) this.entitySource = dataSource.entitySource
      if (this.nullString != dataSource.nullString) this.nullString = dataSource.nullString
      if (this.notNullBoolean != dataSource.notNullBoolean) this.notNullBoolean = dataSource.notNullBoolean
      if (this.notNullInt != dataSource.notNullInt) this.notNullInt = dataSource.notNullInt
      updateChildToParentReferences(parents)
    }

    override var nullString: String
      get() = getEntityData().nullString
      set(value) {
        checkModificationAllowed()
        getEntityData(true).nullString = value
        addChangedProperty("nullString")
      }
    override var notNullBoolean: Boolean
      get() = getEntityData().notNullBoolean
      set(value) {
        checkModificationAllowed()
        getEntityData(true).notNullBoolean = value
        addChangedProperty("notNullBoolean")
      }
    override var notNullInt: Int
      get() = getEntityData().notNullInt
      set(value) {
        checkModificationAllowed()
        getEntityData(true).notNullInt = value
        addChangedProperty("notNullInt")
      }

    override fun getEntityClass(): Class<NullToNotNullEntity> = NullToNotNullEntity::class.java
  }
}

@OptIn(WorkspaceEntityInternalApi::class)
internal class NullToNotNullEntityData : WorkspaceEntityData<NullToNotNullEntity>() {
  lateinit var nullString: String
  var notNullBoolean: Boolean = false
  var notNullInt: Int = 0
  internal fun isNullStringInitialized(): Boolean = ::nullString.isInitialized
  override fun newInstance(): NullToNotNullEntity = NullToNotNullEntityImpl(this)
  override fun newBuilderInstance(): ModifiableWorkspaceEntityBase<NullToNotNullEntity, *> = NullToNotNullEntityImpl.Builder(null)
  override fun getMetadata(): EntityMetadata {
    return MetadataStorageImpl.getMetadataByTypeFqn("com.intellij.platform.workspace.storage.testEntities.entities.currentVersion.NullToNotNullEntity") as EntityMetadata
  }

  override fun getEntityInterface(): Class<out WorkspaceEntity> {
    return NullToNotNullEntity::class.java
  }

  override fun createDetachedEntity(parents: List<WorkspaceEntityBuilder<*>>): WorkspaceEntityBuilder<*> {
    return NullToNotNullEntity(nullString, notNullBoolean, notNullInt, entitySource)
  }

  override fun equals(other: Any?): Boolean {
    if (other == null) return false
    if (this.javaClass != other.javaClass) return false
    other as NullToNotNullEntityData
    if (this.entitySource != other.entitySource) return false
    if (this.nullString != other.nullString) return false
    if (this.notNullBoolean != other.notNullBoolean) return false
    if (this.notNullInt != other.notNullInt) return false
    return true
  }

  override fun equalsIgnoringEntitySource(other: Any?): Boolean {
    if (other == null) return false
    if (this.javaClass != other.javaClass) return false
    other as NullToNotNullEntityData
    if (this.nullString != other.nullString) return false
    if (this.notNullBoolean != other.notNullBoolean) return false
    if (this.notNullInt != other.notNullInt) return false
    return true
  }

  override fun hashCode(): Int {
    var result = entitySource.hashCode()
    result = 31 * result + nullString.hashCode()
    result = 31 * result + notNullBoolean.hashCode()
    result = 31 * result + notNullInt.hashCode()
    return result
  }

  override fun hashCodeIgnoringEntitySource(): Int {
    var result = javaClass.hashCode()
    result = 31 * result + nullString.hashCode()
    result = 31 * result + notNullBoolean.hashCode()
    result = 31 * result + notNullInt.hashCode()
    return result
  }
}
