// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmName("WslIjentUtil")
@file:Suppress("RAW_RUN_BLOCKING")  // These functions are called by different legacy code, a ProgressIndicator is not always available.
@file:ApiStatus.Internal

package com.intellij.platform.ide.impl.wsl

import com.intellij.execution.wsl.WSLCommandLineOptions
import com.intellij.execution.wsl.WSLDistribution
import com.intellij.openapi.components.serviceAsync
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.registry.Registry
import com.intellij.platform.ijent.IjentLogger.CONN_MGR_LOG
import com.intellij.platform.ijent.IjentSession
import com.intellij.platform.ijent.ParentOfIjentScopes
import com.intellij.platform.ijent.currentCoroutineDispatcher
import com.intellij.platform.ijent.spi.IjentThreadPool
import com.intellij.platform.ijent.utils.guessVmIdOfWsl
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.ApiStatus

internal suspend fun WSLDistribution.createIjentSession(
  parentScope: ParentOfIjentScopes,
  project: Project?,
  ijentLabel: String,
  wslCommandLineOptionsModifier: (WSLCommandLineOptions) -> Unit = {},
): IjentSession.Posix {
  val ijentSession = WslIjentDeployingStrategy(
    scope = parentScope,
    currentDispatcher = currentCoroutineDispatcher(),
    ijentLabel = ijentLabel,
    distribution = this,
    project = project,
    wslCommandLineOptionsModifier = wslCommandLineOptionsModifier
  ).createIjentSession(serviceAsync())

  if (Registry.`is`("ijent.multiple.connections.mode")) {
    if (System.getProperty("ijent.wait.for.transport.initialization") == "true") {
      withContext(IjentThreadPool.coroutineContext) {
        initMultipleTransports(this@createIjentSession, ijentSession)
      }
    }
    else {
      @OptIn(DelicateCoroutinesApi::class)
      ijentSession.sessionCoroutineScope.s.launch { initMultipleTransports(this@createIjentSession, ijentSession) }
    }
  }

  return ijentSession
}

@OptIn(DelicateCoroutinesApi::class)
private suspend fun initMultipleTransports(wslDistribution: WSLDistribution, ijentSession: IjentSession.Posix) {
  if (!Registry.`is`("ijent.allow.hyperv.connection") || wslDistribution.version != 2) {
    CONN_MGR_LOG.info("Skipping Hyper-V transports for WSL distribution ${wslDistribution.id} because Hyper-V transports are disabled or unsupported")
    return
  }

  val vmId = guessVmIdOfWsl() ?: return

  if (!ijentSession.requestHyperVTransports(vmId)) {
    CONN_MGR_LOG.warn("Failed to initialize Hyper-V transports for WSL distribution ${wslDistribution.id}." +
                      " It will work, but significantly slower than it could.")
  }
}
