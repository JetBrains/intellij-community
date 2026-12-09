// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.lang.documentation.ide.impl

import com.intellij.ide.ActivityTracker
import com.intellij.openapi.application.UI
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@TestApplication
class DocumentationBrowserHistoryTest {
  @Test
  fun `each history change signals the activity tracker`(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.UI) {
      var page = 0
      val history = DocumentationBrowserHistory(snapshot = { page }, restore = { page = it })

      assertSignals("nextPage") { history.nextPage() }
      page = 1
      assertTrue(history.canBackward())
      assertFalse(history.canForward())

      assertSignals("backward") { history.backward() }
      assertFalse(history.canBackward())
      assertTrue(history.canForward())

      assertSignals("forward") { history.forward() }
      assertTrue(history.canBackward())
      assertFalse(history.canForward())

      assertSignals("clear") { history.clear() }
      assertFalse(history.canBackward())
      assertFalse(history.canForward())
    }
  }

  private fun assertSignals(change: String, action: () -> Unit) {
    val tracker = ActivityTracker.getInstance()
    val before = tracker.count
    action()
    val after = tracker.count
    assertTrue(after > before, "$change must increment ActivityTracker.count so that the toolbar updates Back and Forward, but the count stayed $before")
  }
}
