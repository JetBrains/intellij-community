// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package fleet.util.test.async

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration.Companion.seconds

private val TEST_TIMEOUT = 10.seconds

/**
 * A wait of a test that [waiting] started. The test reports its [description] and [details] when it times out.
 */
internal class WaitContext(val description: String) {
  @Volatile
  var details: String? = null
    private set

  fun updateDetails(details: String?) {
    this.details = details
  }
}

private class ActiveWaits : AbstractCoroutineContextElement(ActiveWaits) {
  val waits: MutableSet<WaitContext> = ConcurrentHashMap.newKeySet()

  companion object : CoroutineContext.Key<ActiveWaits>
}

/**
 * Runs [body] on [Dispatchers.Default] and fails it after [TEST_TIMEOUT]. The failure names the active [waiting] calls.
 */
internal fun test(body: suspend CoroutineScope.() -> Unit) {
  val activeWaits = ActiveWaits()
  runBlocking(Dispatchers.Default + activeWaits) {
    try {
      withTimeout(TEST_TIMEOUT) {
        body()
      }
    }
    catch (e: TimeoutCancellationException) {
      val waits = activeWaits.waits.joinToString(separator = "\n") { wait ->
        "- ${wait.description}" + (wait.details?.let { " ($it)" } ?: "")
      }
      throw AssertionError("The test did not complete in $TEST_TIMEOUT. Active waits:\n${waits.ifEmpty { "none" }}", e)
    }
  }
}

/**
 * Runs [body] as a wait with [description], which a timeout of [test] reports.
 */
internal suspend fun <T> waiting(description: String, body: suspend CoroutineScope.(WaitContext) -> T): T {
  val activeWaits = requireNotNull(currentCoroutineContext()[ActiveWaits]) { "waiting outside of test" }
  val wait = WaitContext(description)
  activeWaits.waits.add(wait)
  try {
    return coroutineScope { body(wait) }
  }
  finally {
    activeWaits.waits.remove(wait)
  }
}
