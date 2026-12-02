// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.docker

import com.intellij.platform.containerEngine.ContainerOperations
import com.intellij.platform.containerEngine.EelEngineCliLauncher
import com.intellij.platform.containerEngine.EngineCandidate
import com.intellij.platform.containerEngine.EngineCliLauncher
import com.intellij.platform.containerEngine.EngineConnection
import com.intellij.platform.containerEngine.EngineProvider
import com.intellij.platform.containerEngine.EngineProviderId
import com.intellij.platform.containerEngine.EngineResult
import com.intellij.platform.containerEngine.firstConnectorOperations
import com.intellij.platform.containerEngine.mapSuccess
import com.intellij.platform.containerEngine.runAndParse
import com.intellij.platform.eel.EelDescriptor
import org.jetbrains.annotations.Nls

/** The provider of the Docker engine. An engine instance is the engine of one Docker context. */
internal class DockerEngineProvider(private val launcher: EngineCliLauncher = EelEngineCliLauncher) : EngineProvider {
  override val id: EngineProviderId
    get() = DOCKER_PROVIDER_ID

  override val displayName: @Nls String
    get() = ContainerEngineDockerBundle.message("docker.provider.name")

  override val toolName: String
    get() = DockerCli.DEFAULT_EXECUTABLE

  /**
   * Returns one candidate for each context of `docker context ls`. The current context is the default of the tool.
   * A CLI that is absent, fails or does not answer gives the result of the launcher or of the parser.
   */
  override suspend fun discover(accessEnvironment: EelDescriptor): EngineResult<List<EngineCandidate>> {
    val arguments = DockerCli.contextListArguments()
    val listed = launcher.runAndParse(accessEnvironment, DockerCli.DEFAULT_EXECUTABLE, arguments, DockerCli::parseContexts)
    return listed.mapSuccess { contexts ->
      contexts.map { context ->
        EngineCandidate(
          name = ContainerEngineDockerBundle.message("docker.candidate.name", context.name),
          providerId = DOCKER_PROVIDER_ID,
          accessEnvironment = accessEnvironment,
          parameters = DockerConnectionParameters(context = context.name).toMap(),
          isToolDefault = context.current,
        )
      }
    }
  }

  override suspend fun operations(connection: EngineConnection): EngineResult<ContainerOperations> =
    firstConnectorOperations(connection, { ContainerEngineDockerBundle.message("docker.no.connector") })
}
