// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.progress.util

import com.intellij.openapi.application.EDT
import com.intellij.openapi.project.Project
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.util.concurrency.Semaphore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test
import java.awt.EventQueue
import kotlin.time.Duration.Companion.milliseconds

@TestApplication
abstract class ProgressWindowTestCase<Process> {
  companion object {
    @JvmStatic
    protected val projectFixture = projectFixture()
  }

  protected val project: Project
    get() = projectFixture.get()

  protected val TIMEOUT_MS = 30_000L

  abstract fun Process.use(block: () -> Unit)
  abstract fun createProcess(): Process
  abstract suspend fun runProcessOnEdt(process: Process, block: () -> Unit)
  abstract suspend fun createAndRunProcessOffEdt(deferredProcess: CompletableDeferred<Process>, mayComplete: Semaphore)
  abstract fun showDialog(process: Process)

  abstract fun assertUninitialized(process: Process)

  abstract fun assertInitialized(process: Process)

  @Test
  fun `test can start off EDT, still running when processing EventQueue`(): Unit = runTestOnEdt {
    val mayComplete = Semaphore(1)
    val deferredProcess = CompletableDeferred<Process>()

    launch(Dispatchers.Default) {
      assertIsNotDispatchThread()
      createAndRunProcessOffEdt(deferredProcess, mayComplete)
    }

    try {
      val process = deferredProcess.await()
      assertUninitialized(process)
      PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue() // tries to initialize on EDT
      assertInitialized(process)
    }
    finally {
      mayComplete.up()
    }
  }

  @Test
  fun `test can create off EDT, disposed after processing EventQueue`(): Unit = runTestOnEdt {
    val process = createProcessOffEdt()
    process.use {
      assertUninitialized(process)
      PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue() // tries to initialize on EDT
    } // dispose
    assertInitialized(process)
  }

  @Test
  fun `test can create off EDT, already disposed when processing EventQueue`(): Unit = runTestOnEdt {
    val process = createProcessOffEdt()
    process.use {
      assertUninitialized(process)
    } // dispose
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue() // tries to initialize on EDT
    assertUninitialized(process)
  }

  @Test
  fun `test will initialize on-demand on EDT`(): Unit = runTestOnEdt {
    val process = createProcessOffEdt()
    assertUninitialized(process)
    runProcessOnEdt(process) {
      showDialog(process)
      assertInitialized(process)
    }
  }

  private suspend fun createProcessOffEdt(): Process {
    return withContext(Dispatchers.Default) {
      assertIsNotDispatchThread()
      createProcess()
    }
  }

  protected fun assertIsNotDispatchThread() {
    Assertions.assertFalse(EventQueue.isDispatchThread(), "should not be running on dispatch thread")
  }

  /**
   * Runs [block] on the EDT and keeps the EDT blocked while [block] waits, so the EDT runs an event only when [block] pumps the queue.
   */
  protected fun runTestOnEdt(block: suspend CoroutineScope.() -> Unit): Unit = timeoutRunBlocking((2 * TIMEOUT_MS).milliseconds, context = Dispatchers.EDT) {
    runBlocking {
      withTimeout(TIMEOUT_MS) {
        block()
      }
    }
  }
}