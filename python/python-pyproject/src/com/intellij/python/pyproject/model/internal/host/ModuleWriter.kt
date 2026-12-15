// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.pyproject.model.internal.host

import com.intellij.openapi.project.Project
import com.intellij.platform.backend.workspace.impl.WorkspaceModelInternal
import com.intellij.platform.backend.workspace.workspaceModel
import com.intellij.python.pyproject.model.internal.discovery.DiscoveredPyProject
import com.intellij.python.pyproject.model.internal.workspaceBridge.cleanupPyProjectBasedModulesImpl
import com.intellij.python.pyproject.model.internal.workspaceBridge.rebuildProjectModel

/**
 * Writes each discovered project as a module of the workspace model, with its `PyProjectTomlWorkspaceEntity`.
 *
 * The version is the version of the workspace model storage. It is read after the write, so a later write of another
 * writer can be in it too. A reader that waits for this version therefore never waits too short.
 */
internal class ModuleWriter(private val project: Project) : HostWriter {
  override suspend fun write(projects: List<DiscoveredPyProject>): HostVersion {
    rebuildProjectModel(project, projects)
    return currentVersion()
  }

  override suspend fun cleanup(): HostVersion {
    cleanupPyProjectBasedModulesImpl(project)
    return currentVersion()
  }

  // The cast is the sanctioned way to reach this API, as in `PyProjectModelSyncService.awaitVfsAndJpsModel`.
  private fun currentVersion(): HostVersion = HostVersion((project.workspaceModel as WorkspaceModelInternal).entityStorage.version)
}
