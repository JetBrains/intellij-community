// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.execution.entities

import com.intellij.platform.workspace.jps.entities.SdkId
import com.intellij.platform.workspace.storage.EntitySource
import com.intellij.platform.workspace.storage.WorkspaceEntity

internal object AlternativeJreSdksEntitySource : EntitySource

/**
 * The SDKs that the run configurations of the project use as an alternative JRE.
 * No module depends on such an SDK, so this entity is its referrer, and `SdkEntityFileIndexContributor` registers its roots.
 */
internal interface AlternativeJreSdksEntity : WorkspaceEntity {
  val sdks: List<SdkId>
}
