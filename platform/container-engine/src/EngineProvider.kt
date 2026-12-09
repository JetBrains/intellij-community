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
   * The noun for a context of the tool in a text for the user: "context" for Docker, and "system connection" for Podman.
   * The default is "context".
   */
  val contextNoun: @Nls String
    get() = ContainerEngineBundle.message("engine.context.noun")

  /**
   * The name of the command line tool of the engine, for example `docker`, or null when the engine has no such tool.
   */
  val toolName: @NlsSafe String?
    get() = null

  /**
   * Returns the connection parameters that hold [context] and [executable]. A null or blank value is absent.
   * The default returns an empty map. Only the provider knows the keys of its parameters.
   */
  fun connectionParameters(context: String?, executable: String?): Map<String, String> = emptyMap()

  /**
   * Lists the contexts of the tool of the engine. The tool runs in [accessEnvironment].
   * The function runs the executable of [parameters], or the default executable.
   *
   * A [EngineResult.Success] with an empty list means that the tool answered and has no context.
   * Each other result tells why the tool gave no answer. The default returns [EngineResult.Unsupported].
   */
  suspend fun listContexts(accessEnvironment: EelDescriptor, parameters: Map<String, String>): EngineResult<List<EngineContext>> =
    EngineResult.Unsupported

  /**
   * Returns the context that the tool uses for a command without a context, or null when the engine has no named context.
   *
   * The tool runs in [accessEnvironment]. The function runs the executable of [parameters], or the default executable.
   * A [EngineResult.Success] with null means that the tool answered and the engine has no named context, like the native Podman engine.
   * Each other result tells why the tool gave no answer. [EngineResult.MissingPrerequisite.isExecutableAbsent] tells an absent tool.
   * The default reads [listContexts]. An empty list gives a null context. Else it gives the current context.
   * A list without a current context gives a [EngineResult.MissingPrerequisite].
   */
  suspend fun toolDefaultContext(accessEnvironment: EelDescriptor, parameters: Map<String, String>): EngineResult<String?> =
    when (val listed = listContexts(accessEnvironment, parameters)) {
      is EngineResult.Success -> toolDefaultOf(listed.value)
      EngineResult.Unsupported -> EngineResult.Unsupported
      is EngineResult.MissingPrerequisite -> listed
      EngineResult.MissingContainer -> EngineResult.MissingContainer
      is EngineResult.Failure -> listed
    }

  /**
   * Returns the tool default that [contexts] of a successful [listContexts] give. The rule of [toolDefaultContext] is this function.
   * An empty list gives a null context. Else the result is the current context, or a [EngineResult.MissingPrerequisite] without one.
   */
  fun toolDefaultOf(contexts: List<EngineContext>): EngineResult<String?> =
    when {
      contexts.isEmpty() -> EngineResult.Success(null)
      else -> contexts.firstOrNull { it.isCurrent }?.let { EngineResult.Success(it.name) }
              ?: EngineResult.MissingPrerequisite(
                ContainerEngineBundle.message("engine.tool.default.unknown", displayName, contextNoun),
                summary = ContainerEngineBundle.message("engine.summary.default.unknown", contextNoun),
              )
    }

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
  return EngineResult.MissingPrerequisite(noConnectorReason(), summary = ContainerEngineBundle.message("engine.summary.no.connector"))
}
