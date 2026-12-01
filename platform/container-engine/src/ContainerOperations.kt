// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine

import com.intellij.platform.eel.EelProcess
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.NonNls

/** The identity of one engine instance, as the engine reports it. It detects that a connection now reaches another instance. */
@ApiStatus.Internal
@JvmInline
value class EngineInstanceId(val value: String)

/**
 * An opaque reference to a container.
 *
 * @property nativeKey the key of the container in its engine. Docker and Podman use the full container ID.
 * Only the provider reads it. It survives a rename of the container.
 */
@ApiStatus.Internal
data class ContainerRef(val providerId: EngineProviderId, val nativeKey: @NonNls String)

@ApiStatus.Internal
enum class ContainerState {
  RUNNING,
  NOT_RUNNING,
}

/** The state of one container at the moment of a list or an inspect operation. */
@ApiStatus.Internal
data class ContainerSnapshot(
  val ref: ContainerRef,
  val name: @NonNls String,
  val state: ContainerState,
  val image: @NonNls String?,
)

/**
 * A process to start in a container.
 *
 * @property user the user of the process, or null for the configured user of the container.
 * @property workingDirectory a path in the container, or null for the configured directory of the container.
 */
@ApiStatus.Internal
data class ContainerExecRequest(
  val argv: List<String>,
  val user: String?,
  val workingDirectory: String?,
  val environment: Map<String, String>,
)

/**
 * The operations on one engine instance through one access channel.
 *
 * Each function propagates cancellation. No function retries an operation that has a side effect.
 */
@ApiStatus.Internal
interface ContainerOperations {
  suspend fun instanceId(): EngineResult<EngineInstanceId>

  suspend fun list(): EngineResult<List<ContainerSnapshot>>

  suspend fun inspect(container: ContainerRef): EngineResult<ContainerSnapshot>

  /**
   * Starts a process in [container]. The streams are binary and stay separate.
   *
   * The caller owns the returned process and must end it.
   * The result is a success also when the engine cannot start the process in the container.
   * The caller reads the exit code of the process.
   */
  suspend fun exec(container: ContainerRef, request: ContainerExecRequest): EngineResult<EelProcess>
}
