// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.application.impl

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ExpirableExecutor
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.util.concurrency.AppExecutorUtil
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.async
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.Executor
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

@TestApplication
class ExpirableExecutorTest {
  @TestDisposable
  lateinit var testRootDisposable: Disposable

  @Test
  fun `test coroutine on background thread`(): Unit = runBlocking {
    checkBackgroundCoroutine(AppExecutorUtil.getAppExecutorService())
    checkBackgroundCoroutine(AppExecutorUtil.createBoundedApplicationPoolExecutor("Bounded", 1))
  }

  private suspend fun checkBackgroundCoroutine(executor: Executor) {
    val appExecutor = ExpirableExecutor.on(executor)
    GlobalScope.async(appExecutor.coroutineDispatchingContext()) {
      ApplicationManager.getApplication().assertIsNonDispatchThread()
    }.join()
  }

  @Test
  fun `test coroutine canceled once expired`() {
    val disposable = Disposer.newDisposable()
    Disposer.register(testRootDisposable, disposable)
    val context = ExpirableExecutor.on(AppExecutorUtil.getAppExecutorService())
      .expireWith(disposable)
      .coroutineDispatchingContext()

    val startSignal = Semaphore(0)

    runBlocking {
      val job = launch(context + CoroutineName("blabla")) {
        startSignal.tryAcquire(10, TimeUnit.SECONDS)
        this.ensureActive()
      }
      Disposer.dispose(disposable)
      startSignal.release()
      job.join()
      assertTrue(job.isCompleted && job.isCancelled)
    }
  }
}
