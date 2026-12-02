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

/** The ID of an [EngineConnection]. It does not change when the user renames or edits the connection. */
@ApiStatus.Internal
@JvmInline
value class EngineConnectionId(val value: String) {
  override fun toString(): String = value
}

/**
 * The saved IDE configuration that addresses one engine instance.
 *
 * The value is immutable and holds configuration only. It holds no runtime state.
 *
 * @property name the name that the user gave.
 * @property accessEnvironment the Eel environment from which a connector uses its access channel.
 * Docker in WSL is the Docker provider with a WSL distribution here. It is not a kind of connection.
 * @property parameters the connection parameters. Only the provider with [providerId] reads their values.
 */
@ApiStatus.Internal
data class EngineConnection(
  val id: EngineConnectionId,
  val name: @NlsSafe String,
  val providerId: EngineProviderId,
  val accessEnvironment: EelDescriptor,
  val parameters: Map<String, String>,
)

/**
 * An engine that discovery found. It becomes an [EngineConnection] only when the user selects or saves it.
 *
 * @property isToolDefault true when the tool of the engine uses this engine for a command without a selector.
 * For Docker, it is the current context. For Podman, it is the default system connection.
 * A provider that cannot know it gives false.
 */
@ApiStatus.Internal
data class EngineCandidate(
  val name: @Nls String,
  val providerId: EngineProviderId,
  val accessEnvironment: EelDescriptor,
  val parameters: Map<String, String>,
  val isToolDefault: Boolean = false,
)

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
