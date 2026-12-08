// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.debugger.ui.breakpoints

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.openapi.application.readAction
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.consumeEach
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

private val LOG = logger<BreakpointsUiUpdater>()

/**
 * Runs [Breakpoint.updateUI] on all Java breakpoints of [project] in one coroutine of [scope].
 *
 * Requests coalesce: requests made while a pass runs give one more pass. The coroutine starts on the first request.
 * Project close cancels it, and the scope join waits for a pass in flight, so no read action outlives the project.
 */
internal class BreakpointsUiUpdater(
  private val project: Project,
  private val manager: BreakpointManager,
  private val scope: CoroutineScope,
) {
  private val requests = Channel<Unit>(Channel.CONFLATED)
  private val started = AtomicBoolean()

  fun request() {
    if (started.compareAndSet(false, true)) {
      scope.launch(CoroutineName("Java breakpoints UI update")) {
        requests.consumeEach {
          updateAll()
        }
      }
    }
    requests.trySend(Unit)
  }

  private suspend fun updateAll() {
    try {
      val breakpoints = readAction { if (project.isDisposed) emptyList() else manager.breakpoints }
      // updateUI needs no lock: it takes its own read action and posts the rest to EDT
      breakpoints.forEach { it.updateUI() }
    }
    catch (e: Throwable) {
      rethrowControlFlowException(e)
      LOG.error(e)
    }
  }
}
