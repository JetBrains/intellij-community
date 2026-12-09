// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.eel.impl

import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.EelUnavailableException
import com.intellij.platform.eel.convertToJVMProcess
import com.intellij.platform.eel.provider.withEelApi
import com.intellij.platform.ijent.IjentExecFileProvider
import com.intellij.platform.ijent.IjentScope
import com.intellij.platform.ijent.ParentOfIjentScopes
import com.intellij.platform.ijent.spi.IjentDeployingOverShellProcessStrategy
import com.intellij.platform.ijent.spi.IjentSessionProcessMediator
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.nio.file.Path

/**
 * Deploys IJent into a running container through [com.intellij.platform.containerEngine.ContainerOperations.exec] of its connection.
 *
 * The strategy starts `/bin/sh` in the container with [openShell]. The SPI detects the target platform through that shell
 * and streams the IJent binary through it, because [mapPath] returns null. A container without `/bin/sh` cannot work.
 * `docker exec` and `podman exec` start the argv directly, so the shell dialect is known, and the strategy needs no shell bootstrap.
 *
 * The SPI needs a [Process]. [createShellProcess] converts the [com.intellij.platform.eel.EelProcess] of the exec operation with
 * [convertToJVMProcess]. For a local access environment, the result is the raw `java.lang.ProcessImpl`, and for an IJent access
 * environment, an `IjentChildProcessAdapter`. The SPI accepts both. Both keep the streams binary.
 *
 * The exec process runs in the access environment of the connection, and the launcher of the exec operation holds no lease on it.
 * So [createShellProcessFacade] holds a lease on that environment with [withEelApi] in the IJent process scope, before the exec operation.
 * The lease ends when the IJent session ends.
 *
 * One strategy starts one IJent session.
 */
internal class ContainerDeployingStrategy(
  private val target: ContainerDeployTarget,
  scope: ParentOfIjentScopes,
  dispatcher: CoroutineDispatcher,
  override val ijentExecFileProvider: IjentExecFileProvider,
) : IjentDeployingOverShellProcessStrategy.JavaProcessBasedStrategy(scope, dispatcher, ijentLabel(target)) {
  @Volatile
  private var ijentProcessScope: IjentScope? = null

  override suspend fun mapPath(path: Path): String? = null

  override suspend fun createShellProcessFacade(ijentProcessScope: IjentScope): IjentSessionProcessMediator.ProcessFacade {
    this.ijentProcessScope = ijentProcessScope
    holdLease(ijentProcessScope, target.connection.accessEnvironment)
    return super.createShellProcessFacade(ijentProcessScope)
  }

  /** Once this function returns, the SPI owns the process. A cancellation cannot stop the exec operation, so no process can leak. */
  override suspend fun createShellProcess(): Process =
    withContext(NonCancellable) {
      target.openShell().convertToJVMProcess()
    }

  /**
   * The exit is expected for the code 0, after a close of the session, and when the container does not run any more.
   * A stop or a removal of the container ends the exec process with a non-zero code. That is the intent of the user.
   */
  override suspend fun isExpectedProcessExit(exitCode: Int): Boolean {
    if (exitCode == 0 || ijentProcessScope?.s?.coroutineContext?.job?.isCancelled == true) return true
    val inspected = withTimeoutOrNull(IjentScope.DEAD_SESSION_RESOLVE_TIMEOUT / 2) {
      target.operations.inspect(target.container)
    }
    return isStoppedContainer(inspected)
  }
}

private fun ijentLabel(target: ContainerDeployTarget): String =
  "Container ${target.descriptor.providerId}:${target.descriptor.containerId}@${target.descriptor.connectionKey}"

/**
 * Starts a lease on [accessEnvironment] in [ijentProcessScope] and returns when the lease is active.
 * The destruction of [ijentProcessScope] cancels the coroutine of the lease, and the lease ends.
 *
 * @throws EelUnavailableException when the IDE cannot reach [accessEnvironment].
 */
private suspend fun holdLease(ijentProcessScope: IjentScope, accessEnvironment: EelDescriptor) {
  val leased = CompletableDeferred<Unit>()
  ijentProcessScope.s.launch {
    try {
      accessEnvironment.withEelApi {
        leased.complete(Unit)
        awaitCancellation()
      }
    }
    catch (e: EelUnavailableException) {
      leased.completeExceptionally(e)
    }
    finally {
      // Only a bug or a cancellation can end the coroutine before the lease starts. The call does nothing when the deferred is complete.
      leased.completeExceptionally(IllegalStateException("The lease on $accessEnvironment ended before it started"))
    }
  }
  leased.await()
}
