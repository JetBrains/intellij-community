// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.podman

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

/** The provider of the Podman engine. An engine instance is the engine of one system connection, or the native engine. */
internal class PodmanEngineProvider(private val launcher: EngineCliLauncher = EelEngineCliLauncher) : EngineProvider {
  override val id: EngineProviderId
    get() = PODMAN_PROVIDER_ID

  override val displayName: @Nls String
    get() = ContainerEnginePodmanBundle.message("podman.provider.name")

  override val contextNoun: @Nls String
    get() = ContainerEnginePodmanBundle.message("podman.context.noun")

  override val toolName: String
    get() = PodmanCli.DEFAULT_EXECUTABLE

  override fun connectionParameters(context: String?, executable: String?): Map<String, String> =
    PodmanConnectionParameters(
      executable = executable?.takeIf { it.isNotBlank() },
      connection = context?.takeIf { it.isNotBlank() },
    ).toMap()

  /**
   * Returns one context for each system connection of `podman system connection list`, with the executable of [parameters].
   * The default system connection is the current context. Without a system connection, the list is empty.
   */
  override suspend fun listContexts(accessEnvironment: EelDescriptor, parameters: Map<String, String>): EngineResult<List<EngineContext>> {
    val executable = PodmanConnectionParameters.of(parameters).executable ?: PodmanCli.DEFAULT_EXECUTABLE
    return listConnections(accessEnvironment, executable).mapSuccess { connections ->
      connections.map { EngineContext(name = it.name, endpoint = it.uri, isCurrent = it.default) }
    }
  }

  private suspend fun listConnections(accessEnvironment: EelDescriptor, executable: String): EngineResult<List<PodmanSystemConnection>> =
    launcher.runAndParse(accessEnvironment, executable, PodmanCli.connectionListArguments(), PodmanCli::parseConnections)

  override suspend fun operations(connection: EngineConnection): EngineResult<ContainerOperations> =
    firstConnectorOperations(connection, { ContainerEnginePodmanBundle.message("podman.no.connector") })
}
