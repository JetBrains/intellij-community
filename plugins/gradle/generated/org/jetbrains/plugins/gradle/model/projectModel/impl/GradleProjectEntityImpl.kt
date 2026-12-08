// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:OptIn(EntityStorageInstrumentationApi::class)

package org.jetbrains.plugins.gradle.model.projectModel.impl

import com.intellij.platform.workspace.jps.entities.ModuleEntity
import com.intellij.platform.workspace.jps.entities.ModuleEntityBuilder
import com.intellij.platform.workspace.storage.ConnectionId
import com.intellij.platform.workspace.storage.EntitySource
import com.intellij.platform.workspace.storage.GeneratedCodeApiVersion
import com.intellij.platform.workspace.storage.GeneratedCodeImplVersion
import com.intellij.platform.workspace.storage.SymbolicEntityId
import com.intellij.platform.workspace.storage.WorkspaceEntity
import com.intellij.platform.workspace.storage.WorkspaceEntityBuilder
import com.intellij.platform.workspace.storage.WorkspaceEntityInternalApi
import com.intellij.platform.workspace.storage.impl.ModifiableWorkspaceEntityBase
import com.intellij.platform.workspace.storage.impl.SoftLinkable
import com.intellij.platform.workspace.storage.impl.WithDependentSymbolicId
import com.intellij.platform.workspace.storage.impl.WorkspaceEntityBase
import com.intellij.platform.workspace.storage.impl.WorkspaceEntityData
import com.intellij.platform.workspace.storage.impl.indices.WorkspaceMutableIndex
import com.intellij.platform.workspace.storage.instrumentation.EntityStorageInstrumentationApi
import com.intellij.platform.workspace.storage.metadata.model.EntityMetadata
import com.intellij.platform.workspace.storage.url.VirtualFileUrl
import org.jetbrains.plugins.gradle.model.projectModel.GradleBuildEntity
import org.jetbrains.plugins.gradle.model.projectModel.GradleBuildEntityBuilder
import org.jetbrains.plugins.gradle.model.projectModel.GradleBuildEntityId
import org.jetbrains.plugins.gradle.model.projectModel.GradleProjectEntity
import org.jetbrains.plugins.gradle.model.projectModel.GradleProjectEntityBuilder
import org.jetbrains.plugins.gradle.model.projectModel.GradleProjectEntityId

@GeneratedCodeApiVersion(3)
@GeneratedCodeImplVersion(7)
@OptIn(WorkspaceEntityInternalApi::class)
internal class GradleProjectEntityImpl(private val dataSource: GradleProjectEntityData) : GradleProjectEntity,
                                                                                          WorkspaceEntityBase(dataSource) {
  internal companion object {
    internal val BUILD_CONNECTION_ID: ConnectionId =
      ConnectionId.create(GradleBuildEntity::class.java, GradleProjectEntity::class.java, ConnectionId.ConnectionType.ONE_TO_MANY, false)
    internal val MODULE_CONNECTION_ID: ConnectionId =
      ConnectionId.create(GradleProjectEntity::class.java, ModuleEntity::class.java, ConnectionId.ConnectionType.ONE_TO_ONE, true)
    private val connections = listOf<ConnectionId>(BUILD_CONNECTION_ID, MODULE_CONNECTION_ID)
    internal val CONNECTIONS_IN_SYMBOLIC_ID: Set<ConnectionId> = setOf(BUILD_CONNECTION_ID)
  }

  override val symbolicId: GradleProjectEntityId = GradleProjectEntityId(dataSource.buildSymbolicId_Synthetic, dataSource.identityPath)
  override val build: GradleBuildEntity
    get() = getParent(BUILD_CONNECTION_ID) ?: error("Parent build not found for GradleProjectEntity")
  override val name: String
    get() {
      readField("name")
      return dataSource.name
    }
  override val path: String
    get() {
      readField("path")
      return dataSource.path
    }
  override val identityPath: String
    get() {
      readField("identityPath")
      return dataSource.identityPath
    }
  override val url: VirtualFileUrl
    get() {
      readField("url")
      return dataSource.url
    }
  override val linkedProjectId: String
    get() {
      readField("linkedProjectId")
      return dataSource.linkedProjectId
    }
  override val module: ModuleEntity?
    get() = getChild(MODULE_CONNECTION_ID)
  override val entitySource: EntitySource
    get() {
      readField("entitySource")
      return dataSource.entitySource
    }

  override fun connectionIdList(): List<ConnectionId> {
    return connections
  }

  internal class Builder(result: GradleProjectEntityData?) :
    ModifiableWorkspaceEntityBase<GradleProjectEntity, GradleProjectEntityData>(result), GradleProjectEntityBuilder {
    internal constructor() : this(GradleProjectEntityData())

    override fun checkInitialization() {
      if (!getEntityData().isEntitySourceInitialized()) {
        error("Field WorkspaceEntity#entitySource should be initialized")
      }
      if (getParent(BUILD_CONNECTION_ID) == null) {
        error("Field GradleProjectEntity#build should be initialized")
      }
      if (!getEntityData().isNameInitialized()) {
        error("Field GradleProjectEntity#name should be initialized")
      }
      if (!getEntityData().isPathInitialized()) {
        error("Field GradleProjectEntity#path should be initialized")
      }
      if (!getEntityData().isIdentityPathInitialized()) {
        error("Field GradleProjectEntity#identityPath should be initialized")
      }
      if (!getEntityData().isUrlInitialized()) {
        error("Field GradleProjectEntity#url should be initialized")
      }
      if (!getEntityData().isLinkedProjectIdInitialized()) {
        error("Field GradleProjectEntity#linkedProjectId should be initialized")
      }
      if (!getEntityData().isBuildSymbolicId_SyntheticInitialized()) {
        error("Field GradleProjectEntity#build should be initialized")
      }
    }

    override fun connectionIdList(): List<ConnectionId> {
      return connections
    }

    override fun relabel(dataSource: WorkspaceEntity, parents: Set<WorkspaceEntity>?) {
      dataSource as GradleProjectEntity
      if (this.entitySource != dataSource.entitySource) this.entitySource = dataSource.entitySource
      if (this.name != dataSource.name) this.name = dataSource.name
      if (this.path != dataSource.path) this.path = dataSource.path
      if (this.identityPath != dataSource.identityPath) this.identityPath = dataSource.identityPath
      if (this.url != dataSource.url) this.url = dataSource.url
      if (this.linkedProjectId != dataSource.linkedProjectId) this.linkedProjectId = dataSource.linkedProjectId
      updateChildToParentReferences(parents)
    }

    override var build: GradleBuildEntityBuilder
      get() = getParent(BUILD_CONNECTION_ID) as? GradleBuildEntityBuilder ?: error("build is null for GradleProjectEntity")
      set(value) {
        changeParentOfMany(value, BUILD_CONNECTION_ID)
        propertyChanged()
      }
    override var name: String
      get() = getEntityData().name
      set(value) {
        checkModificationAllowed()
        getEntityData(true).name = value
        propertyChanged()
      }
    override var path: String
      get() = getEntityData().path
      set(value) {
        checkModificationAllowed()
        getEntityData(true).path = value
        propertyChanged()
      }
    override var identityPath: String
      get() = getEntityData().identityPath
      set(value) {
        checkModificationAllowed()
        getEntityData(true).identityPath = value
        propertyChanged()
      }
    override var url: VirtualFileUrl
      get() = getEntityData().url
      set(value) {
        checkModificationAllowed()
        getEntityData(true).url = value
        propertyChanged()
      }
    override var linkedProjectId: String
      get() = getEntityData().linkedProjectId
      set(value) {
        checkModificationAllowed()
        getEntityData(true).linkedProjectId = value
        propertyChanged()
      }
    override var module: ModuleEntityBuilder?
      get() = getChild(MODULE_CONNECTION_ID) as? ModuleEntityBuilder?
      set(value) {
        changeChild(value, MODULE_CONNECTION_ID)
        propertyChanged()
      }

    override fun getEntityClass(): Class<GradleProjectEntity> = GradleProjectEntity::class.java
    override fun calculateSymbolicId() {
      val _buildAsBase = build as ModifiableWorkspaceEntityBase<*, *>
      _buildAsBase.calculateSymbolicId()
      getEntityData(true).buildSymbolicId_Synthetic = build.symbolicId
    }
  }
}

@OptIn(WorkspaceEntityInternalApi::class)
internal class GradleProjectEntityData : WorkspaceEntityData<GradleProjectEntity>(), SoftLinkable, WithDependentSymbolicId {
  lateinit var name: String
  lateinit var path: String
  lateinit var identityPath: String
  lateinit var url: VirtualFileUrl
  lateinit var linkedProjectId: String
  lateinit var buildSymbolicId_Synthetic: GradleBuildEntityId
  internal fun isNameInitialized(): Boolean = ::name.isInitialized
  internal fun isPathInitialized(): Boolean = ::path.isInitialized
  internal fun isIdentityPathInitialized(): Boolean = ::identityPath.isInitialized
  internal fun isUrlInitialized(): Boolean = ::url.isInitialized
  internal fun isLinkedProjectIdInitialized(): Boolean = ::linkedProjectId.isInitialized
  internal fun isBuildSymbolicId_SyntheticInitialized(): Boolean = ::buildSymbolicId_Synthetic.isInitialized
  override fun updateParentSymbolicId(connectionId: ConnectionId, parentId: SymbolicEntityId<*>): Boolean {
    if (connectionId != GradleProjectEntityImpl.BUILD_CONNECTION_ID || buildSymbolicId_Synthetic == parentId) {
      return false
    }
    buildSymbolicId_Synthetic = parentId as GradleBuildEntityId
    return true
  }

  override fun connectionsInSymbolicId(): Set<ConnectionId> {
    return GradleProjectEntityImpl.CONNECTIONS_IN_SYMBOLIC_ID
  }

  override fun getLinks(): Set<SymbolicEntityId<*>> {
    val result = HashSet<SymbolicEntityId<*>>()
    result.add(buildSymbolicId_Synthetic)
    return result
  }

  override fun index(index: WorkspaceMutableIndex<SymbolicEntityId<*>>) {
    index.index(this, buildSymbolicId_Synthetic)
  }

  override fun updateLinksIndex(prev: Set<SymbolicEntityId<*>>, index: WorkspaceMutableIndex<SymbolicEntityId<*>>) {
    val mutablePreviousSet = HashSet(prev)
    val removedItem_buildSymbolicId_Synthetic = mutablePreviousSet.remove(buildSymbolicId_Synthetic)
    if (!removedItem_buildSymbolicId_Synthetic) {
      index.index(this, buildSymbolicId_Synthetic)
    }
    for (removed in mutablePreviousSet) {
      index.remove(this, removed)
    }
  }

  override fun updateLink(oldLink: SymbolicEntityId<*>, newLink: SymbolicEntityId<*>): Boolean {
    var changed = false
    val buildSymbolicId_Synthetic_data = if (buildSymbolicId_Synthetic == oldLink) {
      changed = true
      newLink as GradleBuildEntityId
    }
    else {
      null
    }
    if (buildSymbolicId_Synthetic_data != null) {
      buildSymbolicId_Synthetic = buildSymbolicId_Synthetic_data
    }
    return changed
  }

  override fun newInstance(): GradleProjectEntity = GradleProjectEntityImpl(this)
  override fun newBuilderInstance(): ModifiableWorkspaceEntityBase<GradleProjectEntity, *> = GradleProjectEntityImpl.Builder(null)
  override fun getMetadata(): EntityMetadata {
    return MetadataStorageImpl.getMetadataByTypeFqn("org.jetbrains.plugins.gradle.model.projectModel.GradleProjectEntity") as EntityMetadata
  }

  override fun getEntityInterface(): Class<out WorkspaceEntity> {
    return GradleProjectEntity::class.java
  }

  override fun createDetachedEntity(parents: List<WorkspaceEntityBuilder<*>>): WorkspaceEntityBuilder<*> {
    return GradleProjectEntity(name, path, identityPath, url, linkedProjectId, entitySource) {
      parents.filterIsInstance<GradleBuildEntityBuilder>().singleOrNull()?.let { this.build = it }
    }
  }

  override fun getRequiredParents(): List<Class<out WorkspaceEntity>> {
    val res = mutableListOf<Class<out WorkspaceEntity>>()
    res.add(GradleBuildEntity::class.java)
    return res
  }

  override fun equals(other: Any?): Boolean {
    if (other == null) return false
    if (this.javaClass != other.javaClass) return false
    other as GradleProjectEntityData
    if (this.entitySource != other.entitySource) return false
    if (this.name != other.name) return false
    if (this.path != other.path) return false
    if (this.identityPath != other.identityPath) return false
    if (this.url != other.url) return false
    if (this.linkedProjectId != other.linkedProjectId) return false
    if (this.buildSymbolicId_Synthetic != other.buildSymbolicId_Synthetic) return false
    return true
  }

  override fun equalsIgnoringEntitySource(other: Any?): Boolean {
    if (other == null) return false
    if (this.javaClass != other.javaClass) return false
    other as GradleProjectEntityData
    if (this.name != other.name) return false
    if (this.path != other.path) return false
    if (this.identityPath != other.identityPath) return false
    if (this.url != other.url) return false
    if (this.linkedProjectId != other.linkedProjectId) return false
    if (this.buildSymbolicId_Synthetic != other.buildSymbolicId_Synthetic) return false
    return true
  }

  override fun hashCode(): Int {
    var result = entitySource.hashCode()
    result = 31 * result + name.hashCode()
    result = 31 * result + path.hashCode()
    result = 31 * result + identityPath.hashCode()
    result = 31 * result + url.hashCode()
    result = 31 * result + linkedProjectId.hashCode()
    return result
  }

  override fun hashCodeIgnoringEntitySource(): Int {
    var result = javaClass.hashCode()
    result = 31 * result + name.hashCode()
    result = 31 * result + path.hashCode()
    result = 31 * result + identityPath.hashCode()
    result = 31 * result + url.hashCode()
    result = 31 * result + linkedProjectId.hashCode()
    return result
  }
}
