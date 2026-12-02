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
   * Finds the engines that [accessEnvironment] can reach. Only the settings page and a chooser call it.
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
