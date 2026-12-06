// THIS COMMENT SHOULD BE PRESENT IN gen/EntityBModifications.kt; gen/impl/EntityBImpl.kt;
// NOT IN gen/impl/MetadataStorage.kt
// ALL THREE LINES
@file:JvmName("EntityBModifications")

package com.intellij.workspaceModel.test.api

import com.intellij.platform.workspace.storage.EntitySource
import com.intellij.platform.workspace.storage.EntityType
import com.intellij.platform.workspace.storage.GeneratedCodeApiVersion
import com.intellij.platform.workspace.storage.MutableEntityStorage
import com.intellij.platform.workspace.storage.WorkspaceEntityBuilder
import com.intellij.workspaceModel.test.api.impl.EntityBImpl

@GeneratedCodeApiVersion(3)
interface EntityBBuilder : WorkspaceEntityBuilder<EntityB> {
    var nameB: String
}

internal object EntityBType : EntityType<EntityB, EntityBBuilder>() {
    override val entityImplClass: Class<*> get() = EntityBImpl::class.java
    override val entityImplBuilderClass: Class<*> get() = EntityBImpl.Builder::class.java
    operator fun invoke(
        nameB: String,
        entitySource: EntitySource,
        init: (EntityBBuilder.() -> Unit)? = null,
    ): EntityBBuilder {
        val builder = builder()
        builder.nameB = nameB
        builder.entitySource = entitySource
        init?.invoke(builder)
        return builder
    }
}

fun MutableEntityStorage.modifyEntityB(
    entity: EntityB,
    modification: EntityBBuilder.() -> Unit,
): EntityB = modifyEntity(EntityBBuilder::class.java, entity, modification)

@JvmOverloads
@JvmName("createEntityB")
fun EntityB(
    nameB: String,
    entitySource: EntitySource,
    init: (EntityBBuilder.() -> Unit)? = null,
): EntityBBuilder = EntityBType(nameB, entitySource, init)
