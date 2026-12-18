// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.lsp.impl

import com.intellij.platform.lsp.api.LspCrashPolicy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Collections
import java.util.WeakHashMap

/** The wait for the exit code of a stopped server process. The process already ended, so the exit code arrives fast. */
private const val EXIT_CODE_WAIT_MS = 5000L

/**
 * Restarts a client whose server stopped unexpectedly, as the [LspCrashPolicy] of its descriptor says.
 *
 * [LspClientManagerImpl.handleServerStop] reports each unexpected stop here. A crash restarts the client within the
 * bounded budget of the policy. An exit of a running server with a code in [LspCrashPolicy.restartExitCodes] is a
 * planned restart: it always restarts and spends no budget. The restart starts a new client with the same descriptor
 * and runs after [LspCrashPolicy.restartDelayMs], so a server that dies at each start does not spin in a tight loop.
 */
internal class LspClientAutoRestart(
  private val manager: LspClientManagerImpl,
  private val cs: CoroutineScope,
  private val onRestartLimitReached: (LspClientImpl) -> Unit,
) {
  /** The clients whose stop this service already acted on: the stop paths can report one stop more than one time. */
  private val handledClients: MutableSet<LspClientImpl> = Collections.synchronizedSet(Collections.newSetFromMap(WeakHashMap()))

  /** The recent crash times of each server, by the server id, see [getServerId]. */
  private val recentCrashes = HashMap<String, MutableList<Long>>()

  internal fun onUnexpectedStop(lspClient: LspClientImpl) {
    val policy = lspClient.descriptor.crashPolicy
    if (policy.maxRestarts <= 0 && policy.restartExitCodes.isEmpty()) return
    if (!handledClients.add(lspClient)) return

    val requestStamp = manager.startRequestStamp()
    cs.launch(Dispatchers.IO) {
      val exitCode = lspClient.awaitExitCode(EXIT_CODE_WAIT_MS)
      // A planned restart needs a server that ran: an exit during the `initialize` handshake is a crash, whatever its code.
      val plannedRestart = lspClient.initializeResult != null && policy.isPlannedRestart(exitCode)
      if (plannedRestart) {
        lspClient.logInfo("The server exited with the planned-restart code $exitCode, scheduling a restart")
      }
      else if (crashBudgetAllows(lspClient.getServerId(), policy)) {
        lspClient.logInfo("The server stopped unexpectedly (exit code: $exitCode), scheduling an auto-restart")
      }
      else {
        lspClient.logInfo("The server stopped unexpectedly (exit code: $exitCode) more than ${policy.maxRestarts} time(s) " +
                          "within ${policy.windowMs} ms, no auto-restart")
        onRestartLimitReached(lspClient)
        return@launch
      }
      delay(policy.restartDelayMs)
      manager.restartStoppedClient(lspClient, requestStamp)
    }
  }

  /** Records a crash of the server and tells whether the policy still allows an auto-restart. */
  private fun crashBudgetAllows(serverId: String, policy: LspCrashPolicy): Boolean {
    if (policy.maxRestarts <= 0) return false
    val now = System.currentTimeMillis()
    synchronized(recentCrashes) {
      val crashes = recentCrashes.getOrPut(serverId) { mutableListOf() }
      crashes.removeAll { now - it >= policy.windowMs }
      crashes.add(now)
      return crashes.size <= policy.maxRestarts
    }
  }
}
