// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
@file:Suppress("DEPRECATION")

package com.intellij.internal.statistics

import com.intellij.internal.statistic.beans.newMetric
import com.intellij.internal.statistic.eventLog.FeatureUsageData
import com.intellij.testFramework.junit5.TestApplication
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@TestApplication
class MetricEventTest {

  @Test
  fun `test create new metric with data`() {
    val newMetric = newMetric("metric.with.data", FeatureUsageData().addPlace("MainMenu"))
    assertTrue(newMetric.eventId == "metric.with.data")
    assertTrue(newMetric.data.build().size == 1)
    assertTrue(newMetric.data.build()["place"] == "MainMenu")
  }

  @Test
  fun `test create new metric with string value`() {
    val newMetric = newMetric("metric.with.value", "metric.value")
    assertTrue(newMetric.eventId == "metric.with.value")
    assertTrue(newMetric.data.build().size == 1)
    assertTrue(newMetric.data.build()["value"] == "metric.value")
  }
}