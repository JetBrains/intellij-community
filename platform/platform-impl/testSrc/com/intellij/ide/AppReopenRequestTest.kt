// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.application.impl.LaterInvocator
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.seconds

/** The test application has no visible frame, as an application that runs with no frame. */
@TestApplication
@Timeout(30)
internal class AppReopenRequestTest {
  @TestDisposable
  lateinit var disposable: Disposable

  @Test
  fun `a start of a second instance with no arguments tells the listeners when no frame is visible`(): Unit = timeoutRunBlocking {
    assertNull(CommandLineProcessor.findVisibleFrame(), "The test needs an application with no visible frame")
    val requests = countRequests()

    CommandLineProcessor.processExternalCommandLine(args = emptyList(), currentDirectory = null, focusApp = true)

    assertEquals(1, requests.get())
  }

  @Test
  fun `a start of a second instance tells the listeners while a modal dialog shows`(): Unit = timeoutRunBlocking {
    val modalities = mutableListOf<Boolean>()
    ApplicationManager.getApplication().messageBus.connect(disposable).subscribe(AppReopenRequestListener.TOPIC, object : AppReopenRequestListener {
      override fun appReopenRequested() {
        modalities.add(ModalityState.current() != ModalityState.nonModal())
      }
    })
    val dialog = Any()
    withContext(Dispatchers.EDT + ModalityState.any().asContextElement()) { LaterInvocator.enterModal(dialog) }
    try {
      withTimeout(10.seconds) {
        CommandLineProcessor.processExternalCommandLine(args = emptyList(), currentDirectory = null, focusApp = true)
      }
    }
    finally {
      withContext(Dispatchers.EDT + ModalityState.any().asContextElement()) { LaterInvocator.leaveModal(dialog) }
    }

    assertEquals(listOf(true), modalities, "The listener sees the modal dialog")
  }

  @Test
  fun `a command line with no arguments that asks for no focus tells no listener`(): Unit = timeoutRunBlocking {
    val requests = countRequests()

    CommandLineProcessor.processExternalCommandLine(args = emptyList(), currentDirectory = null)

    assertEquals(0, requests.get())
  }

  private fun countRequests(): AtomicInteger {
    val requests = AtomicInteger()
    ApplicationManager.getApplication().messageBus.connect(disposable).subscribe(AppReopenRequestListener.TOPIC, object : AppReopenRequestListener {
      override fun appReopenRequested() {
        requests.incrementAndGet()
      }
    })
    return requests
  }
}
