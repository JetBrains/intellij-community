// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmName("TripleTopEntityModifications")

package com.intellij.platform.workspace.storage.testEntities.entities

import com.intellij.platform.workspace.storage.EntitySource
import com.intellij.platform.workspace.storage.EntityType
import com.intellij.platform.workspace.storage.GeneratedCodeApiVersion
import com.intellij.platform.workspace.storage.MutableEntityStorage
import com.intellij.platform.workspace.storage.WorkspaceEntityBuilder
import com.intellij.platform.workspace.storage.testEntities.entities.impl.TripleTopEntityImpl

@GeneratedCodeApiVersion(3)
interface TripleTopEntityBuilder : WorkspaceEntityBuilder<TripleTopEntity> {
  var name: String
  var midChildren: List<TripleMidEntityBuilder>
  val symbolicId: TripleTopId
    get() = TripleTopId(name)
}

internal object TripleTopEntityType : EntityType<TripleTopEntity, TripleTopEntityBuilder>() {
  override val entityImplClass: Class<*> get() = TripleTopEntityImpl::class.java
  override val entityImplBuilderClass: Class<*> get() = TripleTopEntityImpl.Builder::class.java
  operator fun invoke(
    name: String,
    entitySource: EntitySource,
    init: (TripleTopEntityBuilder.() -> Unit)? = null,
  ): TripleTopEntityBuilder {
    val builder = builder()
    builder.name = name
    builder.entitySource = entitySource
    init?.invoke(builder)
    return builder
  }
}

fun MutableEntityStorage.modifyTripleTopEntity(
  entity: TripleTopEntity,
  modification: TripleTopEntityBuilder.() -> Unit,
): TripleTopEntity = modifyEntity(TripleTopEntityBuilder::class.java, entity, modification)

@JvmOverloads
@JvmName("createTripleTopEntity")
fun TripleTopEntity(
  name: String,
  entitySource: EntitySource,
  init: (TripleTopEntityBuilder.() -> Unit)? = null,
): TripleTopEntityBuilder = TripleTopEntityType(name, entitySource, init)
