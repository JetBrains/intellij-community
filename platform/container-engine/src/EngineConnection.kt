// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine

import com.intellij.openapi.util.NlsSafe
import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.EelDescriptorWithIsolatedWorkspace
import com.intellij.platform.eel.provider.LocalEelDescriptor
import com.intellij.platform.eel.provider.equalsMayBeUsingMachine
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.Nls

/** The ID of an [EngineProvider]. One provider serves one container engine, for example Docker or Podman. */
@ApiStatus.Internal
@JvmInline
value class EngineProviderId(val value: String) {
  override fun toString(): String = value
}

/**
 * The key of an engine: its access environment and its context, see [EngineConnectionKeys].
 *
 * The root path of a container holds the key. It does not depend on any stored data.
 */
@ApiStatus.Internal
@JvmInline
value class EngineConnectionKey(val value: String) {
  override fun toString(): String = value
}

/**
 * The configuration that addresses one engine instance. The IDE builds it, see [localEngineConnection].
 *
 * The value is immutable and holds configuration only. It holds no runtime state.
 *
 * @property name the name that the IDE shows, see [engineDisplayName].
 * @property accessEnvironment the Eel environment from which a connector uses its access channel.
 * Docker in WSL is the Docker provider with a WSL distribution here. It is not a kind of connection.
 * @property parameters the connection parameters. Only the provider with [providerId] reads their values.
 */
@ApiStatus.Internal
data class EngineConnection(
  val name: @NlsSafe String,
  val providerId: EngineProviderId,
  val accessEnvironment: EelDescriptor,
  val parameters: Map<String, String>,
)

/**
 * A context of an engine tool: a Docker context or a Podman system connection.
 *
 * @property name the name of the context.
 * @property endpoint the endpoint that the context uses. The value is an empty string when the tool gives no endpoint.
 * @property isCurrent true when the tool uses this context for a command without a context.
 */
@ApiStatus.Internal
data class EngineContext(
  val name: @NlsSafe String,
  val endpoint: @NlsSafe String,
  val isCurrent: Boolean,
)

/**
 * Returns the name that the IDE shows for an engine: the engine name and the context name, with a middle dot between them.
 *
 * A null or blank [context] gives [engineName]. The function does no I/O.
 */
@ApiStatus.Internal
fun engineDisplayName(engineName: String, context: String?): @Nls String {
  val name = context?.takeIf { it.isNotBlank() } ?: return engineName
  return ContainerEngineBundle.message("engine.name.with.context", engineName, name)
}

/**
 * Returns the connection to the engine of [provider] in the local environment.
 *
 * The name is [engineDisplayName] of the provider name and [context]. The parameters come from [EngineProvider.connectionParameters].
 * The function does no I/O.
 */
@ApiStatus.Internal
fun localEngineConnection(provider: EngineProvider, context: String?, executable: String?): EngineConnection {
  return EngineConnection(
    name = engineDisplayName(provider.displayName, context),
    providerId = provider.id,
    accessEnvironment = LocalEelDescriptor,
    parameters = provider.connectionParameters(context, executable),
  )
}

/**
 * Returns true when code that works in [context] can use this connection.
 *
 * A container sees only the connections of its own environment, and no other context sees them.
 * A connection of the local environment applies to each other context.
 * A connection of another environment, for example a WSL distribution, applies to the local context and to its own environment.
 */
@ApiStatus.Internal
fun EngineConnection.appliesTo(context: EelDescriptor): Boolean =
  isApplicable(accessEnvironment, context) { first, second -> first.equalsMayBeUsingMachine(second) }

internal fun isApplicable(
  accessEnvironment: EelDescriptor,
  context: EelDescriptor,
  isSameEnvironment: (EelDescriptor, EelDescriptor) -> Boolean,
): Boolean {
  if (context is EelDescriptorWithIsolatedWorkspace || accessEnvironment is EelDescriptorWithIsolatedWorkspace) {
    return isSameEnvironment(accessEnvironment, context)
  }
  if (accessEnvironment == LocalEelDescriptor || context == LocalEelDescriptor) {
    return true
  }
  return isSameEnvironment(accessEnvironment, context)
}
