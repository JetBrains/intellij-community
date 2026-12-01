// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.application.impl

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.WriteIntentReadAction
import com.intellij.openapi.application.WriteIntentReadActionListener
import com.intellij.openapi.application.ex.ApplicationManagerEx
import com.intellij.openapi.application.runWriteAction
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.util.ui.EDT
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import javax.swing.SwingUtilities

@TestApplication
internal class WriteIntentLockParallelizationListenerTest {

  @Test
  fun `parallelizeLock notifies listener before parallelization starts and ends`(@TestDisposable disposable: Disposable) {
    val events = mutableListOf<String>()
    ApplicationManagerEx.getApplicationEx().addWriteIntentReadActionListener(object : WriteIntentReadActionListener {
      override fun beforeWriteIntentLockParallelizationStarts() {
        events.add("start")
      }

      override fun beforeWriteLockParallelizationEnds(isWriteActionPending: Boolean) {
        events.add("end:$isWriteActionPending")
        runWriteAction { events.add("end-write") }
      }
    }, disposable)

    runOnEdtWithoutLock {
      WriteIntentReadAction.run {
        val (_, cleanup) = ApplicationManager.getApplication().threadingSupport.parallelizeLock(false)
        try {
          events.add("body")
        }
        finally {
          cleanup()
        }
      }
    }

    assertEquals(listOf("start", "body", "end:false", "end-write"), events)
  }

  @Test
  fun `temporary write-intent lock release notifies listener before start and end`(@TestDisposable disposable: Disposable) {
    val events = mutableListOf<String>()
    ApplicationManagerEx.getApplicationEx().addWriteIntentReadActionListener(object : WriteIntentReadActionListener {
      override fun beforeWriteIntentLockParallelizationStarts() {
        events.add("start")
      }

      override fun beforeWriteLockParallelizationEnds(isWriteActionPending: Boolean) {
        events.add("end:$isWriteActionPending")
        runWriteAction { events.add("end-write") }
      }
    }, disposable)

    runOnEdtWithoutLock {
      WriteIntentReadAction.run {
        ApplicationManager.getApplication().threadingSupport
          .releaseTheAcquiredWriteIntentLockThenExecuteActionAndTakeWriteIntentLockBack {
            events.add("body")
          }
      }
    }

    assertEquals(listOf("start", "body", "end:false", "end-write"), events)
  }

  private fun runOnEdtWithoutLock(action: () -> Unit) {
    if (EDT.isCurrentThreadEdt()) {
      action()
      return
    }
    var failure: Throwable? = null
    SwingUtilities.invokeAndWait {
      try {
        action()
      }
      catch (t: Throwable) {
        failure = t
      }
    }
    failure?.let { throw it }
  }
}
