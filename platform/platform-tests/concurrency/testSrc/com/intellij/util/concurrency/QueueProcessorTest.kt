/*
 * Copyright 2000-2017 JetBrains s.r.o.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.intellij.util.concurrency

import com.intellij.execution.ExecutionException
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.diagnostic.DefaultLogger
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.drainUncaughtExceptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

private const val TIMEOUT_MS = 1000L

@TestApplication
class QueueProcessorTest {
  @TestDisposable
  lateinit var testRootDisposable: Disposable

  @Test
  fun `test waiting for returns on finish condition`() {
    var stop = false
    val semaphore = Semaphore(0)
    val processor = QueueProcessor<Any>({ semaphore.down() }, { stop })

    processor.add(1)
    stop = true
    semaphore.up()

    assertTrue(processor.waitFor(TIMEOUT_MS))
    processor.waitFor() // just in case let's check this method as well - hopefully, it won't hang since waitFor(timeout) works
  }

  @Test
  fun `test works fine after thrown exception`() {
    DefaultLogger.disableStderrDumping(testRootDisposable)

    val resultQueue = LinkedBlockingQueue<Any>()
    val queueProcessor = QueueProcessor<() -> Any> {
      try {
        resultQueue.add(it())
      }
      catch (e: Throwable) {
        resultQueue.add(e)
        throw e
      }
    }

    fun check(expectedResult: Any, item: () -> Any) {
      queueProcessor.add(item)
      assertEquals(expectedResult, resultQueue.poll(TIMEOUT_MS, TimeUnit.MILLISECONDS))
      assertThat(resultQueue).isEmpty()
    }

    fun check(expectedResult: Number) = check(expectedResult) { expectedResult }
    val thrownExceptions = mutableListOf<Throwable>()
    fun check(expectedException: Throwable) = check(expectedException) {
      throw expectedException.also {
        thrownExceptions.add(it)
        it.addSuppressed(Throwable())
      }
    }

    check(1)
    check(Throwable())
    check(2)
    check(Error())
    check(3)
    check(RuntimeException())
    check(4)
    check(ProcessCanceledException())  // this used to make the remaining queue elements stuck
    check(5)
    check(Exception())
    check(6)
    check(ExecutionException("EE"))
    check(7)

    // In the unit test mode, the processor rethrows each exception, so the pooled thread reports it as uncaught.
    val expectedUncaught = thrownExceptions.filter { it !is ProcessCanceledException }
    val drained = mutableListOf<Throwable>()
    val deadline = System.currentTimeMillis() + 10 * TIMEOUT_MS
    while (drained.size < expectedUncaught.size && System.currentTimeMillis() < deadline) {
      drained += drainUncaughtExceptions { e -> expectedUncaught.any { it === e } }
      Thread.sleep(10)
    }
  }

  @Test
  fun `test it's a bad idea to wait in EDT`() {
    val processor = QueueProcessor<String>({ _, r -> r.run()}, true, QueueProcessor.ThreadToUse.AWT, { _ -> false })
    processor.add("")
    timeoutRunBlocking {
      withContext(Dispatchers.EDT) {
        ThreadingAssertions.assertEventDispatchThread()
        assertThrows(Exception::class.java) { processor.waitFor() }
        assertThrows(Exception::class.java) { processor.waitFor(1) }
      }
    }
    PlatformTestUtil.waitForFuture(ApplicationManager.getApplication().executeOnPooledThread { processor.waitFor() }, 100_000)
    PlatformTestUtil.waitForFuture(ApplicationManager.getApplication().executeOnPooledThread { processor.waitFor(2) }, 100_000)
  }
}