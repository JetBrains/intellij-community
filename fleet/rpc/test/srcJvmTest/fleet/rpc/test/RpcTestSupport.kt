// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package fleet.rpc.test

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.time.Duration.Companion.seconds

private val TEST_TIMEOUT = 10.seconds

/**
 * Runs [body] on [Dispatchers.Default] and fails it after [TEST_TIMEOUT].
 */
internal fun rpcTest(body: suspend CoroutineScope.() -> Unit) {
  runBlocking(Dispatchers.Default) {
    withTimeout(TEST_TIMEOUT) {
      body()
    }
  }
}

/**
 * Runs [body]. The [description] names the wait in the source only.
 */
internal suspend fun <T> waiting(@Suppress("UNUSED_PARAMETER") description: String, body: suspend CoroutineScope.() -> T): T =
  coroutineScope { body() }
