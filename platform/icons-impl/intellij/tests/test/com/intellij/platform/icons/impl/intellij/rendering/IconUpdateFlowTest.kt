// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.icons.impl.intellij.rendering

import com.intellij.platform.icons.impl.rendering.CoroutineBasedMutableIconUpdateFlow
import com.intellij.testFramework.common.timeoutRunBlocking
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * The update flow that a Compose `Icon` creates, a [CoroutineBasedMutableIconUpdateFlow] without a Swing callback. An
 * update can be the last one, such as a deferred icon that gets done, so the flow must not lose it.
 */
class IconUpdateFlowTest {
  @Test
  fun `an update right after the creation of the flow reaches the collector`(): Unit = timeoutRunBlocking {
    val flow = CoroutineBasedMutableIconUpdateFlow(this)
    val received = CompletableDeferred<Int>()
    val collector = launch(start = CoroutineStart.UNDISPATCHED) { flow.collect { received.complete(it) } }

    flow.triggerUpdate()

    assertEquals(1, received.await())
    collector.cancel()
  }

  @Test
  fun `a later update reaches a collector that is busy with an earlier update`(): Unit = timeoutRunBlocking {
    val flow = CoroutineBasedMutableIconUpdateFlow(this)
    val busy = CompletableDeferred<Unit>()
    val release = CompletableDeferred<Unit>()
    val later = CompletableDeferred<Unit>()
    val collector = launch(start = CoroutineStart.UNDISPATCHED) {
      flow.collect { id ->
        if (id == 1) {
          busy.complete(Unit)
          release.await()
        }
        if (id > 1) later.complete(Unit)
      }
    }

    flow.triggerUpdate()
    busy.await()
    // the collector handles the first update; the flow keeps these updates, or merges them into one trailing update
    flow.triggerUpdate()
    flow.triggerUpdate()
    release.complete(Unit)
    yield()

    later.await()
    collector.cancel()
  }
}
