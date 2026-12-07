// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.project

import com.intellij.openapi.progress.util.ProgressIndicatorBase
import com.intellij.platform.ide.progress.suspender.TaskSuspender
import com.intellij.platform.ide.progress.withBackgroundProgress
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import io.kotest.common.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Disabled
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedClass
import org.junit.jupiter.params.provider.MethodSource
import java.util.concurrent.ConcurrentLinkedDeque
import java.util.concurrent.Phaser
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.LockSupport
import kotlin.random.Random

private fun Phaser.arriveAndAwaitAdvanceWithTimeout() {
  awaitAdvanceInterruptibly(arrive(), 30, TimeUnit.SECONDS)
}

@TestApplication
class MergingQueueGuiSuspenderConcurrentTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }

  private val project: Project get() = projectFixture.get()

  @Test
  @Disabled("Test fails because MergingQueueGuiSuspender has race conditions")
  fun testConcurrentAccessToTheSameSuspender() {
    val guiSuspender = MergingQueueGuiSuspender()
    val maxCount = 1000
    val maxThreads = 8
    val maxDelayNs = 1000L
    val phaser = Phaser(maxThreads + 1)
    val exception = AtomicReference<Throwable>()

    fun suspendingTask(suspender: TaskSuspender, id: Char) {
      try {
        phaser.arriveAndAwaitAdvanceWithTimeout()
        guiSuspender.suspendAndRun("test activity $id", Runnable {
          repeat(maxCount) {
            assertTrue(suspender.isPaused())
            LockSupport.parkNanos(Random.nextLong(maxDelayNs))
            assertTrue(suspender.isPaused())
          }
        })
      }
      catch (t: Throwable) {
        exception.set(t)
      }
      finally {
        phaser.arriveAndDeregister()
      }
    }


    runBlocking {
      val suspender = TaskSuspender.suspendable("Paused from text")
      withBackgroundProgress(project, "", suspender) {
        guiSuspender.setCurrentSuspenderAndSuspendIfRequested(suspender) {
          assertFalse(suspender.isPaused())

          repeat(maxThreads) {
            Thread { suspendingTask(suspender, '1') }.start()
          }

          phaser.arriveAndAwaitAdvanceWithTimeout() // start all threads
          phaser.arriveAndAwaitAdvanceWithTimeout() // wait for all threads to complete
          phaser.arriveAndDeregister()

          assertFalse(suspender.isPaused())
        }
      }
    }
    exception.get()?.printStackTrace()
    assertNull(exception.get())
  }

  @Test
  @Disabled("Test fails because MergingQueueGuiSuspender has race conditions")
  fun testNoDeadlockWhenResumedFromOtherThread() {
    val guiSuspender = MergingQueueGuiSuspender()
    val progress = ProgressIndicatorBase()

    val exception = AtomicReference<Throwable>()

    runBlocking {
      val suspender = TaskSuspender.suspendable("Paused from text")
      withBackgroundProgress(project, "", suspender) {
        guiSuspender.setCurrentSuspenderAndSuspendIfRequested(suspender) {
          assertFalse(suspender.isPaused())
          val phaser = Phaser(4)

          Thread {
            guiSuspender.suspendAndRun("task that suspends progress", Runnable {
              phaser.arriveAndAwaitAdvanceWithTimeout() // 1
              phaser.arriveAndAwaitAdvanceWithTimeout() // 2
              phaser.arriveAndAwaitAdvanceWithTimeout() // 3
              phaser.arriveAndDeregister() // 4
            })
          }.start()

          Thread {
            phaser.arriveAndAwaitAdvanceWithTimeout() // 1
            phaser.arriveAndDeregister() // 2
            progress.checkCanceled() // this task is suspended by previous thread
          }.start()

          Thread {
            try {
              phaser.arriveAndAwaitAdvanceWithTimeout() // 1
              phaser.arriveAndAwaitAdvanceWithTimeout() // 2
              Thread.sleep(100) // let progress.checkCancel take effect in the previous thread
              suspender.resume() // this is our user who wants to resume the indicator
              phaser.arriveAndAwaitAdvanceWithTimeout() // 3
            }
            catch (t: Throwable) {
              exception.set(t)
            }
            finally {
              phaser.arriveAndDeregister() // 4
            }
          }.start()

          repeat(4) { phaser.arriveAndAwaitAdvanceWithTimeout() }
          phaser.arriveAndDeregister()

          assertFalse(suspender.isPaused())
        }
      }
    }

    exception.get()?.printStackTrace()
    assertNull(exception.get())
  }
}

@TestApplication
@ParameterizedClass(name = "{0}")
@MethodSource("testPatterns")
class MergingQueueGuiSuspenderNestingTest(private val suspendPattern: String) {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)

    @JvmStatic
    fun testPatterns(): List<String> = listOf("1122", "1212", "1221", "2112", "2121", "2211")
  }

  private val project: Project get() = projectFixture.get()

  @Test
  @Disabled("Test is flaky because MergingQueueGuiSuspender has race conditions")
  fun testNestingSupported() {
    val guiSuspender = MergingQueueGuiSuspender()
    val progress = ProgressIndicatorBase()

    val phaser = Phaser(3)
    val exception = AtomicReference<Throwable?>()
    val actualOrder = ConcurrentLinkedDeque<Char>()

    fun suspendingTask(suspender: TaskSuspender, suspendPattern: String, id: Char) {
      try {
        while (suspendPattern[phaser.phase] != id) {
          phaser.arriveAndAwaitAdvanceWithTimeout()
        }
        actualOrder.add(id)

        guiSuspender.suspendAndRun("test activity $id", Runnable {
          do {
            assertTrue(suspender.isPaused())
            phaser.arriveAndAwaitAdvanceWithTimeout()
            assertTrue(suspender.isPaused())
          }
          while (suspendPattern[phaser.phase] != id)
          actualOrder.add(id)

          assertTrue(suspender.isPaused())
        })
      }
      catch (t: Throwable) {
        exception.set(t)
      }
      finally {
        phaser.arriveAndDeregister()
      }
    }

    runBlocking {
      val suspender = TaskSuspender.suspendable("Paused from text")
      withBackgroundProgress(project, "", suspender) {
        guiSuspender.setCurrentSuspenderAndSuspendIfRequested(suspender) {
          assertFalse(suspender.isPaused())

          Thread { suspendingTask(suspender, suspendPattern, '1') }.start()
          Thread { suspendingTask(suspender, suspendPattern, '2') }.start()

          repeat(suspendPattern.length) { phaser.arriveAndAwaitAdvanceWithTimeout() }
          phaser.arriveAndDeregister()

          assertFalse(suspender.isPaused())
        }
      }
    }

    exception.get()?.printStackTrace()
    assertNull(exception.get())
    assertEquals(suspendPattern, actualOrder.joinToString(separator = ""), "Self-check: actual execution order didn't match expected execution order")
  }
}