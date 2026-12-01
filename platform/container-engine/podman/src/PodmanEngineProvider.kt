// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.podman

import com.intellij.platform.containerEngine.ContainerOperations
import com.intellij.platform.containerEngine.EelEngineCliLauncher
import com.intellij.platform.containerEngine.EngineCandidate
import com.intellij.platform.containerEngine.EngineCliLauncher
import com.intellij.platform.containerEngine.EngineConnection
import com.intellij.platform.containerEngine.EngineProvider
import com.intellij.platform.containerEngine.EngineProviderId
import com.intellij.platform.containerEngine.EngineResult
import com.intellij.platform.containerEngine.firstConnectorOperations
import com.intellij.platform.containerEngine.runAndParse
import com.intellij.platform.eel.EelDescriptor
import org.jetbrains.annotations.Nls

/** The provider of the Podman engine. An engine instance is the engine of one system connection, or the native engine. */
internal class PodmanEngineProvider(private val launcher: EngineCliLauncher = EelEngineCliLauncher) : EngineProvider {
  override val id: EngineProviderId
    get() = PODMAN_PROVIDER_ID

  override val displayName: @Nls String
    get() = ContainerEnginePodmanBundle.message("podman.provider.name")

  /**
   * Returns one candidate for each system connection of `podman system connection list`.
   * Without a system connection, the result is one candidate for the native engine.
   * The result is empty when the CLI is absent or fails.
   */
  override suspend fun discover(accessEnvironment: EelDescriptor): List<EngineCandidate> {
    val arguments = PodmanCli.connectionListArguments()
    val listed = launcher.runAndParse(accessEnvironment, PodmanCli.DEFAULT_EXECUTABLE, arguments, PodmanCli::parseConnections)
    val connections = when (listed) {
      is EngineResult.Success -> listed.value
      is EngineResult.Unsupported, is EngineResult.MissingPrerequisite, is EngineResult.MissingContainer, is EngineResult.Failure -> return emptyList()
    }
    if (connections.isEmpty()) {
      return listOf(EngineCandidate(
        name = ContainerEnginePodmanBundle.message("podman.candidate.default.name"),
        providerId = PODMAN_PROVIDER_ID,
        accessEnvironment = accessEnvironment,
        parameters = PodmanConnectionParameters().toMap(),
      ))
    }
    return connections.map { connection ->
      EngineCandidate(
        name = ContainerEnginePodmanBundle.message("podman.candidate.name", connection.name),
        providerId = PODMAN_PROVIDER_ID,
        accessEnvironment = accessEnvironment,
        parameters = PodmanConnectionParameters(connection = connection.name).toMap(),
      )
    }
  }

  override suspend fun operations(connection: EngineConnection): EngineResult<ContainerOperations> =
    firstConnectorOperations(connection, { ContainerEnginePodmanBundle.message("podman.no.connector") })
}
