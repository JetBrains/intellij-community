// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vcs.changes

import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.seconds

@TestApplication
class UpdateRequestsQueueTest {
  companion object {
    private val project = projectFixture(openAfterCreation = true)
  }

  @Test
  fun `cancelling the scheduled command also stops its delay`(): Unit = timeoutRunBlocking {
    val scheduler = ChangeListScheduler(this)
    val delay = scheduler.createDelay(TimeUnit.MINUTES.toMillis(1))
    scheduler.schedule({ error("Cancelled refresh ran") }, delay)
    scheduler.cancelAll()

    withTimeout(10.seconds) { delay.join() }
    assertTrue(delay.isCancelled)
  }

  @Test
  fun `rollback wakes an already scheduled refresh before its delay expires`(): Unit = timeoutRunBlocking {
    val refreshes = AtomicInteger()
    val callback = CompletableDeferred<Int>()
    val scheduler = ChangeListScheduler(this)
    val queue = UpdateRequestsQueue(project.get(), scheduler, { refreshes.incrementAndGet(); true }, { false }, TimeUnit.MINUTES.toMillis(1))
    queue.initialized()
    queue.schedule()
    queue.invokeAfterUpdate({ callback.complete(refreshes.get()) }, InvokeAfterUpdateMode.SILENT, null, true)

    assertEquals(1, withTimeout(10.seconds) { callback.await() })
  }
}
