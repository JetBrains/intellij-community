// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.eel.impl.local

import com.intellij.execution.process.LocalProcessService
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.serviceAsync
import com.intellij.platform.eel.EelWindowsProcess
import com.intellij.platform.eel.impl.local.windowsProcessApi.WindowsProcess
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException

internal class LocalEelWindowsProcess private constructor(
  process: Process,
  resizeWindow: ((Int, Int) -> Unit)?,
  scope: CoroutineScope,
  commandLineForDebug: String,
) : LocalEelProcessBase(process, resizeWindow, scope, nameForDebug = "LocalEelWindowsProcess ($commandLineForDebug)"),
    EelWindowsProcess {
  companion object {
    @JvmStatic
    suspend fun create(process: Process, resizeWindow: ((Int, Int) -> Unit)?, commandLineForDebug: String): LocalEelWindowsProcess =
      LocalEelWindowsProcess(process, resizeWindow, ApplicationManager.getApplication().serviceAsync<EelLocalApiService>().scope, commandLineForDebug)
  }

  override suspend fun ensureProcessStarted() {
    val windowsProcess = process as? WindowsProcess
                         ?: throw IOException("The process ${process.pid()} is not suspendable")
    withContext(Dispatchers.IO) {
      windowsProcess.resumeSuspended()
    }
  }

  override suspend fun interrupt() {
    LocalProcessService.getInstance().sendWinProcessCtrlC(process)
  }
}
