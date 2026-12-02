// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("EelDescriptorEquality")

package com.intellij.platform.containerEngine.eel.impl

import com.intellij.openapi.components.serviceAsync
import com.intellij.platform.containerEngine.eel.ContainerEelDescriptor
import com.intellij.platform.eel.EelApi
import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.EelUnavailableException
import com.intellij.platform.ijent.IjentExecFileProvider
import com.intellij.platform.ijent.IjentMachine
import com.intellij.platform.ijent.IjentSession
import com.intellij.platform.ijent.IjentSessionState
import com.intellij.platform.ijent.ParentOfIjentScopes
import com.intellij.platform.ijent.currentCoroutineDispatcher
import com.intellij.platform.ijent.spi.IjentSessionProvider
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.NonNls

/** Starts one IJent session in a running container. Production code uses [StrategyContainerSessionStarter]. A test gives a fake. */
internal fun interface ContainerSessionStarter {
  /** @throws EelUnavailableException when the deployment fails. */
  suspend fun start(target: ContainerDeployTarget, scope: ParentOfIjentScopes): IjentSession

  /** Deploys IJent with [ContainerDeployingStrategy] and connects to it with the [IjentSessionProvider] of the application. */
  object StrategyContainerSessionStarter : ContainerSessionStarter {
    override suspend fun start(target: ContainerDeployTarget, scope: ParentOfIjentScopes): IjentSession {
      val strategy = ContainerDeployingStrategy(target, scope, currentCoroutineDispatcher(), serviceAsync<IjentExecFileProvider>())
      return strategy.createIjentSession(serviceAsync<IjentSessionProvider>())
    }
  }
}

/**
 * The IJent machine of one container of a saved engine connection. [descriptor] is its only descriptor.
 *
 * The construction and [ijentSessionState] do no I/O. Only [toEelApi] and [getIjentSession] deploy IJent.
 *
 * The session has the states of [IjentSessionState]. [ijentSessionState] holds the state, and only the deployment under the mutex changes it:
 * - [IjentSessionState.NotDeployed]: no session yet, or the last deployment was cancelled. The next call deploys.
 * - [IjentSessionState.Deploying]: one caller deploys. The other callers wait for the mutex and then get the same session.
 * - [IjentSessionState.Deployed]: the session of the last deployment. When the session is not running any more,
 *   the next call deploys a new session.
 * - [IjentSessionState.Failed]: the last deployment failed. The next call deploys again. The machine never retries by itself.
 *
 * Each deployment reads the saved connection again and inspects the container again.
 * When the deployment shell or the remote agent exits, the deployment throws a [ContainerEelUnavailableException]
 * with the cause and the stderr, see [agentExitFailureOrNull].
 * The scope of the sessions is [scope], a child scope of the resolver. Its cancellation ends the sessions.
 */
@ApiStatus.Internal
class ContainerEelMachine internal constructor(
  val descriptor: ContainerEelDescriptor,
  private val scope: ParentOfIjentScopes,
  private val environment: ContainerDeployEnvironment,
  private val starter: ContainerSessionStarter,
) : IjentMachine {
  private val sessionMutex = Mutex()

  private val state = MutableStateFlow<IjentSessionState>(IjentSessionState.NotDeployed)

  override val ijentSessionState: StateFlow<IjentSessionState> = state.asStateFlow()

  override val internalName: String = ContainerEelRoots.internalName(descriptor)

  override val name: @NonNls String
    get() = descriptor.name

  override val isConnected: Boolean
    get() = runningSessionOrNull() != null

  @Throws(EelUnavailableException::class)
  override suspend fun toEelApi(descriptor: EelDescriptor): EelApi {
    check(ownsDescriptor(descriptor)) { "Wrong descriptor: $descriptor for machine: $this" }
    return getIjentSession(scope).getIjentInstance(descriptor)
  }

  @Throws(EelUnavailableException::class)
  override suspend fun getIjentSession(sessionScope: ParentOfIjentScopes): IjentSession =
    runningSessionOrNull() ?: sessionMutex.withLock {
      runningSessionOrNull() ?: deploy(sessionScope)
    }

  /** Runs under [sessionMutex]. */
  private suspend fun deploy(sessionScope: ParentOfIjentScopes): IjentSession {
    state.value = IjentSessionState.Deploying
    try {
      val target = resolveDeployTarget(descriptor, environment)
      val session = try {
        starter.start(target, sessionScope)
      }
      catch (e: EelUnavailableException) {
        throw agentExitFailureOrNull(e, target) ?: e
      }
      state.value = IjentSessionState.Deployed(session)
      return session
    }
    catch (e: Throwable) {
      // A cancelled caller leaves no failure, so the next caller deploys at once.
      state.value = if (currentCoroutineContext().isActive) IjentSessionState.Failed(e) else IjentSessionState.NotDeployed
      throw e
    }
  }

  private fun runningSessionOrNull(): IjentSession? =
    when (val current = state.value) {
      is IjentSessionState.Deployed -> current.session.takeIf { it.isRunning }
      IjentSessionState.NotDeployed, IjentSessionState.Deploying, is IjentSessionState.Failed -> null
    }

  override fun ownsDescriptor(descriptor: EelDescriptor): Boolean = descriptor == this.descriptor

  override fun equals(other: Any?): Boolean {
    if (this === other) return true
    if (javaClass != other?.javaClass) return false

    other as ContainerEelMachine

    return descriptor == other.descriptor
  }

  override fun hashCode(): Int = descriptor.hashCode()

  override fun toString(): String = "ContainerEelMachine(${descriptor.rootPathString})"
}
