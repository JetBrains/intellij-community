// Copyright 2000-2019 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.completion.ml.tracker

import com.intellij.completion.ml.personalization.session.CompletionQueryTrackerImpl
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class CompletionQueryTrackerTest {
  private val tracker = CompletionQueryTrackerImpl(System.currentTimeMillis())
  @Test
  fun `test no queries performed`() {
    checkTrackerStatus(1, 1, 1)
  }

  @Test
  fun `test one query performed`() {
    tracker.afterAppend('x')
    checkTrackerStatus(2, 2, 1)
  }

  @Test
  fun `test two distinct queries`() {
    tracker.afterAppend('f')
    tracker.afterAppend('o')
    checkTrackerStatus(3, 3, 1)
  }

  @Test
  fun `test append and remove char`() {
    tracker.afterAppend('f')
    tracker.afterTruncate()
    checkTrackerStatus(2, 3, 2)
  }

  @Test
  fun `test append twice and remove`() {
    tracker.afterAppend('f')
    tracker.afterAppend('o')
    tracker.afterTruncate()
    checkTrackerStatus(3, 4, 2)
  }

  @Test
  fun `test single truncate`() {
    tracker.afterTruncate()
    checkTrackerStatus(2, 2, 1)
  }

  @Test
  fun `test one append two truncate`() {
    tracker.afterAppend('f')
    tracker.afterTruncate()
    tracker.afterTruncate()
    checkTrackerStatus(3, 4, 1)
  }

  @Test
  fun `test append after truncate`() {
    tracker.afterTruncate()
    tracker.afterAppend('f')
    checkTrackerStatus(3, 3, 1)
  }

  @Test
  fun `test append the same after truncate`() {
    tracker.afterTruncate()
    tracker.afterAppend('f')
    tracker.afterTruncate()
    tracker.afterAppend('f')
    checkTrackerStatus(3, 5, 2)
  }

  private fun checkTrackerStatus(uniqueQueries: Int, totalQueries: Int, currentQueryFrequency: Int) {
    assertEquals(uniqueQueries, tracker.getUniqueQueriesCount())
    assertEquals(totalQueries, tracker.getTotalQueriesCount())
    assertEquals(currentQueryFrequency, tracker.getCurrentQueryFrequency())
  }
}