// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.diagnostic

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import org.jetbrains.annotations.ApiStatus.Internal

/**
 * Invokes [block] and logs any exceptions that occur except for [CancellationException].
 */
@Internal
inline fun <T> Logger.withLogging(block: () -> T): Result<T> {
  try {
    return Result.success(block())
  }
  catch (e: CancellationException) {
    // maybe we also want to report this CE if the current scope is still active
    throw e
  }
  catch (e: Throwable) {
    if (e is ControlFlowException) {
      this.errorWithWarnDetails("Unexpected ControlFlowException", "exception=$e", RuntimeException(e))
    }
    else {
      this.error(e)
    }
    return Result.failure(e)
  }
}

/**
 * Invokes [block] and logs any exceptions that occur.
 * [CancellationException]s are not logged ONLY if [scope] is canceled.
 *
 * Use it in the body of a long-lived coroutine, for example a collector, so that an exception in one item does not end
 * the coroutine.
 */
@Internal
suspend fun <T> Logger.withLoggingForbiddingInternalCE(block: suspend () -> T): Result<T> {
  try {
    return withLogging {
      block()
    }
  }
  catch (e: CancellationException) {
    if (!currentCoroutineContext().job.isActive) {
      throw e
    }

    // the scope is active, so the CE was thrown by someone else in [block], and that is forbidden.
    val stackTrace = e.stackTraceToString()
    this.errorWithWarnDetails("Unexpected CancellationException, the current scope is still active", stackTrace)
    return Result.failure(e)
  }
}
