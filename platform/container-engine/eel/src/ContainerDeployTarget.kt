// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.eel.impl

import com.intellij.openapi.util.NlsSafe
import com.intellij.platform.containerEngine.ContainerExecRequest
import com.intellij.platform.containerEngine.ContainerOperations
import com.intellij.platform.containerEngine.ContainerRef
import com.intellij.platform.containerEngine.ContainerSnapshot
import com.intellij.platform.containerEngine.ContainerState
import com.intellij.platform.containerEngine.EngineConnection
import com.intellij.platform.containerEngine.EngineConnectionKey
import com.intellij.platform.containerEngine.EngineConnectionKeys
import com.intellij.platform.containerEngine.EngineProvider
import com.intellij.platform.containerEngine.EngineProviderId
import com.intellij.platform.containerEngine.EngineResult
import com.intellij.platform.containerEngine.eel.ContainerEelDescriptor
import com.intellij.platform.containerEngine.eel.impl.ContainerEelUnavailableException.Reason
import com.intellij.platform.eel.EelProcess
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import org.jetbrains.annotations.Nls
import kotlin.time.Duration

/**
 * The sources of a deployment. Production code uses [PlatformContainerDeployEnvironment]. A test gives fakes.
 *
 * The key of an engine names it by its environment and its context, see [EngineConnectionKeys].
 */
internal interface ContainerDeployEnvironment {
  /**
   * Lists the engines of the providers in the local environment, one for each provider, and runs [listing] for each one.
   * The engine of a provider uses the tool default. A provider without an executable gives no engine.
   * A tool that gives no answer gives a failed engine, see [LocalEngine.failure].
   * [listing] starts for an engine when the tool default of its own provider is known.
   *
   * @param discoveryTimeout the limit of each call of a tool default.
   * @return the engines in the order of the providers, each with the result of [listing].
   */
  suspend fun <R> listEngines(discoveryTimeout: Duration, listing: suspend (LocalEngine) -> R): List<Pair<LocalEngine, R>>

  /**
   * Returns the connection for [key] of a container root path of the provider [providerId], or null when it has none.
   * The function does no I/O. See [resolveConnectionByKey].
   */
  suspend fun resolveConnection(providerId: EngineProviderId, key: EngineConnectionKey): EngineConnection?

  fun findProvider(id: EngineProviderId): EngineProvider?

  /**
   * Gives a value when a tool default changes: a refresh gave another current context than the one that a listing used before.
   * The default gives no value. A tab merges it into its root changes.
   */
  val toolDefaultChanges: Flow<Unit>
    get() = emptyFlow()

  /**
   * Drops the failure that the environment kept for the tool default of [providerId].
   * An explicit retry of the user calls it before the next [listEngines], so the listing calls the tool again.
   * The default does nothing.
   */
  fun retryToolDefault(providerId: EngineProviderId) {}
}

/**
 * A running container with the operations of its connection, as [resolveDeployTarget] found it.
 *
 * @property container the reference with the full container ID from the inspect operation.
 * @property name the container name from the inspect operation, or the short container ID when the name is empty.
 * @property engineName the name of the engine without its context, for example `Docker`. A failure text uses it.
 */
internal class ContainerDeployTarget(
  val descriptor: ContainerEelDescriptor,
  val connection: EngineConnection,
  val operations: ContainerOperations,
  val container: ContainerRef,
  val name: @NlsSafe String,
  val engineName: @NlsSafe String,
)

/**
 * The process that the deployment starts in the container: `/bin/sh` with the configured user and directory of the container.
 * The CLI connectors start it with `exec -i` and without a TTY.
 */
internal val SHELL_EXEC_REQUEST: ContainerExecRequest =
  ContainerExecRequest(argv = listOf("/bin/sh"), user = null, workingDirectory = null, environment = emptyMap())

/**
 * A container in any state with the operations of its connection, as [resolveContainer] found it.
 *
 * @property snapshot the result of the inspect operation. Its reference has the full container ID.
 * @property engineName the name of the engine without its context, for example `Docker`.
 */
internal class ResolvedContainer(
  val descriptor: ContainerEelDescriptor,
  val connection: EngineConnection,
  val operations: ContainerOperations,
  val snapshot: ContainerSnapshot,
  val engineName: @NlsSafe String,
) {
  /** The container name from the inspect operation, or the short container ID when the name is empty. */
  val name: @NlsSafe String
    get() = snapshot.name.removePrefix("/").ifEmpty { descriptor.containerId }
}

/**
 * Resolves the connection of [descriptor] with [ContainerDeployEnvironment.resolveConnection], gets its operations,
 * and inspects the container by the short ID. The container can be in any state.
 *
 * The function resolves the connection on each call.
 * It does not retry an operation. The only engine operation is one inspect operation.
 *
 * The engine resolves the short ID as a container name first, and then as the start of a container ID.
 * So the function requires that the full ID of the inspected container starts with the short ID.
 * An engine gives [EngineResult.MissingContainer] for a short ID that more than one container has. The function never picks one.
 *
 * The function first checks that the key of the descriptor has the form of this version of the IDE.
 * A key of an earlier version gives [Reason.OUTDATED_PATH], and the function calls neither the provider nor the engine.
 *
 * @throws ContainerEelUnavailableException when the key is outdated, or the connection, the provider or the container is absent.
 */
internal suspend fun resolveContainer(descriptor: ContainerEelDescriptor, environment: ContainerDeployEnvironment): ResolvedContainer {
  val connectionKey = checkNotNull(descriptor.connectionKey) { "The descriptor $descriptor names no engine connection" }
  if (!EngineConnectionKeys.hasCurrentFormat(connectionKey)) {
    throw unavailable(Reason.OUTDATED_PATH, ContainerEngineEelBundle.message("container.outdated.path"))
  }
  val provider = environment.findProvider(descriptor.providerId)
                 ?: throw unavailable(
                   Reason.PROVIDER_NOT_FOUND,
                   ContainerEngineEelBundle.message("container.provider.not.found", descriptor.providerId.value),
                 )
  val connection = environment.resolveConnection(descriptor.providerId, connectionKey)
                   ?: throw unavailable(
                     Reason.CONNECTION_NOT_FOUND,
                     ContainerEngineEelBundle.message("container.connection.not.found"),
                   )
  val operations = provider.operations(connection).valueOrThrow(connection, descriptor, provider.displayName)
  val inspected = operations.inspect(ContainerRef(connection.providerId, descriptor.containerId))
  val snapshot = inspected.valueOrThrow(connection, descriptor, provider.displayName)
  if (snapshot.ref.providerId != connection.providerId || !snapshot.ref.nativeKey.startsWith(descriptor.containerId)) {
    // The engine found a container with the short ID as its name.
    throw missingContainer(connection, descriptor)
  }
  return ResolvedContainer(descriptor, connection, operations, snapshot, provider.displayName)
}

/**
 * Resolves the container of [descriptor] with [resolveContainer] and requires that it runs.
 *
 * @throws ContainerEelUnavailableException when the connection, the provider or the container is absent, or the container does not run.
 */
internal suspend fun resolveDeployTarget(descriptor: ContainerEelDescriptor, environment: ContainerDeployEnvironment): ContainerDeployTarget {
  val resolved = resolveContainer(descriptor, environment)
  val snapshot = resolved.snapshot
  when (snapshot.state) {
    ContainerState.RUNNING -> Unit
    ContainerState.NOT_RUNNING -> throw unavailable(
      Reason.NOT_RUNNING,
      ContainerEngineEelBundle.message("container.not.running", snapshot.name.ifEmpty { descriptor.containerId }, resolved.connection.name),
    )
  }
  return ContainerDeployTarget(descriptor, resolved.connection, resolved.operations, snapshot.ref, resolved.name, resolved.engineName)
}

/**
 * Starts [SHELL_EXEC_REQUEST] in the container with the full container ID. The caller owns the process.
 *
 * @throws ContainerEelUnavailableException when the engine cannot start the process.
 */
internal suspend fun ContainerDeployTarget.openShell(): EelProcess =
  operations.exec(container, SHELL_EXEC_REQUEST).valueOrThrow(connection, descriptor, engineName)

/**
 * Returns the value of a [EngineResult.Success], and throws [ContainerEelUnavailableException] with the reason of each other result.
 * [engineName] is the name of the engine without its context. A failure text uses it.
 */
internal fun <T> EngineResult<T>.valueOrThrow(
  connection: EngineConnection,
  descriptor: ContainerEelDescriptor,
  engineName: String,
): T =
  when (this) {
    is EngineResult.Success -> value
    EngineResult.Unsupported -> throw unavailable(
      Reason.UNSUPPORTED,
      ContainerEngineEelBundle.message("container.operation.unsupported", connection.name),
    )
    is EngineResult.MissingPrerequisite -> throw ContainerEelUnavailableException(Reason.MISSING_PREREQUISITE, toContainerFailure(), null)
    EngineResult.MissingContainer -> throw missingContainer(connection, descriptor)
    is EngineResult.Failure -> throw ContainerEelUnavailableException(Reason.FAILURE, toContainerFailure(engineName), null)
  }

/**
 * Returns true when the result of an inspect operation shows that the container stopped or that somebody removed it.
 * A null result is an inspect operation that did not end in time.
 */
internal fun isStoppedContainer(inspected: EngineResult<ContainerSnapshot>?): Boolean =
  when (inspected) {
    null -> false
    is EngineResult.Success -> when (inspected.value.state) {
      ContainerState.RUNNING -> false
      ContainerState.NOT_RUNNING -> true
    }
    EngineResult.MissingContainer -> true
    EngineResult.Unsupported, is EngineResult.MissingPrerequisite, is EngineResult.Failure -> false
  }

internal fun missingContainer(connection: EngineConnection, descriptor: ContainerEelDescriptor): ContainerEelUnavailableException =
  unavailable(Reason.MISSING_CONTAINER, ContainerEngineEelBundle.message("container.not.found", descriptor.containerId, connection.name))

private fun unavailable(reason: Reason, message: @Nls String): ContainerEelUnavailableException =
  ContainerEelUnavailableException(reason, message, null)
