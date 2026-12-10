// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.terminal

// @spec community/plugins/terminal/openspec/specs/persistent-sessions/spec.md

import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.progress.Cancellation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.plugins.terminal.util.terminalApplicationScope
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration
import kotlin.time.TimeSource

/**
 * Terminates a process once, for [TerminalProcessConnector.close] and [TerminalProcessConnector.awaitClosed].
 * The termination runs in the terminal application scope, so a cancellation of the caller does not stop it.
 * The log has the start and the result of the termination.
 *
 * [name] names the process in the log. [doTerminate] terminates the process and returns its result for the log.
 */
@ApiStatus.Internal
class TerminalProcessTerminator(private val name: String, private val doTerminate: suspend () -> String) {
  private val isTerminating = AtomicBoolean(false)
  private val terminated = CompletableDeferred<Unit>()

  /** Terminates the process in the background, and does not wait for the termination. Only the first call terminates it. */
  fun terminate() {
    if (!isTerminating.compareAndSet(false, true)) return
    LOG.info("Terminating $name")
    val startTime = TimeSource.Monotonic.markNow()
    // The first call creates the service of the scope, and that fails in a cancelled context.
    val scope = Cancellation.computeInNonCancelableSection<CoroutineScope, Exception> { terminalApplicationScope() }
    // ATOMIC: the body must log the result and complete the termination, also when the scope is cancelled before the body runs.
    scope.launch(start = CoroutineStart.ATOMIC) {
      try {
        val result = doTerminate()
        LOG.info("Terminated $name in ${startTime.elapsedNow().inWholeMilliseconds}ms: $result")
      }
      catch (e: CancellationException) {
        LOG.info("The termination of $name was cancelled after ${startTime.elapsedNow()}")
        throw e
      }
      catch (e: Exception) {
        LOG.warn("Failed to terminate $name in ${startTime.elapsedNow()}", e)
      }
      finally {
        terminated.complete(Unit)
      }
    }
  }

  /** Waits up to [timeout] for the termination of [terminate]. Returns false at the timeout. Then the termination continues. */
  suspend fun await(timeout: Duration): Boolean {
    val isTerminated = withTimeoutOrNull(timeout) { terminated.await() } != null
    if (!isTerminated) LOG.warn("$name did not terminate in $timeout. The termination continues")
    return isTerminated
  }
}

private val LOG = logger<TerminalProcessTerminator>()
