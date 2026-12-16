// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.sh.run

import com.intellij.ide.rpc.awaitWithOptionalLocalFallback
import com.intellij.openapi.components.serviceOrNull
import com.intellij.platform.project.ProjectId
import com.intellij.platform.rpc.lite.LiteRemoteApiProviderService
import fleet.rpc.RemoteApi
import fleet.rpc.Rpc
import fleet.rpc.remoteApiDescriptor
import org.jetbrains.annotations.ApiStatus

/**
 * Gives a frontend access to the [ShRunConfigurationStarter] of the backend, where the run configurations are.
 * The module with the run configurations registers the implementation as an application service and as the remote API.
 */
@ApiStatus.Internal
@Rpc
interface ShRunConfigurationStarterApi : RemoteApi<Unit> {
  /**
   * Calls [ShRunConfigurationStarter.addCommand] of the project [projectId]. A closed project gets no configuration.
   * The [workingDirectory] is in the spelling of the environment of the project, because the frontend and the backend
   * have different paths for it. A directory of another environment keeps its path.
   */
  suspend fun addCommand(projectId: ProjectId, command: String, workingDirectory: String, name: String, shell: String?, matchesName: Boolean)

  /** Calls [ShRunConfigurationStarter.editCommand] of the project [projectId], with the [workingDirectory] as in [addCommand]. */
  suspend fun editCommand(projectId: ProjectId, command: String, workingDirectory: String, name: String, shell: String?)

  companion object {
    /**
     * Resolves the API of the backend. A light session without a remote API gets the local service.
     * When that session does not load the run configurations, the call waits for the upgrade.
     */
    @JvmStatic
    suspend fun getInstance(): ShRunConfigurationStarterApi {
      return LiteRemoteApiProviderService.awaitWithOptionalLocalFallback(remoteApiDescriptor<ShRunConfigurationStarterApi>()) {
        serviceOrNull<ShRunConfigurationStarterApi>()
      }
    }
  }
}
