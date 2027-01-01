// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package com.intellij.ide.ui

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.common.waitUntil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.util.ui.EDT
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Duration.Companion.seconds

/** Checks that a change of a key of `UISettingsKeys` reaches each [UISettingsListener]. */
@TestApplication
class UISettingsKeysNotificationTest {
  @BeforeEach
  @AfterEach
  fun dropStoredSettings(): Unit = timeoutRunBlocking(60.seconds) {
    dropStoredUISettings()
  }

  @Test
  fun `a change of a key fires the UI settings listeners once on the EDT`(@TestDisposable disposable: Disposable): Unit = timeoutRunBlocking(60.seconds) {
    val eventsOnEdt = eventsOf(disposable, record = { EDT.isCurrentThreadEdt() }) {
      writeUISettingsKey(UISettingsKeyIdentities.SINGLE_STRIPE, true)
    }

    assertEquals(listOf(true), eventsOnEdt)
  }

  @Test
  fun `a setter updates the component before the UI settings listeners run`(@TestDisposable disposable: Disposable): Unit = timeoutRunBlocking(60.seconds) {
    val componentValues = eventsOf(disposable, record = { NotRoamableUiSettings.getInstance().experimentalSingleStripe }) {
      UISettings.getInstance().experimentalSingleStripe = true
    }

    assertEquals(listOf(true), componentValues)
  }

  @Test
  fun `a second initialized instance of the UI settings adds no event`(@TestDisposable disposable: Disposable): Unit = timeoutRunBlocking(60.seconds) {
    UISettings().initializeComponent()

    val eventsOnEdt = eventsOf(disposable, record = { EDT.isCurrentThreadEdt() }) {
      writeUISettingsKey(UISettingsKeyIdentities.SINGLE_STRIPE, true)
    }

    assertEquals(listOf(true), eventsOnEdt)
  }

  @Test
  fun `a key scope that gets a completed coroutine scope adds no event`(@TestDisposable disposable: Disposable): Unit = timeoutRunBlocking(60.seconds) {
    val completedScope = CoroutineScope(Job())
    completedScope.cancel()
    UISettingsKeysScope(completedScope)

    val eventsOnEdt = eventsOf(disposable, record = { EDT.isCurrentThreadEdt() }) {
      writeUISettingsKey(UISettingsKeyIdentities.SINGLE_STRIPE, true)
    }

    assertEquals(listOf(true), eventsOnEdt)
  }

  /**
   * Runs [change] and returns, for each UI settings event that follows it, the value that [record] returns in the
   * listener.
   */
  private suspend fun <T> eventsOf(
    disposable: Disposable,
    record: () -> T,
    change: suspend () -> Unit,
  ): List<T> {
    UISettings.getInstance()
    // Lets the events of the reload of the setup pass before the count starts.
    withContext(Dispatchers.EDT) {}
    val events = CopyOnWriteArrayList<T>()
    ApplicationManager.getApplication().messageBus.connect(disposable).subscribe(UISettingsListener.TOPIC, UISettingsListener {
      events.add(record())
    })

    change()

    waitUntil("a listener gets the change") { events.isNotEmpty() }
    withContext(Dispatchers.EDT) {}
    return events.toList()
  }
}
