// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.settings

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.openapi.diagnostic.fileLogger
import com.intellij.platform.containerEngine.EngineCandidate
import com.intellij.platform.containerEngine.EngineProvider
import com.intellij.platform.containerEngine.EngineResult
import com.intellij.platform.containerEngine.mapSuccess
import com.intellij.platform.eel.EelDescriptor

private val LOG = fileLogger()

/**
 * Runs the discovery of [provider] in [accessEnvironment].
 *
 * The result holds only the candidates of [provider] in [accessEnvironment].
 * A provider that throws an exception gives a [EngineResult.Failure].
 */
internal suspend fun discoverCandidates(provider: EngineProvider, accessEnvironment: EelDescriptor): EngineResult<List<EngineCandidate>> =
  try {
    provider.discover(accessEnvironment).mapSuccess { candidates ->
      candidates.filter { it.providerId == provider.id && it.accessEnvironment == accessEnvironment }
    }
  }
  catch (e: Throwable) {
    rethrowControlFlowException(e)
    LOG.warn("The discovery of ${provider.id} in ${accessEnvironment.name} failed", e)
    EngineResult.Failure(null, e.message ?: e.javaClass.name)
  }
