// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmName("AlternativeJreSdksEntityModifications")

package com.intellij.execution.entities

import com.intellij.execution.entities.impl.AlternativeJreSdksEntityImpl
import com.intellij.platform.workspace.jps.entities.SdkId
import com.intellij.platform.workspace.storage.EntitySource
import com.intellij.platform.workspace.storage.EntityType
import com.intellij.platform.workspace.storage.GeneratedCodeApiVersion
import com.intellij.platform.workspace.storage.MutableEntityStorage
import com.intellij.platform.workspace.storage.WorkspaceEntityBuilder
import com.intellij.platform.workspace.storage.impl.containers.toMutableWorkspaceList

@GeneratedCodeApiVersion(3)
internal interface AlternativeJreSdksEntityBuilder : WorkspaceEntityBuilder<AlternativeJreSdksEntity> {
  override var entitySource: EntitySource
  var sdks: MutableList<SdkId>
}

internal object AlternativeJreSdksEntityType : EntityType<AlternativeJreSdksEntity, AlternativeJreSdksEntityBuilder>() {
  override val entityImplClass: Class<*> get() = AlternativeJreSdksEntityImpl::class.java
  override val entityImplBuilderClass: Class<*> get() = AlternativeJreSdksEntityImpl.Builder::class.java
  operator fun invoke(
    sdks: List<SdkId>,
    entitySource: EntitySource,
    init: (AlternativeJreSdksEntityBuilder.() -> Unit)? = null,
  ): AlternativeJreSdksEntityBuilder {
    val builder = builder()
    builder.sdks = sdks.toMutableWorkspaceList()
    builder.entitySource = entitySource
    init?.invoke(builder)
    return builder
  }
}

internal fun MutableEntityStorage.modifyAlternativeJreSdksEntity(
  entity: AlternativeJreSdksEntity,
  modification: AlternativeJreSdksEntityBuilder.() -> Unit,
): AlternativeJreSdksEntity = modifyEntity(AlternativeJreSdksEntityBuilder::class.java, entity, modification)

@JvmOverloads
@JvmName("createAlternativeJreSdksEntity")
internal fun AlternativeJreSdksEntity(
  sdks: List<SdkId>,
  entitySource: EntitySource,
  init: (AlternativeJreSdksEntityBuilder.() -> Unit)? = null,
): AlternativeJreSdksEntityBuilder = AlternativeJreSdksEntityType(sdks, entitySource, init)
