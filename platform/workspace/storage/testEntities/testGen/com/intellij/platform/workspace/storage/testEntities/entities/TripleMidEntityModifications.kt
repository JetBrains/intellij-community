// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmName("TripleMidEntityModifications")

package com.intellij.platform.workspace.storage.testEntities.entities

import com.intellij.platform.workspace.storage.EntitySource
import com.intellij.platform.workspace.storage.EntityType
import com.intellij.platform.workspace.storage.GeneratedCodeApiVersion
import com.intellij.platform.workspace.storage.MutableEntityStorage
import com.intellij.platform.workspace.storage.WorkspaceEntityBuilder
import com.intellij.platform.workspace.storage.testEntities.entities.impl.TripleMidEntityImpl

@GeneratedCodeApiVersion(3)
interface TripleMidEntityBuilder : WorkspaceEntityBuilder<TripleMidEntity> {
  var name: String
  var parent: TripleTopEntityBuilder
  var botManyChildren: List<TripleBotManyEntityBuilder>
  var botSingleChild: TripleBotSingleEntityBuilder?
  val symbolicId: TripleMidId
    get() = TripleMidId(name, parent.symbolicId)
}

internal object TripleMidEntityType : EntityType<TripleMidEntity, TripleMidEntityBuilder>() {
  override val entityImplClass: Class<*> get() = TripleMidEntityImpl::class.java
  override val entityImplBuilderClass: Class<*> get() = TripleMidEntityImpl.Builder::class.java
  operator fun invoke(
    name: String,
    entitySource: EntitySource,
    init: (TripleMidEntityBuilder.() -> Unit)? = null,
  ): TripleMidEntityBuilder {
    val builder = builder()
    builder.name = name
    builder.entitySource = entitySource
    init?.invoke(builder)
    return builder
  }
}

fun MutableEntityStorage.modifyTripleMidEntity(
  entity: TripleMidEntity,
  modification: TripleMidEntityBuilder.() -> Unit,
): TripleMidEntity = modifyEntity(TripleMidEntityBuilder::class.java, entity, modification)

@JvmOverloads
@JvmName("createTripleMidEntity")
fun TripleMidEntity(
  name: String,
  entitySource: EntitySource,
  init: (TripleMidEntityBuilder.() -> Unit)? = null,
): TripleMidEntityBuilder = TripleMidEntityType(name, entitySource, init)
