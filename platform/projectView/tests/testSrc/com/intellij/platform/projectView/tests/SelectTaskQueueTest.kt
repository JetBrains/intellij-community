// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:OptIn(ExperimentalCoroutinesApi::class)

package com.intellij.platform.projectView.tests

import com.intellij.platform.projectView.frontend.actions.AutoSelectTrigger
import com.intellij.platform.projectView.frontend.actions.PaneChanged
import com.intellij.platform.projectView.frontend.actions.SelectTask
import com.intellij.platform.projectView.frontend.actions.SelectTaskQueue
import com.intellij.platform.projectView.pane.projectViewPaneId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.plus
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

internal class SelectTaskQueueTest {
  @Test
  fun `triggers start one automatic task when no trigger comes for the debounce delay`(): Unit = runTest {
    val fixture = QueueFixture(backgroundScope)
    fixture.queue.trigger(FIRST)
    advanceTimeBy(DEBOUNCE_DELAY / 2)
    fixture.queue.trigger(SECOND)
    advanceTimeBy(DEBOUNCE_DELAY / 2)
    runCurrent()
    assertThat(fixture.automaticTasks).isEmpty()

    advanceTimeBy(DEBOUNCE_DELAY / 2)
    runCurrent()
    assertThat(fixture.automaticTriggers()).containsExactly(setOf(FIRST, SECOND))
  }

  @Test
  fun `an explicit task cancels an automatic task`(): Unit = runTest {
    val fixture = QueueFixture(backgroundScope)
    fixture.queue.trigger(FIRST)
    advanceTimeBy(DEBOUNCE_DELAY)
    runCurrent()
    val automatic = fixture.automaticTasks.single()
    automatic.started.await()

    val explicit = BlockingTask("explicit")
    val explicitJob = fixture.queue.submitExplicit(explicit)
    explicit.started.await()
    explicit.finish.complete(Unit)
    explicitJob.join()

    assertThat(automatic.isCancelled).isTrue()
    assertThat(explicitJob.isCancelled).isFalse()
  }

  @Test
  fun `a trigger during an explicit task does not start an automatic task`(): Unit = runTest {
    val fixture = QueueFixture(backgroundScope)
    val explicit = BlockingTask("explicit")
    val explicitJob = fixture.queue.submitExplicit(explicit)
    explicit.started.await()
    fixture.queue.trigger(FIRST)
    advanceTimeBy(DEBOUNCE_DELAY * 2)
    explicit.finish.complete(Unit)
    explicitJob.join()
    advanceTimeBy(DEBOUNCE_DELAY * 2)
    runCurrent()

    assertThat(fixture.automaticTasks).isEmpty()
    assertThat(explicitJob.isCancelled).isFalse()
  }

  @Test
  fun `a trigger before an explicit task does not start an automatic task`(): Unit = runTest {
    val fixture = QueueFixture(backgroundScope)
    fixture.queue.trigger(FIRST)
    runCurrent()
    fixture.queue.submitExplicit {}.join()
    advanceTimeBy(DEBOUNCE_DELAY * 2)
    runCurrent()

    assertThat(fixture.automaticTasks).isEmpty()
  }

  @Test
  fun `a trigger after an explicit task starts an automatic task with this trigger only`(): Unit = runTest {
    val fixture = QueueFixture(backgroundScope)
    fixture.queue.trigger(FIRST)
    runCurrent()
    fixture.queue.submitExplicit {}.join()
    fixture.queue.trigger(SECOND)
    advanceTimeBy(DEBOUNCE_DELAY)
    runCurrent()

    assertThat(fixture.automaticTriggers()).containsExactly(setOf(SECOND))
  }

  @Test
  fun `a new automatic task cancels the running automatic task and gets its triggers`(): Unit = runTest {
    val fixture = QueueFixture(backgroundScope)
    fixture.queue.trigger(FIRST)
    advanceTimeBy(DEBOUNCE_DELAY)
    runCurrent()
    val first = fixture.automaticTasks.single()
    first.started.await()
    fixture.queue.trigger(SECOND)
    advanceTimeBy(DEBOUNCE_DELAY)
    runCurrent()

    assertThat(first.isCancelled).isTrue()
    assertThat(fixture.automaticTriggers()).containsExactly(setOf(FIRST), setOf(FIRST, SECOND))
  }

  @Test
  fun `a new automatic task does not get the triggers of a completed automatic task`(): Unit = runTest {
    val fixture = QueueFixture(backgroundScope)
    fixture.queue.trigger(FIRST)
    advanceTimeBy(DEBOUNCE_DELAY)
    runCurrent()
    fixture.automaticTasks.single().finish.complete(Unit)
    runCurrent()
    fixture.queue.trigger(SECOND)
    advanceTimeBy(DEBOUNCE_DELAY)
    runCurrent()

    assertThat(fixture.automaticTriggers()).containsExactly(setOf(FIRST), setOf(SECOND))
  }

  @Test
  fun `a task starts after the task that it cancels completes`(): Unit = runTest {
    val fixture = QueueFixture(backgroundScope)
    val events = mutableListOf<String>()
    val firstStarted = CompletableDeferred<Unit>()
    val firstJob = fixture.queue.submitExplicit {
      firstStarted.complete(Unit)
      try {
        awaitCancellation()
      }
      finally {
        withContext(NonCancellable) {
          delay(1.seconds)
          events += "the first task completed"
        }
      }
    }
    firstStarted.await()

    fixture.queue.submitExplicit { events += "the second task started" }.join()

    assertThat(firstJob.isCancelled).isTrue()
    assertThat(events).containsExactly("the first task completed", "the second task started")
  }

  @Test
  fun `the job of an explicit task is cancelled if the queue stops before the task`(): Unit = runTest {
    val queueJob = Job(backgroundScope.coroutineContext.job)
    val fixture = QueueFixture(backgroundScope + queueJob)
    val explicitJob = fixture.queue.submitExplicit {}
    queueJob.cancel()
    explicitJob.join()

    assertThat(explicitJob.isCancelled).isTrue()
  }
}

private val DEBOUNCE_DELAY = 100.milliseconds
private val FIRST = PaneChanged(projectViewPaneId("first"))
private val SECOND = PaneChanged(projectViewPaneId("second"))

private class QueueFixture(scope: CoroutineScope) {
  val automaticTasks = mutableListOf<AutomaticTask>()
  val queue = SelectTaskQueue(scope, DEBOUNCE_DELAY) { triggers ->
    AutomaticTask(triggers).also { automaticTasks += it }
  }

  fun automaticTriggers(): List<Set<AutoSelectTrigger>> = automaticTasks.map { it.triggers }
}

private open class BlockingTask(private val name: String) : SelectTask {
  val started = CompletableDeferred<Unit>()
  val finish = CompletableDeferred<Unit>()
  private val stopped = CompletableDeferred<Unit>()

  /**
   * `true` if the task stopped before the test let it finish.
   */
  val isCancelled: Boolean
    get() = stopped.isCompleted && !finish.isCompleted

  override suspend fun select() {
    started.complete(Unit)
    try {
      finish.await()
    }
    finally {
      stopped.complete(Unit)
    }
  }

  override fun toString(): String = name
}

private class AutomaticTask(val triggers: Set<AutoSelectTrigger>) : BlockingTask("automatic $triggers")
