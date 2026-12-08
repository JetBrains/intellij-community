// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmName("TripleBotManyEntityModifications")

package com.intellij.platform.workspace.storage.testEntities.entities

import com.intellij.platform.workspace.storage.EntitySource
import com.intellij.platform.workspace.storage.EntityType
import com.intellij.platform.workspace.storage.GeneratedCodeApiVersion
import com.intellij.platform.workspace.storage.MutableEntityStorage
import com.intellij.platform.workspace.storage.WorkspaceEntityBuilder
import com.intellij.platform.workspace.storage.testEntities.entities.impl.TripleBotManyEntityImpl

@GeneratedCodeApiVersion(3)
interface TripleBotManyEntityBuilder : WorkspaceEntityBuilder<TripleBotManyEntity> {
  var name: String
  var parent: TripleMidEntityBuilder
  val symbolicId: TripleBotManyId
    get() = TripleBotManyId(name, parent.symbolicId)
}

internal object TripleBotManyEntityType : EntityType<TripleBotManyEntity, TripleBotManyEntityBuilder>() {
  override val entityImplClass: Class<*> get() = TripleBotManyEntityImpl::class.java
  override val entityImplBuilderClass: Class<*> get() = TripleBotManyEntityImpl.Builder::class.java
  operator fun invoke(
    name: String,
    entitySource: EntitySource,
    init: (TripleBotManyEntityBuilder.() -> Unit)? = null,
  ): TripleBotManyEntityBuilder {
    val builder = builder()
    builder.name = name
    builder.entitySource = entitySource
    init?.invoke(builder)
    return builder
  }
}

fun MutableEntityStorage.modifyTripleBotManyEntity(
  entity: TripleBotManyEntity,
  modification: TripleBotManyEntityBuilder.() -> Unit,
): TripleBotManyEntity = modifyEntity(TripleBotManyEntityBuilder::class.java, entity, modification)

@JvmOverloads
@JvmName("createTripleBotManyEntity")
fun TripleBotManyEntity(
  name: String,
  entitySource: EntitySource,
  init: (TripleBotManyEntityBuilder.() -> Unit)? = null,
): TripleBotManyEntityBuilder = TripleBotManyEntityType(name, entitySource, init)
