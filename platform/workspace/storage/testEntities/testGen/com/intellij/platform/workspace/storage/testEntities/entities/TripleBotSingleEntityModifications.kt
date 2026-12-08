// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmName("TripleBotSingleEntityModifications")

package com.intellij.platform.workspace.storage.testEntities.entities

import com.intellij.platform.workspace.storage.EntitySource
import com.intellij.platform.workspace.storage.EntityType
import com.intellij.platform.workspace.storage.GeneratedCodeApiVersion
import com.intellij.platform.workspace.storage.MutableEntityStorage
import com.intellij.platform.workspace.storage.WorkspaceEntityBuilder
import com.intellij.platform.workspace.storage.testEntities.entities.impl.TripleBotSingleEntityImpl

@GeneratedCodeApiVersion(3)
interface TripleBotSingleEntityBuilder : WorkspaceEntityBuilder<TripleBotSingleEntity> {
  var name: String
  var parent: TripleMidEntityBuilder
  val symbolicId: TripleBotSingleId
    get() = TripleBotSingleId(name, parent.symbolicId)
}

internal object TripleBotSingleEntityType : EntityType<TripleBotSingleEntity, TripleBotSingleEntityBuilder>() {
  override val entityImplClass: Class<*> get() = TripleBotSingleEntityImpl::class.java
  override val entityImplBuilderClass: Class<*> get() = TripleBotSingleEntityImpl.Builder::class.java
  operator fun invoke(
    name: String,
    entitySource: EntitySource,
    init: (TripleBotSingleEntityBuilder.() -> Unit)? = null,
  ): TripleBotSingleEntityBuilder {
    val builder = builder()
    builder.name = name
    builder.entitySource = entitySource
    init?.invoke(builder)
    return builder
  }
}

fun MutableEntityStorage.modifyTripleBotSingleEntity(
  entity: TripleBotSingleEntity,
  modification: TripleBotSingleEntityBuilder.() -> Unit,
): TripleBotSingleEntity = modifyEntity(TripleBotSingleEntityBuilder::class.java, entity, modification)

@JvmOverloads
@JvmName("createTripleBotSingleEntity")
fun TripleBotSingleEntity(
  name: String,
  entitySource: EntitySource,
  init: (TripleBotSingleEntityBuilder.() -> Unit)? = null,
): TripleBotSingleEntityBuilder = TripleBotSingleEntityType(name, entitySource, init)
