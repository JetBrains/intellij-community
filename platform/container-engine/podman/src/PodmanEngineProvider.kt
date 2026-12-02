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
import com.intellij.platform.containerEngine.mapSuccess
import com.intellij.platform.containerEngine.runAndParse
import com.intellij.platform.eel.EelDescriptor
import org.jetbrains.annotations.Nls

/** The provider of the Podman engine. An engine instance is the engine of one system connection, or the native engine. */
internal class PodmanEngineProvider(private val launcher: EngineCliLauncher = EelEngineCliLauncher) : EngineProvider {
  override val id: EngineProviderId
    get() = PODMAN_PROVIDER_ID

  override val displayName: @Nls String
    get() = ContainerEnginePodmanBundle.message("podman.provider.name")

  override val toolName: String
    get() = PodmanCli.DEFAULT_EXECUTABLE

  /**
   * Returns one candidate for each system connection of `podman system connection list`.
   * The default system connection is the default of the tool.
   * Without a system connection, the result is one candidate for the native engine, and it is the default of the tool.
   * A CLI that is absent, fails or does not answer gives the result of the launcher or of the parser.
   */
  override suspend fun discover(accessEnvironment: EelDescriptor): EngineResult<List<EngineCandidate>> {
    val arguments = PodmanCli.connectionListArguments()
    val listed = launcher.runAndParse(accessEnvironment, PodmanCli.DEFAULT_EXECUTABLE, arguments, PodmanCli::parseConnections)
    return listed.mapSuccess { connections ->
      if (connections.isEmpty()) {
        listOf(EngineCandidate(
          name = ContainerEnginePodmanBundle.message("podman.candidate.default.name"),
          providerId = PODMAN_PROVIDER_ID,
          accessEnvironment = accessEnvironment,
          parameters = PodmanConnectionParameters().toMap(),
          isToolDefault = true,
        ))
      }
      else {
        connections.map { connection ->
          EngineCandidate(
            name = ContainerEnginePodmanBundle.message("podman.candidate.name", connection.name),
            providerId = PODMAN_PROVIDER_ID,
            accessEnvironment = accessEnvironment,
            parameters = PodmanConnectionParameters(connection = connection.name).toMap(),
            isToolDefault = connection.default,
          )
        }
      }
    }
  }

  override suspend fun operations(connection: EngineConnection): EngineResult<ContainerOperations> =
    firstConnectorOperations(connection, { ContainerEnginePodmanBundle.message("podman.no.connector") })
}
