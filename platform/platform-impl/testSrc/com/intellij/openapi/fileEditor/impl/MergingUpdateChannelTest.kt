// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.impl

import com.intellij.testFramework.assertErrorLogged
import com.intellij.testFramework.assertNoErrorLogged
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

internal class MergingUpdateChannelTest {
  @Test
  fun `a foreign cancellation of an update is logged and the next update runs`() {
    val rogueReached = CompletableDeferred<Unit>()
    val updated = Channel<String>(Channel.UNLIMITED)
    val channel = MergingUpdateChannel<String>(delay = 1.milliseconds) { items ->
      for (item in items) {
        if (item == ROGUE) {
          rogueReached.complete(Unit)
          throw CancellationException(ROGUE)
        }
        updated.send(item)
      }
    }

    val error = assertErrorLogged<Throwable> {
      runBlocking {
        withTimeout(10.seconds) {
          val loop = launch { channel.start() }
          channel.queue(ROGUE)
          rogueReached.await()
          channel.queue("next")

          assertThat(updated.receive()).isEqualTo("next")
          loop.cancelAndJoin()
        }
      }
    }
    assertThat(error.cause).isInstanceOf(CancellationException::class.java).hasMessage(ROGUE)
  }

  @Test
  fun `a cancellation of the caller during an update ends the loop`() {
    val updateStarted = CompletableDeferred<Unit>()
    val channel = MergingUpdateChannel<String>(delay = 1.milliseconds) {
      updateStarted.complete(Unit)
      awaitCancellation()
    }

    assertNoErrorLogged {
      runBlocking {
        withTimeout(10.seconds) {
          val loop = launch { channel.start() }
          channel.queue("item")
          updateStarted.await()

          loop.cancelAndJoin()
          assertThat(loop.isCancelled).isTrue()
        }
      }
    }
  }
}

private const val ROGUE = "rogue"
