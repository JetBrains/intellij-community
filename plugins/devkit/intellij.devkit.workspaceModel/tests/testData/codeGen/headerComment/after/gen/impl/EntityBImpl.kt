// THIS COMMENT SHOULD BE PRESENT IN gen/EntityBModifications.kt; gen/impl/EntityBImpl.kt;
// NOT IN gen/impl/MetadataStorage.kt
// ALL THREE LINES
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
import com.intellij.workspaceModel.test.api.EntityB
import com.intellij.workspaceModel.test.api.EntityBBuilder

@GeneratedCodeApiVersion(3)
@GeneratedCodeImplVersion(7)
@OptIn(WorkspaceEntityInternalApi::class)
internal class EntityBImpl(private val dataSource: EntityBData) : EntityB, WorkspaceEntityBase(dataSource) {
    override val nameB: String
        get() {
            readField("nameB")
            return dataSource.nameB
        }
    override val entitySource: EntitySource
        get() {
            readField("entitySource")
            return dataSource.entitySource
        }

    internal class Builder(result: EntityBData?) : ModifiableWorkspaceEntityBase<EntityB, EntityBData>(result),
        EntityBBuilder {
        internal constructor() : this(EntityBData())

        override fun checkInitialization() {
            if (!getEntityData().isEntitySourceInitialized()) {
                error("Field WorkspaceEntity#entitySource should be initialized")
            }
            if (!getEntityData().isNameBInitialized()) {
                error("Field EntityB#nameB should be initialized")
            }
        }

        override fun relabel(dataSource: WorkspaceEntity, parents: Set<WorkspaceEntity>?) {
            dataSource as EntityB
            if (this.entitySource != dataSource.entitySource) this.entitySource = dataSource.entitySource
            if (this.nameB != dataSource.nameB) this.nameB = dataSource.nameB
            updateChildToParentReferences(parents)
        }

        override var nameB: String
            get() = getEntityData().nameB
            set(value) {
                checkModificationAllowed()
                getEntityData(true).nameB = value
                addChangedProperty("nameB")
            }

        override fun getEntityClass(): Class<EntityB> = EntityB::class.java
    }
}

@OptIn(WorkspaceEntityInternalApi::class)
internal class EntityBData : WorkspaceEntityData<EntityB>() {
    lateinit var nameB: String
    internal fun isNameBInitialized(): Boolean = ::nameB.isInitialized
    override fun newInstance(): EntityB = EntityBImpl(this)
    override fun newBuilderInstance(): ModifiableWorkspaceEntityBase<EntityB, *> = EntityBImpl.Builder(null)
    override fun getMetadata(): EntityMetadata {
        return MetadataStorageImpl.getMetadataByTypeFqn("com.intellij.workspaceModel.test.api.EntityB") as EntityMetadata
    }

    override fun getEntityInterface(): Class<out WorkspaceEntity> {
        return EntityB::class.java
    }

    override fun createDetachedEntity(parents: List<WorkspaceEntityBuilder<*>>): WorkspaceEntityBuilder<*> {
        return EntityB(nameB, entitySource)
    }

    override fun equals(other: Any?): Boolean {
        if (other == null) return false
        if (this.javaClass != other.javaClass) return false
        other as EntityBData
        if (this.entitySource != other.entitySource) return false
        if (this.nameB != other.nameB) return false
        return true
    }

    override fun equalsIgnoringEntitySource(other: Any?): Boolean {
        if (other == null) return false
        if (this.javaClass != other.javaClass) return false
        other as EntityBData
        if (this.nameB != other.nameB) return false
        return true
    }

    override fun hashCode(): Int {
        var result = entitySource.hashCode()
        result = 31 * result + nameB.hashCode()
        return result
    }

    override fun hashCodeIgnoringEntitySource(): Int {
        var result = javaClass.hashCode()
        result = 31 * result + nameB.hashCode()
        return result
    }
}
