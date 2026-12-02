// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.docker

import com.intellij.platform.containerEngine.ContainerOperations
import com.intellij.platform.containerEngine.EelEngineCliLauncher
import com.intellij.platform.containerEngine.EngineCliLauncher
import com.intellij.platform.containerEngine.EngineCliOperations
import com.intellij.platform.containerEngine.EngineConnection
import com.intellij.platform.containerEngine.EngineConnector
import com.intellij.platform.containerEngine.EngineProviderId
import org.jetbrains.annotations.ApiStatus

/**
 * The connector of the Docker provider that runs the `docker` CLI in the access environment.
 *
 * `docker exec` ends with the exit code 1 for a container that does not run or an unknown user, and 127 for an absent command.
 * `docker container start` and `docker container stop` end with the exit code 1 for an absent container.
 */
@ApiStatus.Internal
class DockerCliConnector(private val launcher: EngineCliLauncher = EelEngineCliLauncher) : EngineConnector {
  override val providerId: EngineProviderId
    get() = DOCKER_PROVIDER_ID

  override suspend fun operations(connection: EngineConnection): ContainerOperations? {
    if (connection.providerId != DOCKER_PROVIDER_ID) {
      return null
    }
    val parameters = DockerConnectionParameters.of(connection.parameters)
    val executable = parameters.executable ?: DockerCli.DEFAULT_EXECUTABLE
    return EngineCliOperations(launcher, connection.accessEnvironment, DockerCli, executable, DockerCli.globalArguments(parameters))
  }
}
