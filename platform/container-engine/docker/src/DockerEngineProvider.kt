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

  override fun contextOf(parameters: Map<String, String>): String? = DockerConnectionParameters.of(parameters).context

  override fun parametersOfContext(context: String?): Map<String, String> =
    DockerConnectionParameters(context = context?.takeIf { it.isNotBlank() }).toMap()

  override fun displayNameOfContext(context: String?): String =
    if (context == null) displayName else ContainerEngineDockerBundle.message("docker.candidate.name", context)

  /**
   * Returns one candidate for each context of `docker context ls`. The current context is the default of the tool.
   * A CLI that is absent, fails or does not answer gives the result of the launcher or of the parser.
   */
  override suspend fun discover(accessEnvironment: EelDescriptor): EngineResult<List<EngineCandidate>> =
    listContexts(accessEnvironment, DockerCli.DEFAULT_EXECUTABLE).mapSuccess { contexts ->
      contexts.map { context ->
        EngineCandidate(
          name = displayNameOfContext(context.name),
          providerId = DOCKER_PROVIDER_ID,
          accessEnvironment = accessEnvironment,
          parameters = parametersOfContext(context.name),
          isToolDefault = context.current,
        )
      }
    }

  /**
   * Runs the same `docker context ls` as [discover], with the executable of [parameters]. The current context is the default.
   * A list without a current context is a [EngineResult.MissingPrerequisite].
   */
  override suspend fun toolDefaultContext(accessEnvironment: EelDescriptor, parameters: Map<String, String>): EngineResult<String?> {
    val executable = DockerConnectionParameters.of(parameters).executable ?: DockerCli.DEFAULT_EXECUTABLE
    return when (val listed = listContexts(accessEnvironment, executable)) {
      is EngineResult.Success -> listed.value.firstOrNull { it.current }?.let { EngineResult.Success(it.name) }
                                 ?: EngineResult.MissingPrerequisite(
                                   ContainerEngineDockerBundle.message("docker.tool.default.unknown", executable)
                                 )
      else -> listed.mapSuccess { null }
    }
  }

  private suspend fun listContexts(accessEnvironment: EelDescriptor, executable: String): EngineResult<List<DockerContext>> =
    launcher.runAndParse(accessEnvironment, executable, DockerCli.contextListArguments(), DockerCli::parseContexts)

  override suspend fun operations(connection: EngineConnection): EngineResult<ContainerOperations> =
    firstConnectorOperations(connection, { ContainerEngineDockerBundle.message("docker.no.connector") })
}
