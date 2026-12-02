// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.eel.impl

import com.intellij.openapi.util.NlsSafe
import com.intellij.platform.containerEngine.ContainerExecRequest
import com.intellij.platform.containerEngine.ContainerOperations
import com.intellij.platform.containerEngine.ContainerRef
import com.intellij.platform.containerEngine.ContainerSnapshot
import com.intellij.platform.containerEngine.ContainerState
import com.intellij.platform.containerEngine.EngineConnection
import com.intellij.platform.containerEngine.EngineConnectionList
import com.intellij.platform.containerEngine.EngineProvider
import com.intellij.platform.containerEngine.EngineProviderId
import com.intellij.platform.containerEngine.EngineResult
import com.intellij.platform.containerEngine.eel.ContainerEelDescriptor
import com.intellij.platform.containerEngine.eel.impl.ContainerEelUnavailableException.Reason
import com.intellij.platform.eel.EelProcess
import org.jetbrains.annotations.Nls

/** The sources of a deployment. Production code uses [PlatformContainerDeployEnvironment]. A test gives fakes. */
internal interface ContainerDeployEnvironment {
  /** Returns the saved connections at the moment of the call, or null when the IDE has no [EngineConnectionList]. */
  fun connections(): List<EngineConnection>?

  fun findProvider(id: EngineProviderId): EngineProvider?
}

/** Reads the application service [EngineConnectionList] and the extension point of [EngineProvider]. */
internal object PlatformContainerDeployEnvironment : ContainerDeployEnvironment {
  override fun connections(): List<EngineConnection>? = EngineConnectionList.getInstanceOrNull()?.connections?.value

  override fun findProvider(id: EngineProviderId): EngineProvider? = EngineProvider.find(id)
}

/**
 * A running container with the operations of its connection, as [resolveDeployTarget] found it.
 *
 * @property container the reference with the full container ID from the inspect operation.
 * @property name the container name from the inspect operation, or the short container ID when the name is empty.
 */
internal class ContainerDeployTarget(
  val descriptor: ContainerEelDescriptor,
  val connection: EngineConnection,
  val operations: ContainerOperations,
  val container: ContainerRef,
  val name: @NlsSafe String,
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
 */
internal class ResolvedContainer(
  val descriptor: ContainerEelDescriptor,
  val connection: EngineConnection,
  val operations: ContainerOperations,
  val snapshot: ContainerSnapshot,
) {
  /** The container name from the inspect operation, or the short container ID when the name is empty. */
  val name: @NlsSafe String
    get() = snapshot.name.removePrefix("/").ifEmpty { descriptor.containerId }
}

/**
 * Finds the connection of [descriptor] in the saved connections, gets its operations and inspects the container by the short ID.
 * The container can be in any state.
 *
 * The function reads the connections on each call, so a caller uses the last edit of the connection.
 * It does not retry an operation. The only engine operation is one inspect operation.
 *
 * The engine resolves the short ID as a container name first, and then as the start of a container ID.
 * So the function requires that the full ID of the inspected container starts with the short ID.
 * An engine gives [EngineResult.MissingContainer] for a short ID that more than one container has. The function never picks one.
 *
 * @throws ContainerEelUnavailableException when the connection, the provider or the container is absent.
 */
internal suspend fun resolveContainer(descriptor: ContainerEelDescriptor, environment: ContainerDeployEnvironment): ResolvedContainer {
  val connectionId = checkNotNull(descriptor.connectionId) { "The descriptor $descriptor names no engine connection" }
  val connections = environment.connections()
                    ?: throw unavailable(Reason.CONNECTION_NOT_FOUND, ContainerEngineEelBundle.message("container.connections.unavailable"))
  val connection = connections.firstOrNull { it.id == connectionId }
                   ?: throw unavailable(Reason.CONNECTION_NOT_FOUND, ContainerEngineEelBundle.message("container.connection.not.found", connectionId.value))
  if (connection.providerId != descriptor.providerId) {
    throw unavailable(
      Reason.PROVIDER_MISMATCH,
      ContainerEngineEelBundle.message("container.provider.mismatch", connection.name, connection.providerId.value, descriptor.providerId.value),
    )
  }
  val provider = environment.findProvider(connection.providerId)
                 ?: throw unavailable(
                   Reason.PROVIDER_NOT_FOUND,
                   ContainerEngineEelBundle.message("container.provider.not.found", connection.name, connection.providerId.value),
                 )
  val operations = provider.operations(connection).valueOrThrow(connection, descriptor)
  val snapshot = operations.inspect(ContainerRef(connection.providerId, descriptor.containerId)).valueOrThrow(connection, descriptor)
  if (snapshot.ref.providerId != connection.providerId || !snapshot.ref.nativeKey.startsWith(descriptor.containerId)) {
    // The engine found a container with the short ID as its name.
    throw missingContainer(connection, descriptor)
  }
  return ResolvedContainer(descriptor, connection, operations, snapshot)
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
  return ContainerDeployTarget(descriptor, resolved.connection, resolved.operations, snapshot.ref, resolved.name)
}

/**
 * Starts [SHELL_EXEC_REQUEST] in the container with the full container ID. The caller owns the process.
 *
 * @throws ContainerEelUnavailableException when the engine cannot start the process.
 */
internal suspend fun ContainerDeployTarget.openShell(): EelProcess =
  operations.exec(container, SHELL_EXEC_REQUEST).valueOrThrow(connection, descriptor)

/**
 * Returns the value of a [EngineResult.Success], and throws [ContainerEelUnavailableException] with the reason of each other result.
 */
internal fun <T> EngineResult<T>.valueOrThrow(connection: EngineConnection, descriptor: ContainerEelDescriptor): T =
  when (this) {
    is EngineResult.Success -> value
    EngineResult.Unsupported -> throw unavailable(
      Reason.UNSUPPORTED,
      ContainerEngineEelBundle.message("container.operation.unsupported", connection.name),
    )
    is EngineResult.MissingPrerequisite -> throw unavailable(Reason.MISSING_PREREQUISITE, reason)
    EngineResult.MissingContainer -> throw missingContainer(connection, descriptor)
    is EngineResult.Failure -> throw ContainerEelUnavailableException(Reason.FAILURE, toContainerFailure(connection), null)
  }

/** Returns the failure of an engine operation of [connection], with the exit code in the headline and the end of the stderr in the details. */
internal fun EngineResult.Failure.toContainerFailure(connection: EngineConnection): ContainerFailure =
  ContainerFailure(
    summaryOf(Reason.FAILURE),
    when (val code = exitCode) {
      null -> ContainerEngineEelBundle.message("container.engine.failed.no.exit.code", connection.name)
      else -> ContainerEngineEelBundle.message("container.engine.failed", connection.name, code.toString())
    },
    outputTail(stderr),
  )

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
