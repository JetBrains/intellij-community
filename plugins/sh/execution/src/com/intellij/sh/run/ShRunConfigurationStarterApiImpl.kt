// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.sh.run

import com.intellij.openapi.components.serviceAsync
import com.intellij.openapi.project.Project
import com.intellij.platform.eel.path.EelPath
import com.intellij.platform.eel.path.EelPathException
import com.intellij.platform.eel.provider.asNioPath
import com.intellij.platform.eel.provider.getEelDescriptor
import com.intellij.platform.project.ProjectId
import com.intellij.platform.project.findProjectOrNull

/**
 * The one implementation of [ShRunConfigurationStarterApi]: the remote API and the local service are the same instance.
 * `ShRunConfigurationStarterApiProvider` of `intellij.sh.backend` serves it to a frontend.
 * A light process without a backend reaches it through `LiteRemoteApiProviderService.awaitWithOptionalLocalFallback`.
 */
internal class ShRunConfigurationStarterApiImpl : ShRunConfigurationStarterApi {
  override suspend fun addCommand(projectId: ProjectId, command: String, workingDirectory: String, name: String, shell: String?, matchesName: Boolean) {
    val project = projectId.findProjectOrNull() ?: return
    project.serviceAsync<ShRunConfigurationStarter>().addCommand(command, toBackendPath(project, workingDirectory), name, shell, matchesName)
  }

  override suspend fun editCommand(projectId: ProjectId, command: String, workingDirectory: String, name: String, shell: String?) {
    val project = projectId.findProjectOrNull() ?: return
    project.serviceAsync<ShRunConfigurationStarter>().editCommand(command, toBackendPath(project, workingDirectory), name, shell)
  }

  /** A directory in the spelling of the environment of the project becomes the path of the backend. Another directory is a path already. */
  private fun toBackendPath(project: Project, workingDirectory: String): String {
    return try {
      EelPath.parse(workingDirectory, project.getEelDescriptor()).asNioPath().toString()
    }
    catch (e: EelPathException) {
      workingDirectory
    }
    catch (e: IllegalArgumentException) {
      workingDirectory
    }
  }
}
