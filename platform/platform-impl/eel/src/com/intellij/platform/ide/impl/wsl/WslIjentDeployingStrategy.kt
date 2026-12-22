// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.ide.impl.wsl

import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.wsl.WSLCommandLineOptions
import com.intellij.execution.wsl.WSLDistribution
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.platform.ijent.IjentRegistry
import com.intellij.platform.ijent.IjentExecFileProvider
import com.intellij.platform.ijent.IjentLogger.CONN_MGR_LOG
import com.intellij.platform.ijent.IjentSession
import com.intellij.platform.ijent.ParentOfIjentScopes
import com.intellij.platform.ijent.spi.IjentConnectionStrategy
import com.intellij.platform.ijent.spi.IjentDeployingOverShellProcessStrategy
import com.intellij.platform.ijent.spi.IjentSessionProvider
import com.intellij.platform.ijent.spi.IjentThreadPool
import com.intellij.platform.ijent.utils.guessVmIdOfWsl
import com.intellij.util.io.computeDetached
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.ApiStatus
import java.nio.file.Path

@ApiStatus.Internal
class WslIjentDeployingStrategy(
  scope: ParentOfIjentScopes,
  currentDispatcher: CoroutineDispatcher,
  ijentLabel: String,
  private val distribution: WSLDistribution,
  private val project: Project?,
  private val wslCommandLineOptionsModifier: (WSLCommandLineOptions) -> Unit = {},
  override val ijentExecFileProvider: IjentExecFileProvider = service(),
) : IjentDeployingOverShellProcessStrategy.JavaProcessBasedStrategy(scope, currentDispatcher, ijentLabel) {
  override suspend fun mapPath(path: Path): String? =
    distribution.getWslPath(path)

  @OptIn(DelicateCoroutinesApi::class)
  override suspend fun createShellProcess(): Process {
    // IJent can start an interactive shell by itself whenever it needs.
    // Enabling an interactive shell for IJent by default can bring problems, because stdio of IJent must not be populated
    // with possible user extensions in ~/.profile
    val wslCommandLineOptions = WSLCommandLineOptions()
      .setExecuteCommandInInteractiveShell(false)
      .setExecuteCommandInLoginShell(false)
      .setExecuteCommandInShell(false)

    wslCommandLineOptionsModifier(wslCommandLineOptions)

    val commandLine = WSLDistribution.neverRunTTYFix(GeneralCommandLine("/bin/sh"))
    distribution.doPatchCommandLine(commandLine, project, wslCommandLineOptions)

    return computeDetached { commandLine.createProcess() }
  }

  override suspend fun createIjentSession(provider: IjentSessionProvider): IjentSession.Posix {
    val ijentSession = super.createIjentSession(provider) as IjentSession.Posix

    if (IjentRegistry.getInstance().isEnabled("ijent.multiple.connections.mode")) {
      if (System.getProperty("ijent.wait.for.transport.initialization") == "true") {
        withContext(IjentThreadPool.coroutineContext) {
          initMultipleTransports(ijentSession)
        }
      }
      else {
        @OptIn(DelicateCoroutinesApi::class)
        ijentSession.sessionCoroutineScope.s.launch { initMultipleTransports(ijentSession) }
      }
    }

    return ijentSession
  }

  override suspend fun getConnectionStrategy(): IjentConnectionStrategy {
    return object : IjentConnectionStrategy {
      override suspend fun canUseVirtualSockets(): Boolean {
        return canUseHyperV()
      }
    }
  }

  private fun canUseHyperV(): Boolean =
    IjentRegistry.getInstance().isEnabled("ijent.allow.hyperv.connection", true) && distribution.version == 2

  @OptIn(DelicateCoroutinesApi::class)
  private suspend fun initMultipleTransports(ijentSession: IjentSession.Posix) {
    if (!canUseHyperV()) {
      CONN_MGR_LOG.info("Skipping Hyper-V transports for WSL distribution ${distribution.id} because Hyper-V transports are disabled or unsupported")
      return
    }

    val vmId = guessVmIdOfWsl() ?: return

    if (!ijentSession.requestHyperVTransports(vmId)) {
      CONN_MGR_LOG.warn("Failed to initialize Hyper-V transports for WSL distribution ${distribution.id}." +
                        " It will work, but significantly slower than it could.")
    }
  }
}