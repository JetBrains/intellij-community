// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.podman

import com.intellij.platform.containerEngine.ContainerOperations
import com.intellij.platform.containerEngine.EelEngineCliLauncher
import com.intellij.platform.containerEngine.EngineCliLauncher
import com.intellij.platform.containerEngine.EngineCliOperations
import com.intellij.platform.containerEngine.EngineConnection
import com.intellij.platform.containerEngine.EngineConnector
import com.intellij.platform.containerEngine.EngineProviderId
import org.jetbrains.annotations.ApiStatus

/**
 * The connector of the Podman provider that runs the `podman` CLI in the access environment.
 *
 * `podman exec` ends with the exit code 125 for a container that does not run or an unknown user, and 127 for an absent command.
 * `podman container start` and `podman container stop` end with the exit code 125 for an absent container.
 */
@ApiStatus.Internal
class PodmanCliConnector(private val launcher: EngineCliLauncher = EelEngineCliLauncher) : EngineConnector {
  override val providerId: EngineProviderId
    get() = PODMAN_PROVIDER_ID

  override suspend fun operations(connection: EngineConnection): ContainerOperations? {
    if (connection.providerId != PODMAN_PROVIDER_ID) {
      return null
    }
    val parameters = PodmanConnectionParameters.of(connection.parameters)
    val executable = parameters.executable ?: PodmanCli.DEFAULT_EXECUTABLE
    return EngineCliOperations(launcher, connection.accessEnvironment, PodmanCli, executable, PodmanCli.globalArguments(parameters))
  }
}
