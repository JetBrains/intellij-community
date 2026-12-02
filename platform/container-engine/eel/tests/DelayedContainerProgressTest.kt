// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.eel.impl

import com.intellij.testFramework.common.timeoutRunBlocking
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

/** The delayed progress of [DelayedContainerProgress] with a fake progress UI. */
class DelayedContainerProgressTest {
  private val shownTitles = mutableListOf<String>()

  private fun progress(delay: Duration, userCancels: CompletableDeferred<Unit>? = null): ContainerProgress =
    DelayedContainerProgress(delay, title = { "Connecting to $it" }) { title, awaitTask ->
      shownTitles += title
      if (userCancels == null) awaitTask() else userCancels.await()
    }

  @Test
  fun `a fast task shows no progress`(): Unit = timeoutRunBlocking {
    var ran = false

    assertTrue(progress(1.minutes).run("web") { ran = true })

    assertTrue(ran)
    assertEquals(emptyList<String>(), shownTitles)
  }

  @Test
  fun `a slow task shows the progress with the container name until it ends`(): Unit = timeoutRunBlocking {
    val release = CompletableDeferred<Unit>()
    val progress = progress(Duration.ZERO)

    val result = async { progress.run("web") { release.await() } }
    release.complete(Unit)

    assertTrue(result.await())
    assertEquals(listOf("Connecting to web"), shownTitles)
  }

  @Test
  fun `a cancel of the user cancels the task`(): Unit = timeoutRunBlocking {
    val started = CompletableDeferred<Unit>()
    val cancelled = CompletableDeferred<Unit>()

    val result = progress(Duration.ZERO, userCancels = started).run("web") {
      started.complete(Unit)
      try {
        awaitCancellation()
      }
      finally {
        cancelled.complete(Unit)
      }
    }

    assertFalse(result)
    assertTrue(cancelled.isCompleted)
    assertEquals(listOf("Connecting to web"), shownTitles)
  }

  @Test
  fun `a failure of a slow task reaches the caller`(): Unit = timeoutRunBlocking {
    val error = assertThrows<ContainerEelUnavailableException> {
      progress(Duration.ZERO).run("web") {
        throw ContainerEelUnavailableException(ContainerEelUnavailableException.Reason.NOT_RUNNING, "The container does not run", null)
      }
    }

    assertEquals("The container does not run", error.message)
  }

  @Test
  fun `a cancel of the caller cancels the task`(): Unit = timeoutRunBlocking {
    val started = CompletableDeferred<Unit>()
    val cancelled = CompletableDeferred<Unit>()
    val progress = progress(Duration.ZERO)

    val caller = async {
      progress.run("web") {
        started.complete(Unit)
        try {
          awaitCancellation()
        }
        finally {
          cancelled.complete(Unit)
        }
      }
    }
    started.await()
    caller.cancelAndJoin()

    assertTrue(cancelled.isCompleted)
    assertTrue(caller.isCancelled)
  }
}
