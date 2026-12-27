@file:JvmName("RemovedEntityModifications")
package com.intellij.workspaceModel.test.api

import com.intellij.platform.workspace.storage.EntitySource
import com.intellij.platform.workspace.storage.EntityType
import com.intellij.platform.workspace.storage.GeneratedCodeApiVersion
import com.intellij.platform.workspace.storage.MutableEntityStorage
import com.intellij.platform.workspace.storage.WorkspaceEntity
import com.intellij.platform.workspace.storage.WorkspaceEntityBuilder
import com.intellij.workspaceModel.test.api.impl.RemovedEntityImpl

@GeneratedCodeApiVersion(3)
interface RemovedEntityBuilder: WorkspaceEntityBuilder<RemovedEntity>{
var version: Int
var name: String
var isSimple: Boolean
}
internal object RemovedEntityType : EntityType<RemovedEntity, RemovedEntityBuilder>(){
override val entityImplClass: Class<*> get() = RemovedEntityImpl::class.java
override val entityImplBuilderClass: Class<*> get() = RemovedEntityImpl.Builder::class.java
operator fun invoke(
version: Int,
name: String,
isSimple: Boolean,
entitySource: EntitySource,
init: (RemovedEntityBuilder.() -> Unit)? = null,
): RemovedEntityBuilder{
val builder = builder()
builder.version = version
builder.name = name
builder.isSimple = isSimple
builder.entitySource = entitySource
init?.invoke(builder)
return builder
}
}
fun MutableEntityStorage.modifyRemovedEntity(
entity: RemovedEntity,
modification: RemovedEntityBuilder.() -> Unit,
): RemovedEntity = modifyEntity(RemovedEntityBuilder::class.java, entity, modification)
@JvmOverloads
@JvmName("createRemovedEntity")
fun RemovedEntity(
version: Int,
name: String,
isSimple: Boolean,
entitySource: EntitySource,
init: (RemovedEntityBuilder.() -> Unit)? = null,
): RemovedEntityBuilder = RemovedEntityType(version, name, isSimple, entitySource, init)
