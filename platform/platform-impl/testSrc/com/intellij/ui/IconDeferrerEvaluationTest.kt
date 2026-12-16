// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ui

import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.util.ui.EmptyIcon
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import javax.swing.Icon

/**
 * The deferrer computes an icon at once while the evaluation of a deferred icon runs, and it defers the icon at other times.
 * The evaluation can suspend and resume on another worker, as `readAction` can.
 */
@TestApplication
internal class IconDeferrerEvaluationTest {
  private val startThread = Executors.newSingleThreadExecutor { Thread(it, "start") }
  private val resumeThread = Executors.newSingleThreadExecutor { Thread(it, "resume") }
  private val otherThread = Executors.newSingleThreadExecutor { Thread(it, "other") }

  /** Like a pool of workers: the coroutine starts on [startThread] and resumes on [resumeThread] after each suspension. */
  private val workers = run {
    val dispatches = AtomicInteger()
    Executor { if (dispatches.getAndIncrement() == 0) startThread.execute(it) else resumeThread.execute(it) }.asCoroutineDispatcher()
  }

  @AfterEach
  fun shutDownThreads() {
    startThread.shutdownNow()
    resumeThread.shutdownNow()
    otherThread.shutdownNow()
  }

  @Test
  fun `no thread keeps the evaluation after the evaluation resumes on another thread`(): Unit = timeoutRunBlocking {
    withContext(workers) {
      IconDeferrerImpl.evaluateDeferred { suspendAndResumeOnAnotherThread() }
    }

    assertThat(deferOn(startThread)).describedAs("an icon deferred on the start thread").isInstanceOf(DeferredIconImpl::class.java)
    assertThat(deferOn(resumeThread)).describedAs("an icon deferred on the resume thread").isInstanceOf(DeferredIconImpl::class.java)
  }

  @Test
  fun `the evaluation computes an icon at once after a resume on another thread`(): Unit = timeoutRunBlocking {
    val icon = withContext(workers) {
      IconDeferrerImpl.evaluateDeferred {
        suspendAndResumeOnAnotherThread()
        defer()
      }
    }

    assertThat(icon).isSameAs(EVALUATED)
  }

  @Test
  fun `the evaluation computes an icon at once after an inner evaluation ends`(): Unit = timeoutRunBlocking {
    val icon = withContext(workers) {
      IconDeferrerImpl.evaluateDeferred {
        IconDeferrerImpl.evaluateDeferred { suspendAndResumeOnAnotherThread() }
        defer()
      }
    }

    assertThat(icon).isSameAs(EVALUATED)
  }

  private suspend fun suspendAndResumeOnAnotherThread() {
    withContext(otherThread.asCoroutineDispatcher()) {}
  }

  private fun defer(): Icon = IconDeferrer.getInstance().defer(null, Any()) { EVALUATED }

  private fun deferOn(thread: ExecutorService): Icon = thread.submit<Icon> { defer() }.get()

  private companion object {
    val EVALUATED: Icon = EmptyIcon.create(7)
  }
}
