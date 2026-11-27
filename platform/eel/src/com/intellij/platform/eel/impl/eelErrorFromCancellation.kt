// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.eel.impl

import com.intellij.platform.eel.EelUnavailableException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.cancellation.CancellationException

/**
 * Runs [body] and converts a foreign cancellation into the [EelUnavailableException] from its cause.
 *
 * Eel cancels its own jobs with an [EelUnavailableException] as the cause. A caller that waits for such a job gets a
 * [CancellationException], although the caller itself is not cancelled. This function keeps the contract of the Eel API:
 * - If the caller itself is cancelled, the [CancellationException] stays.
 * - Otherwise, if the cause chain has an [EelUnavailableException], the function throws a copy of it for the caller.
 * - Otherwise, the original [CancellationException] stays.
 */
@Throws(EelUnavailableException::class)
internal suspend inline fun <T> rethrowEelErrorFromForeignCancellation(body: () -> T): T =
  try {
    body()
  }
  catch (e: CancellationException) {
    currentCoroutineContext().ensureActive()
    throw EelUnavailableException.unwrapFromCancellationExceptions(e)?.copyForCaller() ?: e
  }
