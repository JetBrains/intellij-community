// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Internal

package com.intellij.platform.workspace.jps.entities

import com.intellij.platform.workspace.storage.EntityStorage
import com.intellij.platform.workspace.storage.SingletonWorkspaceEntity
import com.intellij.platform.workspace.storage.VersionedStorageChange
import com.intellij.platform.workspace.storage.WorkspaceEntity
import org.jetbrains.annotations.ApiStatus.Internal

/** The SDK that the build system selects when the user has no explicit project SDK. */
@Internal
interface ImportedProjectSdkEntity : WorkspaceEntity, SingletonWorkspaceEntity {
  val sdk: SdkId
}

val EntityStorage.effectiveProjectSdk: SdkId?
  get() = entities(ProjectSettingsEntity::class.java).firstOrNull()?.projectSdk
          ?: entities(ImportedProjectSdkEntity::class.java).firstOrNull()?.sdk

fun VersionedStorageChange.isProjectSdkChanged(): Boolean {
  if (getChanges(ProjectSettingsEntity::class.java).isEmpty() && getChanges(ImportedProjectSdkEntity::class.java).isEmpty()) return false
  return storageBefore.effectiveProjectSdk != storageAfter.effectiveProjectSdk
}
