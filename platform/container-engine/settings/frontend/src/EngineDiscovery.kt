// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.settings.frontend

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.openapi.diagnostic.logger
import com.intellij.platform.containerEngine.settings.shared.AccessEnvironmentDto
import com.intellij.platform.containerEngine.settings.shared.EngineDiscoveryDto
import com.intellij.platform.containerEngine.settings.shared.EngineProblemDto
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

private val LOG = logger<EngineDiscovery>()

/**
 * Starts the discovery of each engine provider in an access environment, once for each access environment.
 *
 * [discover] runs the discovery of one engine provider. The page gives
 * [com.intellij.platform.containerEngine.settings.shared.ContainerEngineSettingsApi.discover].
 * Each provider runs in its own coroutine in [scope], so the providers run at the same time.
 * The cancellation of [scope] stops the discovery. A call that throws an exception gives a failed CLI without an exit code.
 * Call [start] from one thread only.
 */
internal class EngineDiscovery(
  private val scope: CoroutineScope,
  private val discover: suspend (AccessEnvironmentDto, String) -> EngineDiscoveryDto,
) {
  private val started = HashSet<AccessEnvironmentDto>()

  /**
   * Starts the discovery of each provider of [providerIds] in [accessEnvironment], when it did not start before.
   *
   * [onStarted] gets each provider in the thread of the caller, before its coroutine starts.
   * [onDiscovered] gets the result of each provider in the coroutine of that provider.
   */
  fun start(
    accessEnvironment: AccessEnvironmentDto,
    providerIds: List<String>,
    onStarted: (AccessEnvironmentDto, String) -> Unit,
    onDiscovered: suspend (AccessEnvironmentDto, String, EngineDiscoveryDto) -> Unit,
  ) {
    if (!started.add(accessEnvironment)) return
    for (providerId in providerIds) {
      onStarted(accessEnvironment, providerId)
      scope.launch {
        onDiscovered(accessEnvironment, providerId, discoverOrFailure(accessEnvironment, providerId))
      }
    }
  }

  private suspend fun discoverOrFailure(accessEnvironment: AccessEnvironmentDto, providerId: String): EngineDiscoveryDto =
    try {
      discover(accessEnvironment, providerId)
    }
    catch (e: Throwable) {
      rethrowControlFlowException(e)
      LOG.warn("The discovery of $providerId in ${accessEnvironment.name} failed", e)
      EngineDiscoveryDto(emptyList(), EngineProblemDto.CliFailed(null, e.message ?: e.javaClass.name))
    }
}
