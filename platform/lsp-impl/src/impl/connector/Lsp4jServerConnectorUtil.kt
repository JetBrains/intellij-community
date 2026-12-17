package com.intellij.platform.lsp.impl.connector

import com.intellij.execution.process.ProcessHandler
import com.intellij.execution.process.initiateProcessTermination
import com.intellij.platform.lsp.impl.LspClientImpl

internal fun stopProcess(processHandler: ProcessHandler, lspClient: LspClientImpl) {
  if (!processHandler.isProcessTerminated) {
    lspClient.logInfo("Stopping LSP server process: $processHandler")
    initiateProcessTermination(processHandler)
    val gracePeriodMillis = lspClient.descriptor.serverStopGracePeriodMillis
    if (!processHandler.waitFor(gracePeriodMillis)) {
      // initiateProcessTermination first tries to shut down the process gracefully,
      // but sometimes the process ignores the CTRL+C signal.
      // So, if the process is not finished within the grace period,
      // the second call to initiateProcessTermination will kill it if it is a KillableProcess.
      lspClient.logInfo("Failed to stop LSP server process gracefully in $gracePeriodMillis ms. Killing process: $processHandler")
      initiateProcessTermination(processHandler)
    }
  }
}