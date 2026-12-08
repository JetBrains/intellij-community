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

  override fun contextOf(parameters: Map<String, String>): String? = PodmanConnectionParameters.of(parameters).connection

  override fun parametersOfContext(context: String?): Map<String, String> =
    PodmanConnectionParameters(connection = context?.takeIf { it.isNotBlank() }).toMap()

  override fun displayNameOfContext(context: String?): String =
    if (context == null) {
      ContainerEnginePodmanBundle.message("podman.candidate.default.name")
    }
    else {
      ContainerEnginePodmanBundle.message("podman.candidate.name", context)
    }

  /**
   * Returns one candidate for each system connection of `podman system connection list`.
   * The default system connection is the default of the tool.
   * Without a system connection, the result is one candidate for the native engine, and it is the default of the tool.
   * A CLI that is absent, fails or does not answer gives the result of the launcher or of the parser.
   */
  override suspend fun discover(accessEnvironment: EelDescriptor): EngineResult<List<EngineCandidate>> =
    listConnections(accessEnvironment, PodmanCli.DEFAULT_EXECUTABLE).mapSuccess { connections ->
      if (connections.isEmpty()) {
        listOf(candidate(accessEnvironment, null, isToolDefault = true))
      }
      else {
        connections.map { connection -> candidate(accessEnvironment, connection.name, isToolDefault = connection.default) }
      }
    }

  /**
   * Runs the same `podman system connection list` as [discover], with the executable of [parameters].
   * The result is null for the native engine, which has no system connection.
   * A list with system connections and without a default is a [EngineResult.MissingPrerequisite].
   */
  override suspend fun toolDefaultContext(accessEnvironment: EelDescriptor, parameters: Map<String, String>): EngineResult<String?> {
    val executable = PodmanConnectionParameters.of(parameters).executable ?: PodmanCli.DEFAULT_EXECUTABLE
    return when (val listed = listConnections(accessEnvironment, executable)) {
      is EngineResult.Success -> when {
        listed.value.isEmpty() -> EngineResult.Success(null)
        else -> listed.value.firstOrNull { it.default }?.let { EngineResult.Success(it.name) }
                ?: EngineResult.MissingPrerequisite(ContainerEnginePodmanBundle.message("podman.tool.default.unknown", executable))
      }
      else -> listed.mapSuccess { null }
    }
  }

  private fun candidate(accessEnvironment: EelDescriptor, context: String?, isToolDefault: Boolean) = EngineCandidate(
    name = displayNameOfContext(context),
    providerId = PODMAN_PROVIDER_ID,
    accessEnvironment = accessEnvironment,
    parameters = parametersOfContext(context),
    isToolDefault = isToolDefault,
  )

  private suspend fun listConnections(accessEnvironment: EelDescriptor, executable: String): EngineResult<List<PodmanSystemConnection>> =
    launcher.runAndParse(accessEnvironment, executable, PodmanCli.connectionListArguments(), PodmanCli::parseConnections)

  override suspend fun operations(connection: EngineConnection): EngineResult<ContainerOperations> =
    firstConnectorOperations(connection, { ContainerEnginePodmanBundle.message("podman.no.connector") })
}
