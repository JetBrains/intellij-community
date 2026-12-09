// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.docker

import com.intellij.platform.containerEngine.ContainerOperations
import com.intellij.platform.containerEngine.EelEngineCliLauncher
import com.intellij.platform.containerEngine.EngineCliLauncher
import com.intellij.platform.containerEngine.EngineConnection
import com.intellij.platform.containerEngine.EngineContext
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

  override val contextNoun: @Nls String
    get() = ContainerEngineDockerBundle.message("docker.context.noun")

  override val toolName: String
    get() = DockerCli.DEFAULT_EXECUTABLE

  override fun connectionParameters(context: String?, executable: String?): Map<String, String> =
    DockerConnectionParameters(executable = executable?.takeIf { it.isNotBlank() }, context = context?.takeIf { it.isNotBlank() }).toMap()

  /** Returns one context for each row of `docker context ls`, with the executable of [parameters]. The current context is the default. */
  override suspend fun listContexts(accessEnvironment: EelDescriptor, parameters: Map<String, String>): EngineResult<List<EngineContext>> {
    val executable = DockerConnectionParameters.of(parameters).executable ?: DockerCli.DEFAULT_EXECUTABLE
    return listDockerContexts(accessEnvironment, executable).mapSuccess { contexts ->
      contexts.map { EngineContext(name = it.name, endpoint = it.dockerEndpoint, isCurrent = it.current) }
    }
  }

  private suspend fun listDockerContexts(accessEnvironment: EelDescriptor, executable: String): EngineResult<List<DockerContext>> =
    launcher.runAndParse(accessEnvironment, executable, DockerCli.contextListArguments(), DockerCli::parseContexts)

  override suspend fun operations(connection: EngineConnection): EngineResult<ContainerOperations> =
    firstConnectorOperations(connection, { ContainerEngineDockerBundle.message("docker.no.connector") })
}
