// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmName("ParentWithSymbolicIdModifications")

package com.intellij.platform.workspace.storage.testEntities.entities

import com.intellij.platform.workspace.storage.EntitySource
import com.intellij.platform.workspace.storage.EntityType
import com.intellij.platform.workspace.storage.GeneratedCodeApiVersion
import com.intellij.platform.workspace.storage.MutableEntityStorage
import com.intellij.platform.workspace.storage.WorkspaceEntityBuilder
import com.intellij.platform.workspace.storage.testEntities.entities.impl.ParentWithSymbolicIdImpl

@GeneratedCodeApiVersion(3)
interface ParentWithSymbolicIdBuilder : WorkspaceEntityBuilder<ParentWithSymbolicId> {
  var name: String
  var data: String
  var child: ExtensionChildWithSymbolicIdBuilder?
  val symbolicId: ParentSymbolicId
    get() = ParentSymbolicId(name)
}

internal object ParentWithSymbolicIdType : EntityType<ParentWithSymbolicId, ParentWithSymbolicIdBuilder>() {
  override val entityImplClass: Class<*> get() = ParentWithSymbolicIdImpl::class.java
  override val entityImplBuilderClass: Class<*> get() = ParentWithSymbolicIdImpl.Builder::class.java
  operator fun invoke(
    name: String,
    data: String,
    entitySource: EntitySource,
    init: (ParentWithSymbolicIdBuilder.() -> Unit)? = null,
  ): ParentWithSymbolicIdBuilder {
    val builder = builder()
    builder.name = name
    builder.data = data
    builder.entitySource = entitySource
    init?.invoke(builder)
    return builder
  }
}

fun MutableEntityStorage.modifyParentWithSymbolicId(
  entity: ParentWithSymbolicId,
  modification: ParentWithSymbolicIdBuilder.() -> Unit,
): ParentWithSymbolicId = modifyEntity(ParentWithSymbolicIdBuilder::class.java, entity, modification)

@JvmOverloads
@JvmName("createParentWithSymbolicId")
fun ParentWithSymbolicId(
  name: String,
  data: String,
  entitySource: EntitySource,
  init: (ParentWithSymbolicIdBuilder.() -> Unit)? = null,
): ParentWithSymbolicIdBuilder = ParentWithSymbolicIdType(name, data, entitySource, init)
