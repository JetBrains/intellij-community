// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:OptIn(EntityStorageInstrumentationApi::class)

package com.intellij.platform.workspace.jps.entities.impl

import com.intellij.platform.workspace.jps.entities.ImportedProjectSdkEntity
import com.intellij.platform.workspace.jps.entities.ImportedProjectSdkEntityBuilder
import com.intellij.platform.workspace.jps.entities.SdkId
import com.intellij.platform.workspace.storage.EntitySource
import com.intellij.platform.workspace.storage.GeneratedCodeApiVersion
import com.intellij.platform.workspace.storage.GeneratedCodeImplVersion
import com.intellij.platform.workspace.storage.SymbolicEntityId
import com.intellij.platform.workspace.storage.WorkspaceEntity
import com.intellij.platform.workspace.storage.WorkspaceEntityBuilder
import com.intellij.platform.workspace.storage.WorkspaceEntityInternalApi
import com.intellij.platform.workspace.storage.impl.ModifiableWorkspaceEntityBase
import com.intellij.platform.workspace.storage.impl.SoftLinkable
import com.intellij.platform.workspace.storage.impl.WorkspaceEntityBase
import com.intellij.platform.workspace.storage.impl.WorkspaceEntityData
import com.intellij.platform.workspace.storage.impl.indices.WorkspaceMutableIndex
import com.intellij.platform.workspace.storage.instrumentation.EntityStorageInstrumentationApi
import com.intellij.platform.workspace.storage.metadata.model.EntityMetadata
import org.jetbrains.annotations.ApiStatus.Internal

@Internal
@GeneratedCodeApiVersion(3)
@GeneratedCodeImplVersion(7)
@OptIn(WorkspaceEntityInternalApi::class)
internal class ImportedProjectSdkEntityImpl(private val dataSource: ImportedProjectSdkEntityData) : ImportedProjectSdkEntity,
                                                                                                    WorkspaceEntityBase(dataSource) {
  override val sdk: SdkId
    get() {
      readField("sdk")
      return dataSource.sdk
    }
  override val entitySource: EntitySource
    get() {
      readField("entitySource")
      return dataSource.entitySource
    }

  internal class Builder(result: ImportedProjectSdkEntityData?) :
    ModifiableWorkspaceEntityBase<ImportedProjectSdkEntity, ImportedProjectSdkEntityData>(result), ImportedProjectSdkEntityBuilder {
    internal constructor() : this(ImportedProjectSdkEntityData())

    override fun checkInitialization() {
      if (!getEntityData().isEntitySourceInitialized()) {
        error("Field WorkspaceEntity#entitySource should be initialized")
      }
      if (!getEntityData().isSdkInitialized()) {
        error("Field ImportedProjectSdkEntity#sdk should be initialized")
      }
    }

    override fun relabel(dataSource: WorkspaceEntity, parents: Set<WorkspaceEntity>?) {
      dataSource as ImportedProjectSdkEntity
      if (this.entitySource != dataSource.entitySource) this.entitySource = dataSource.entitySource
      if (this.sdk != dataSource.sdk) this.sdk = dataSource.sdk
      updateChildToParentReferences(parents)
    }

    override var sdk: SdkId
      get() = getEntityData().sdk
      set(value) {
        checkModificationAllowed()
        getEntityData(true).sdk = value
        addChangedProperty("sdk")
      }

    override fun getEntityClass(): Class<ImportedProjectSdkEntity> = ImportedProjectSdkEntity::class.java
  }
}

@OptIn(WorkspaceEntityInternalApi::class)
internal class ImportedProjectSdkEntityData : WorkspaceEntityData<ImportedProjectSdkEntity>(), SoftLinkable {
  lateinit var sdk: SdkId
  internal fun isSdkInitialized(): Boolean = ::sdk.isInitialized
  override fun getLinks(): Set<SymbolicEntityId<*>> {
    val result = HashSet<SymbolicEntityId<*>>()
    result.add(sdk)
    return result
  }

  override fun index(index: WorkspaceMutableIndex<SymbolicEntityId<*>>) {
    index.index(this, sdk)
  }

  override fun updateLinksIndex(prev: Set<SymbolicEntityId<*>>, index: WorkspaceMutableIndex<SymbolicEntityId<*>>) {
    val mutablePreviousSet = HashSet(prev)
    val removedItem_sdk = mutablePreviousSet.remove(sdk)
    if (!removedItem_sdk) {
      index.index(this, sdk)
    }
    for (removed in mutablePreviousSet) {
      index.remove(this, removed)
    }
  }

  override fun updateLink(oldLink: SymbolicEntityId<*>, newLink: SymbolicEntityId<*>): Boolean {
    var changed = false
    val sdk_data = if (sdk == oldLink) {
      changed = true
      newLink as SdkId
    }
    else {
      null
    }
    if (sdk_data != null) {
      sdk = sdk_data
    }
    return changed
  }

  override fun newInstance(): ImportedProjectSdkEntity = ImportedProjectSdkEntityImpl(this)
  override fun newBuilderInstance(): ModifiableWorkspaceEntityBase<ImportedProjectSdkEntity, *> = ImportedProjectSdkEntityImpl.Builder(null)
  override fun getMetadata(): EntityMetadata {
    return MetadataStorageImpl.getMetadataByTypeFqn("com.intellij.platform.workspace.jps.entities.ImportedProjectSdkEntity") as EntityMetadata
  }

  override fun getEntityInterface(): Class<out WorkspaceEntity> {
    return ImportedProjectSdkEntity::class.java
  }

  override fun createDetachedEntity(parents: List<WorkspaceEntityBuilder<*>>): WorkspaceEntityBuilder<*> {
    return ImportedProjectSdkEntity(sdk, entitySource)
  }

  override fun equals(other: Any?): Boolean {
    if (other == null) return false
    if (this.javaClass != other.javaClass) return false
    other as ImportedProjectSdkEntityData
    if (this.entitySource != other.entitySource) return false
    if (this.sdk != other.sdk) return false
    return true
  }

  override fun equalsIgnoringEntitySource(other: Any?): Boolean {
    if (other == null) return false
    if (this.javaClass != other.javaClass) return false
    other as ImportedProjectSdkEntityData
    if (this.sdk != other.sdk) return false
    return true
  }

  override fun hashCode(): Int {
    var result = entitySource.hashCode()
    result = 31 * result + sdk.hashCode()
    return result
  }

  override fun hashCodeIgnoringEntitySource(): Int {
    var result = javaClass.hashCode()
    result = 31 * result + sdk.hashCode()
    return result
  }
}
