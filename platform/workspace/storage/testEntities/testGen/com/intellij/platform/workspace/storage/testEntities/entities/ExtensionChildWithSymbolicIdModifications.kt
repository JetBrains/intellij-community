// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmName("ExtensionChildWithSymbolicIdModifications")

package com.intellij.platform.workspace.storage.testEntities.entities

import com.intellij.platform.workspace.storage.EntitySource
import com.intellij.platform.workspace.storage.EntityType
import com.intellij.platform.workspace.storage.GeneratedCodeApiVersion
import com.intellij.platform.workspace.storage.MutableEntityStorage
import com.intellij.platform.workspace.storage.WorkspaceEntity
import com.intellij.platform.workspace.storage.WorkspaceEntityBuilder
import com.intellij.platform.workspace.storage.annotations.Parent
import com.intellij.platform.workspace.storage.testEntities.entities.impl.ExtensionChildWithSymbolicIdImpl

@GeneratedCodeApiVersion(3)
interface ExtensionChildWithSymbolicIdBuilder : WorkspaceEntityBuilder<ExtensionChildWithSymbolicId> {
  var name: String
  var data: String
  val symbolicId: ExtensionChildSymbolicId
    get() = ExtensionChildSymbolicId(name)
}

internal object ExtensionChildWithSymbolicIdType : EntityType<ExtensionChildWithSymbolicId, ExtensionChildWithSymbolicIdBuilder>() {
  override val entityImplClass: Class<*> get() = ExtensionChildWithSymbolicIdImpl::class.java
  override val entityImplBuilderClass: Class<*> get() = ExtensionChildWithSymbolicIdImpl.Builder::class.java
  operator fun invoke(
    name: String,
    data: String,
    entitySource: EntitySource,
    init: (ExtensionChildWithSymbolicIdBuilder.() -> Unit)? = null,
  ): ExtensionChildWithSymbolicIdBuilder {
    val builder = builder()
    builder.name = name
    builder.data = data
    builder.entitySource = entitySource
    init?.invoke(builder)
    return builder
  }
}

fun MutableEntityStorage.modifyExtensionChildWithSymbolicId(
  entity: ExtensionChildWithSymbolicId,
  modification: ExtensionChildWithSymbolicIdBuilder.() -> Unit,
): ExtensionChildWithSymbolicId = modifyEntity(ExtensionChildWithSymbolicIdBuilder::class.java, entity, modification)

@Parent
var ExtensionChildWithSymbolicIdBuilder.parent: ParentWithSymbolicIdBuilder?
  by WorkspaceEntity.extensionBuilder(ParentWithSymbolicId::class.java)

@JvmOverloads
@JvmName("createExtensionChildWithSymbolicId")
fun ExtensionChildWithSymbolicId(
  name: String,
  data: String,
  entitySource: EntitySource,
  init: (ExtensionChildWithSymbolicIdBuilder.() -> Unit)? = null,
): ExtensionChildWithSymbolicIdBuilder = ExtensionChildWithSymbolicIdType(name, data, entitySource, init)
