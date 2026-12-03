// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.application

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationListener
import com.intellij.openapi.application.EDT
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.util.application
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals

@TestApplication
class WriteActionListenerTest {
  @TestDisposable
  lateinit var testRootDisposable: Disposable

  private class CountingWriteActionListener : ApplicationListener {
    val beforeWriteActionStartCount: AtomicInteger = AtomicInteger()
    var afterWriteActionFinishedCount: AtomicInteger = AtomicInteger()
    val writeActionStartCount: AtomicInteger = AtomicInteger()
    var writeActionFinishedCount: AtomicInteger = AtomicInteger()

    override fun beforeWriteActionStart(action: Any) {
      beforeWriteActionStartCount.incrementAndGet()
    }

    override fun afterWriteActionFinished(action: Any) {
      afterWriteActionFinishedCount.incrementAndGet()
    }

    override fun writeActionStarted(action: Any) {
      writeActionStartCount.incrementAndGet()
    }

    override fun writeActionFinished(action: Any) {
      writeActionFinishedCount.incrementAndGet()
    }

    fun assertState(beforeWriteActionStartCount: Int, afterWriteActionFinishedCount: Int,
                    writeActionStartCount: Int, writeActionFinishedCount: Int) {
      assertEquals(beforeWriteActionStartCount, this.beforeWriteActionStartCount.get())
      assertEquals(afterWriteActionFinishedCount, this.afterWriteActionFinishedCount.get())
      assertEquals(writeActionStartCount, this.writeActionStartCount.get())
      assertEquals(writeActionFinishedCount, this.writeActionFinishedCount.get())
    }
  }

  @Test
  fun testNestedWriteActionsBlocking(): Unit = timeoutRunBlocking {
    val listener = CountingWriteActionListener()
    application.addApplicationListener(listener, testRootDisposable)

    withContext(Dispatchers.EDT) {
      application.runWriteAction {
        listener.assertState(1, 0, 1, 0)
        application.runWriteAction {
          listener.assertState(1, 0, 2, 0)
        }
        listener.assertState(1, 0, 2, 1)
      }
      listener.assertState(1, 1, 2, 2)
    }
  }
}