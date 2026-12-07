// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.internal.statistic.eventLog

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class StatisticsStartupHoldTest {
  @Test
  fun `a timeout ends the hold for the later events`() {
    val hold = CountDownLatch(1)

    StatisticsStartupHold.awaitOrRelease(hold, 1, TimeUnit.MILLISECONDS)

    assertThat(hold.count).isZero()
  }
}
