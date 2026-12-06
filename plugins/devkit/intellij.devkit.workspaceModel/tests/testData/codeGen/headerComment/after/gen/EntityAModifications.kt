// THIS COMMENT SHOULD BE PRESENT IN gen/EntityAModifications.kt; gen/impl/EntityAImpl.kt; gen/impl/MetadataStorage.kt
// BOTH LINES
@file:JvmName("EntityAModifications")

package com.intellij.workspaceModel.test.api

import com.intellij.platform.workspace.storage.EntitySource
import com.intellij.platform.workspace.storage.EntityType
import com.intellij.platform.workspace.storage.GeneratedCodeApiVersion
import com.intellij.platform.workspace.storage.MutableEntityStorage
import com.intellij.platform.workspace.storage.WorkspaceEntityBuilder
import com.intellij.workspaceModel.test.api.impl.EntityAImpl

@GeneratedCodeApiVersion(3)
interface EntityABuilder : WorkspaceEntityBuilder<EntityA> {
    var nameA: String
}

internal object EntityAType : EntityType<EntityA, EntityABuilder>() {
    override val entityImplClass: Class<*> get() = EntityAImpl::class.java
    override val entityImplBuilderClass: Class<*> get() = EntityAImpl.Builder::class.java
    operator fun invoke(
        nameA: String,
        entitySource: EntitySource,
        init: (EntityABuilder.() -> Unit)? = null,
    ): EntityABuilder {
        val builder = builder()
        builder.nameA = nameA
        builder.entitySource = entitySource
        init?.invoke(builder)
        return builder
    }
}

fun MutableEntityStorage.modifyEntityA(
    entity: EntityA,
    modification: EntityABuilder.() -> Unit,
): EntityA = modifyEntity(EntityABuilder::class.java, entity, modification)

@JvmOverloads
@JvmName("createEntityA")
fun EntityA(
    nameA: String,
    entitySource: EntitySource,
    init: (EntityABuilder.() -> Unit)? = null,
): EntityABuilder = EntityAType(nameA, entitySource, init)
