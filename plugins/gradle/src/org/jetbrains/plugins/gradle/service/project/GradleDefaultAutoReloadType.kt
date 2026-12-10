// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.plugins.gradle.service.project

import com.intellij.openapi.externalSystem.autoimport.ExternalSystemProjectTrackerSettings.AutoReloadType
import com.intellij.openapi.externalSystem.autoimport.ExternalSystemProjectTrackerSettings.DefaultAutoReloadType
import com.intellij.openapi.externalSystem.model.ProjectSystemId
import org.jetbrains.plugins.gradle.util.GradleConstants

internal class GradleDefaultAutoReloadType : DefaultAutoReloadType {
  override val systemId: ProjectSystemId get() = GradleConstants.SYSTEM_ID

  override val autoReloadType: AutoReloadType get() = AutoReloadType.SELECTIVE
}
