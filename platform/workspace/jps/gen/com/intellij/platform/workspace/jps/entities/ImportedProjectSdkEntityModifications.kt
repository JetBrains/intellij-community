// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmName("ImportedProjectSdkEntityModifications") @file:Internal

package com.intellij.platform.workspace.jps.entities

import com.intellij.platform.workspace.jps.entities.impl.ImportedProjectSdkEntityImpl
import com.intellij.platform.workspace.storage.EntitySource
import com.intellij.platform.workspace.storage.EntityType
import com.intellij.platform.workspace.storage.GeneratedCodeApiVersion
import com.intellij.platform.workspace.storage.MutableEntityStorage
import com.intellij.platform.workspace.storage.WorkspaceEntityBuilder
import org.jetbrains.annotations.ApiStatus.Internal

@Internal
@GeneratedCodeApiVersion(3)
interface ImportedProjectSdkEntityBuilder : WorkspaceEntityBuilder<ImportedProjectSdkEntity> {
  var sdk: SdkId
}

internal object ImportedProjectSdkEntityType : EntityType<ImportedProjectSdkEntity, ImportedProjectSdkEntityBuilder>() {
  override val entityImplClass: Class<*> get() = ImportedProjectSdkEntityImpl::class.java
  override val entityImplBuilderClass: Class<*> get() = ImportedProjectSdkEntityImpl.Builder::class.java
  operator fun invoke(
    sdk: SdkId,
    entitySource: EntitySource,
    init: (ImportedProjectSdkEntityBuilder.() -> Unit)? = null,
  ): ImportedProjectSdkEntityBuilder {
    val builder = builder()
    builder.sdk = sdk
    builder.entitySource = entitySource
    init?.invoke(builder)
    return builder
  }
}

@Internal
fun MutableEntityStorage.modifyImportedProjectSdkEntity(
  entity: ImportedProjectSdkEntity,
  modification: ImportedProjectSdkEntityBuilder.() -> Unit,
): ImportedProjectSdkEntity = modifyEntity(ImportedProjectSdkEntityBuilder::class.java, entity, modification)

@Internal
@JvmOverloads
@JvmName("createImportedProjectSdkEntity")
fun ImportedProjectSdkEntity(
  sdk: SdkId,
  entitySource: EntitySource,
  init: (ImportedProjectSdkEntityBuilder.() -> Unit)? = null,
): ImportedProjectSdkEntityBuilder = ImportedProjectSdkEntityType(sdk, entitySource, init)
