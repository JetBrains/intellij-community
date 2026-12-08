// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine

import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.util.NlsSafe
import com.intellij.platform.eel.EelDescriptor
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.Nls

/**
 * The owner of one container engine in the IDE.
 *
 * A provider owns the identity rules of its engine, the meaning of the connection parameters,
 * and the choice among its connectors.
 */
@ApiStatus.Internal
interface EngineProvider {
  val id: EngineProviderId

  val displayName: @Nls String

  /**
   * The name of the command line tool of the engine, for example `docker`, or null when the engine has no such tool.
   * The settings page shows it in the tag of the candidate with [EngineCandidate.isToolDefault].
   */
  val toolName: @NlsSafe String?
    get() = null

  /**
   * Returns the context in [parameters], or null when they have none. A blank context is the same as no context.
   * The context is the Docker context or the Podman system connection.
   * The default returns null, for an engine without contexts.
   */
  fun contextOf(parameters: Map<String, String>): String? = null

  /** Returns the connection parameters that hold [context]. A null or blank [context] gives an empty map. */
  fun parametersOfContext(context: String?): Map<String, String> = emptyMap()

  /** Returns the name that the IDE shows for the engine with [context]. A null [context] means no context. The function does no I/O. */
  fun displayNameOfContext(context: String?): @Nls String = context ?: displayName

  /**
   * Returns the context that the tool uses for a command without a context, or null when the engine has no named context.
   *
   * The tool runs in [accessEnvironment]. The function runs the executable of [parameters], or the default executable.
   * A [EngineResult.Success] with null means that the tool answered and the engine has no named context, like the native Podman engine.
   * Each other result tells why the tool gave no answer. [EngineResult.MissingPrerequisite.isExecutableAbsent] tells an absent tool.
   * The default reads the candidate with [EngineCandidate.isToolDefault] of [discover].
   * Without such a candidate, the default gives a [EngineResult.MissingPrerequisite].
   */
  suspend fun toolDefaultContext(accessEnvironment: EelDescriptor, parameters: Map<String, String>): EngineResult<String?> =
    when (val discovered = discover(accessEnvironment)) {
      is EngineResult.Success -> discovered.value.firstOrNull { it.isToolDefault }?.let { EngineResult.Success(contextOf(it.parameters)) }
                                 ?: EngineResult.MissingPrerequisite(
                                   ContainerEngineBundle.message("engine.tool.default.unknown", displayName)
                                 )
      else -> discovered.mapSuccess { null }
    }

  /**
   * Finds the engines that [accessEnvironment] can reach.
   * The settings page and the "Containers" tab of the file chooser call it. The resolution of a container root path does not.
   *
   * A [EngineResult.Success] with an empty list means that the tool of the engine answered and knows no engine.
   * Each other result tells why the discovery found nothing. For example, [EngineResult.MissingPrerequisite] has a localized reason
   * for an absent executable or a tool that did not answer in time.
   */
  suspend fun discover(accessEnvironment: EelDescriptor): EngineResult<List<EngineCandidate>>

  /**
   * Chooses a connector for [connection] and returns its operations.
   *
   * The provider chooses again on each call. The result is [EngineResult.MissingPrerequisite] when
   * the connection needs a connector that is not loaded.
   */
  suspend fun operations(connection: EngineConnection): EngineResult<ContainerOperations>

  companion object {
    val EP_NAME: ExtensionPointName<EngineProvider> = ExtensionPointName("com.intellij.platform.containerEngine.provider")

    fun find(id: EngineProviderId): EngineProvider? = EP_NAME.extensionList.firstOrNull { it.id == id }
  }
}

/**
 * One way of a provider to reach its engine: one access channel, for example the CLI or the API socket.
 *
 * Only first-party code registers a connector.
 */
@ApiStatus.Internal
interface EngineConnector {
  val providerId: EngineProviderId

  /** Returns the operations for [connection], or null when this connector cannot serve the connection. */
  suspend fun operations(connection: EngineConnection): ContainerOperations?

  companion object {
    val EP_NAME: ExtensionPointName<EngineConnector> = ExtensionPointName("com.intellij.platform.containerEngine.connector")

    fun of(providerId: EngineProviderId): List<EngineConnector> = EP_NAME.extensionList.filter { it.providerId == providerId }
  }
}

/**
 * Asks [connectors] in their order and returns the operations of the first connector that serves [connection].
 *
 * The result is [EngineResult.MissingPrerequisite] with [noConnectorReason] when no connector serves it.
 */
@ApiStatus.Internal
suspend fun EngineProvider.firstConnectorOperations(
  connection: EngineConnection,
  noConnectorReason: () -> @Nls String,
  connectors: List<EngineConnector> = EngineConnector.of(id),
): EngineResult<ContainerOperations> {
  for (connector in connectors) {
    connector.operations(connection)?.let { return EngineResult.Success(it) }
  }
  return EngineResult.MissingPrerequisite(noConnectorReason())
}
