// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.tests

import com.intellij.tools.testsPlanRunner.TestPlanRunner
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class JUnit5TestSessionListenerTest {
  @Test
  fun `the plan runner sets the property that the listener reads`() {
    assertThat(TestPlanRunner.LAZY_TIMINGS_CALIBRATION_PROPERTY).isEqualTo(JUnit5TestSessionListener.LAZY_TIMINGS_CALIBRATION_PROPERTY)
  }

  @Test
  fun `on TeamCity the listener prints the timings statistics without the property`() {
    assertThat(JUnit5TestSessionListener.printsTimingsStatistics(true, null)).isTrue()
    assertThat(JUnit5TestSessionListener.printsTimingsStatistics(true, "false")).isTrue()
  }

  @Test
  fun `the property keeps the listener from the timings statistics on TeamCity`() {
    assertThat(JUnit5TestSessionListener.printsTimingsStatistics(true, "true")).isFalse()
  }

  @Test
  fun `outside TeamCity the listener never prints the timings statistics`() {
    assertThat(JUnit5TestSessionListener.printsTimingsStatistics(false, null)).isFalse()
    assertThat(JUnit5TestSessionListener.printsTimingsStatistics(false, "true")).isFalse()
  }
}
