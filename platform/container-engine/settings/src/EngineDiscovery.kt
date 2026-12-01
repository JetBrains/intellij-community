// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.settings

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.openapi.diagnostic.logger
import com.intellij.platform.containerEngine.EngineCandidate
import com.intellij.platform.containerEngine.EngineProvider
import com.intellij.platform.containerEngine.EngineProviderId
import com.intellij.platform.eel.EelDescriptor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

private val LOG = logger<EngineDiscovery>()

/**
 * Runs the discovery of each engine provider in an access environment, once for each access environment.
 *
 * Each provider runs in its own coroutine in [scope], so the providers run at the same time.
 * The cancellation of [scope] stops the discovery. A provider that fails gives no candidates.
 * Call [start] from one thread only.
 */
internal class EngineDiscovery(
  private val scope: CoroutineScope,
  private val providers: () -> List<EngineProvider>,
) {
  private val started = HashSet<EelDescriptor>()

  /**
   * Starts the discovery in [accessEnvironment], when it did not start before.
   * [onDiscovered] gets the result of each provider in the coroutine of that provider.
   */
  fun start(
    accessEnvironment: EelDescriptor,
    onDiscovered: suspend (EelDescriptor, EngineProviderId, List<EngineCandidate>) -> Unit,
  ) {
    if (!started.add(accessEnvironment)) return
    for (provider in providers()) {
      scope.launch {
        onDiscovered(accessEnvironment, provider.id, discover(provider, accessEnvironment))
      }
    }
  }
}

private suspend fun discover(provider: EngineProvider, accessEnvironment: EelDescriptor): List<EngineCandidate> =
  try {
    provider.discover(accessEnvironment).filter { it.providerId == provider.id && it.accessEnvironment == accessEnvironment }
  }
  catch (e: Throwable) {
    rethrowControlFlowException(e)
    LOG.warn("The discovery of ${provider.id} in ${accessEnvironment.name} failed", e)
    emptyList()
  }
