// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.eel.impl

import com.intellij.platform.eel.EelUnavailableException
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeSameInstanceAs
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import kotlin.coroutines.cancellation.CancellationException

@Suppress("checkedExceptions")
internal class RethrowEelErrorFromForeignCancellationTest {
  private val eelError = EelUnavailableException.IntendedExit("The environment is closed", null)

  @Test
  fun `result without an error stays`(): Unit = runBlocking {
    rethrowEelErrorFromForeignCancellation { 42 } shouldBe 42
  }

  @Test
  fun `foreign cancellation with an Eel cause becomes the Eel error`(): Unit = runBlocking {
    val foreignJob = CompletableDeferred<Unit>()
    foreignJob.cancel("The environment is closed", eelError)

    val error = shouldThrow<EelUnavailableException.IntendedExit> {
      rethrowEelErrorFromForeignCancellation { foreignJob.await() }
    }
    error.cause shouldBeSameInstanceAs eelError
  }

  @Test
  fun `foreign cancellation without an Eel cause stays`(): Unit = runBlocking {
    val foreignJob = CompletableDeferred<Unit>()
    foreignJob.cancel("Cancelled for another reason")

    val error = shouldThrow<CancellationException> {
      rethrowEelErrorFromForeignCancellation { foreignJob.await() }
    }
    error.message shouldBe "Cancelled for another reason"
  }

  @Test
  fun `cancellation of the caller stays even with an Eel cause`(): Unit = runBlocking {
    lateinit var error: CancellationException
    val caller = launch(start = CoroutineStart.UNDISPATCHED) {
      error = shouldThrow<CancellationException> {
        rethrowEelErrorFromForeignCancellation { awaitCancellation() }
      }
    }
    caller.cancel("The caller is cancelled", eelError)
    caller.join()

    // The stack trace recovery of kotlinx.coroutines can wrap the exception into a copy, so read the cause chain.
    EelUnavailableException.unwrapFromCancellationExceptions(error) shouldBeSameInstanceAs eelError
  }
}
