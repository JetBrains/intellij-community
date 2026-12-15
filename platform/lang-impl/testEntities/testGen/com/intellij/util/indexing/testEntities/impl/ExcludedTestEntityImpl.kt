// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:OptIn(EntityStorageInstrumentationApi::class)

package com.intellij.util.indexing.testEntities.impl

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
import com.intellij.platform.workspace.storage.url.VirtualFileUrl
import com.intellij.util.indexing.testEntities.ExcludedTestEntity
import com.intellij.util.indexing.testEntities.ExcludedTestEntityBuilder

@GeneratedCodeApiVersion(3)
@GeneratedCodeImplVersion(7)
@OptIn(WorkspaceEntityInternalApi::class)
internal class ExcludedTestEntityImpl(private val dataSource: ExcludedTestEntityData) : ExcludedTestEntity,
                                                                                        WorkspaceEntityBase(dataSource) {
  override val root: VirtualFileUrl
    get() {
      readField("root")
      return dataSource.root
    }
  override val entitySource: EntitySource
    get() {
      readField("entitySource")
      return dataSource.entitySource
    }

  internal class Builder(result: ExcludedTestEntityData?) :
    ModifiableWorkspaceEntityBase<ExcludedTestEntity, ExcludedTestEntityData>(result), ExcludedTestEntityBuilder {
    internal constructor() : this(ExcludedTestEntityData())

    override fun checkInitialization() {
      if (!getEntityData().isEntitySourceInitialized()) {
        error("Field WorkspaceEntity#entitySource should be initialized")
      }
      if (!getEntityData().isRootInitialized()) {
        error("Field ExcludedTestEntity#root should be initialized")
      }
    }

    override fun relabel(dataSource: WorkspaceEntity, parents: Set<WorkspaceEntity>?) {
      dataSource as ExcludedTestEntity
      if (this.entitySource != dataSource.entitySource) this.entitySource = dataSource.entitySource
      if (this.root != dataSource.root) this.root = dataSource.root
      updateChildToParentReferences(parents)
    }

    override fun collectVirtualFileUrls(): Set<VirtualFileUrl> {
      return setOf(this.root)
    }

    override var root: VirtualFileUrl
      get() = getEntityData().root
      set(value) {
        checkModificationAllowed()
        getEntityData(true).root = value
        addChangedProperty("root")
        if (inDiff()) {
          index(this, collectVirtualFileUrls())
        }
      }

    override fun getEntityClass(): Class<ExcludedTestEntity> = ExcludedTestEntity::class.java
  }
}

@OptIn(WorkspaceEntityInternalApi::class)
internal class ExcludedTestEntityData : WorkspaceEntityData<ExcludedTestEntity>() {
  lateinit var root: VirtualFileUrl
  internal fun isRootInitialized(): Boolean = ::root.isInitialized
  override fun newInstance(): ExcludedTestEntity = ExcludedTestEntityImpl(this)
  override fun newBuilderInstance(): ModifiableWorkspaceEntityBase<ExcludedTestEntity, *> = ExcludedTestEntityImpl.Builder(null)
  override fun getMetadata(): EntityMetadata {
    return MetadataStorageImpl.getMetadataByTypeFqn("com.intellij.util.indexing.testEntities.ExcludedTestEntity") as EntityMetadata
  }

  override fun getEntityInterface(): Class<out WorkspaceEntity> {
    return ExcludedTestEntity::class.java
  }

  override fun createDetachedEntity(parents: List<WorkspaceEntityBuilder<*>>): WorkspaceEntityBuilder<*> {
    return ExcludedTestEntity(root, entitySource)
  }

  override fun equals(other: Any?): Boolean {
    if (other == null) return false
    if (this.javaClass != other.javaClass) return false
    other as ExcludedTestEntityData
    if (this.entitySource != other.entitySource) return false
    if (this.root != other.root) return false
    return true
  }

  override fun equalsIgnoringEntitySource(other: Any?): Boolean {
    if (other == null) return false
    if (this.javaClass != other.javaClass) return false
    other as ExcludedTestEntityData
    if (this.root != other.root) return false
    return true
  }

  override fun hashCode(): Int {
    var result = entitySource.hashCode()
    result = 31 * result + root.hashCode()
    return result
  }

  override fun hashCodeIgnoringEntitySource(): Int {
    var result = javaClass.hashCode()
    result = 31 * result + root.hashCode()
    return result
  }
}
