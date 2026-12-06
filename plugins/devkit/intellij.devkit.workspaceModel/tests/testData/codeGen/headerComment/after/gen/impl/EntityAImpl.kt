// THIS COMMENT SHOULD BE PRESENT IN gen/EntityAModifications.kt; gen/impl/EntityAImpl.kt; gen/impl/MetadataStorage.kt
// BOTH LINES
@file:OptIn(EntityStorageInstrumentationApi::class)

package com.intellij.workspaceModel.test.api.impl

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
import com.intellij.workspaceModel.test.api.EntityA
import com.intellij.workspaceModel.test.api.EntityABuilder

@GeneratedCodeApiVersion(3)
@GeneratedCodeImplVersion(7)
@OptIn(WorkspaceEntityInternalApi::class)
internal class EntityAImpl(private val dataSource: EntityAData) : EntityA, WorkspaceEntityBase(dataSource) {
    override val nameA: String
        get() {
            readField("nameA")
            return dataSource.nameA
        }
    override val entitySource: EntitySource
        get() {
            readField("entitySource")
            return dataSource.entitySource
        }

    internal class Builder(result: EntityAData?) : ModifiableWorkspaceEntityBase<EntityA, EntityAData>(result),
        EntityABuilder {
        internal constructor() : this(EntityAData())

        override fun checkInitialization() {
            if (!getEntityData().isEntitySourceInitialized()) {
                error("Field WorkspaceEntity#entitySource should be initialized")
            }
            if (!getEntityData().isNameAInitialized()) {
                error("Field EntityA#nameA should be initialized")
            }
        }

        override fun relabel(dataSource: WorkspaceEntity, parents: Set<WorkspaceEntity>?) {
            dataSource as EntityA
            if (this.entitySource != dataSource.entitySource) this.entitySource = dataSource.entitySource
            if (this.nameA != dataSource.nameA) this.nameA = dataSource.nameA
            updateChildToParentReferences(parents)
        }

        override var nameA: String
            get() = getEntityData().nameA
            set(value) {
                checkModificationAllowed()
                getEntityData(true).nameA = value
                addChangedProperty("nameA")
            }

        override fun getEntityClass(): Class<EntityA> = EntityA::class.java
    }
}

@OptIn(WorkspaceEntityInternalApi::class)
internal class EntityAData : WorkspaceEntityData<EntityA>() {
    lateinit var nameA: String
    internal fun isNameAInitialized(): Boolean = ::nameA.isInitialized
    override fun newInstance(): EntityA = EntityAImpl(this)
    override fun newBuilderInstance(): ModifiableWorkspaceEntityBase<EntityA, *> = EntityAImpl.Builder(null)
    override fun getMetadata(): EntityMetadata {
        return MetadataStorageImpl.getMetadataByTypeFqn("com.intellij.workspaceModel.test.api.EntityA") as EntityMetadata
    }

    override fun getEntityInterface(): Class<out WorkspaceEntity> {
        return EntityA::class.java
    }

    override fun createDetachedEntity(parents: List<WorkspaceEntityBuilder<*>>): WorkspaceEntityBuilder<*> {
        return EntityA(nameA, entitySource)
    }

    override fun equals(other: Any?): Boolean {
        if (other == null) return false
        if (this.javaClass != other.javaClass) return false
        other as EntityAData
        if (this.entitySource != other.entitySource) return false
        if (this.nameA != other.nameA) return false
        return true
    }

    override fun equalsIgnoringEntitySource(other: Any?): Boolean {
        if (other == null) return false
        if (this.javaClass != other.javaClass) return false
        other as EntityAData
        if (this.nameA != other.nameA) return false
        return true
    }

    override fun hashCode(): Int {
        var result = entitySource.hashCode()
        result = 31 * result + nameA.hashCode()
        return result
    }

    override fun hashCodeIgnoringEntitySource(): Int {
        var result = javaClass.hashCode()
        result = 31 * result + nameA.hashCode()
        return result
    }
}
