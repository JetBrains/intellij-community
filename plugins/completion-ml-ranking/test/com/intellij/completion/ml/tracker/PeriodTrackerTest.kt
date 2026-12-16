// Copyright 2000-2019 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.completion.ml.tracker

import com.intellij.completion.ml.personalization.session.PeriodTracker
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class PeriodTrackerTest {
  private val tracker = PeriodTracker()
  @Test
  fun `test consistent when empty`() {
    assertEquals(0L, tracker.totalTime(null))
    assertEquals(0, tracker.count(null))
    assertEquals(0.0, tracker.average(null))
    assertNull(tracker.minDuration(null))
    assertNull(tracker.maxDuration(null))
  }

  @Test
  fun `test empty with while current period is in process`() {
    assertEquals(42L, tracker.totalTime(42))
    assertEquals(1, tracker.count(100))
    assertEquals(15.0, tracker.average(15))
    assertEquals(100L, tracker.minDuration(100))
    assertEquals(200L, tracker.maxDuration(200))
  }

  @Test
  fun `test consistent if past observations exist`() {
    tracker.addDuration(100)
    assertEquals(100L, tracker.totalTime(null))
    assertEquals(142L, tracker.totalTime(42))

    assertEquals(1, tracker.count(null))
    assertEquals(2, tracker.count(100))

    assertEquals(100.0, tracker.average(null))
    assertEquals(70.0, tracker.average(40))

    assertEquals(100L, tracker.minDuration(null))
    assertEquals(100L, tracker.minDuration(150))
    assertEquals(30L, tracker.minDuration(30))

    assertEquals(100L, tracker.maxDuration(null))
    assertEquals(100L, tracker.maxDuration(30))
    assertEquals(200L, tracker.maxDuration(200))
  }
}
