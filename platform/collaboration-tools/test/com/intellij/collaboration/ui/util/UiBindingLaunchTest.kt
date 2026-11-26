// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.collaboration.ui.util

import com.intellij.collaboration.async.stateFlowOf
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.EdtImmediate
import com.intellij.openapi.application.UI
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@TestApplication
class UiBindingLaunchTest {
  @Test
  fun `swing binding starts in place on the EDT without the write-intent lock`() = timeoutRunBlocking(context = Dispatchers.UI) {
    assertStartsInPlace(BindingAccess.SWING)
  }

  @Test
  fun `swing binding starts in place on the EDT with the write-intent lock`() = timeoutRunBlocking(context = Dispatchers.EDT) {
    assertStartsInPlace(BindingAccess.SWING)
  }

  @Test
  fun `model binding starts in place on the EDT with the write-intent lock`() = timeoutRunBlocking(context = Dispatchers.EDT) {
    assertStartsInPlace(BindingAccess.MODEL)
  }

  @Test
  fun `model binding is dispatched to the EDT with the write-intent lock when the caller has no lock`() =
    timeoutRunBlocking(context = Dispatchers.UI) {
      val handledWithLock = CompletableDeferred<Boolean>()
      val job = launchUiBinding(stateFlowOf(Unit), BindingAccess.MODEL) {
        handledWithLock.complete(ApplicationManager.getApplication().isWriteIntentLockAcquired)
      }
      assertFalse(handledWithLock.isCompleted)
      assertEquals(true, handledWithLock.await())
      job.cancel()
    }

  @Test
  fun `bindings start in place inside an immediate resumption`() = timeoutRunBlocking(context = Dispatchers.EDT) {
    withContext(Dispatchers.EdtImmediate) {
      var immediateStarted = false
      launch(Dispatchers.EdtImmediate) {
        immediateStarted = true
      }
      assertFalse(immediateStarted, "an immediate launch inside an immediate resumption is expected to be queued")

      assertStartsInPlace(BindingAccess.SWING)
      assertStartsInPlace(BindingAccess.MODEL)
    }
  }

  @Test
  fun `binding applies the current state value before it returns and follows the later values`() =
    timeoutRunBlocking(context = Dispatchers.UI) {
      val state = MutableStateFlow(1)
      var applied = 0
      val job = launchUiBinding(state) { applied = it }
      assertEquals(1, applied)

      state.value = 2
      while (applied != 2) {
        yield()
      }
      job.cancel()
    }

  @Test
  fun `swing binding stops in place when it is cancelled on the EDT without the write-intent lock`() =
    timeoutRunBlocking(context = Dispatchers.UI) {
      assertStopsInPlace(BindingAccess.SWING)
    }

  @Test
  fun `model binding stops in place when it is cancelled on the EDT with the write-intent lock`() =
    timeoutRunBlocking(context = Dispatchers.EDT) {
      assertStopsInPlace(BindingAccess.MODEL)
    }

  private fun CoroutineScope.assertStopsInPlace(access: BindingAccess) {
    val job = launchUiBinding(MutableStateFlow(Unit), access) {}
    job.cancel()
    assertTrue(job.isCompleted, "$access binding did not stop in place")
  }

  private fun CoroutineScope.assertStartsInPlace(access: BindingAccess) {
    var handled = false
    val job = launchUiBinding(stateFlowOf(Unit), access) {
      handled = true
    }
    assertTrue(handled, "$access binding did not handle the value in place")
    job.cancel()
  }
}
