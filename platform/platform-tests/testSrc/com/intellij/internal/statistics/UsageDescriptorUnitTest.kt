// Copyright 2000-2021 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.internal.statistics

import com.intellij.internal.statistic.beans.MetricEvent
import com.intellij.testFramework.junit5.TestApplication
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Test

@TestApplication
class UsageDescriptorUnitTest {

  @Test
  fun `test compare usage descriptor`() {
    assertEquals(MetricEvent("abcd"), MetricEvent("abcd"))
    assertNotEquals(MetricEvent("abcd"), MetricEvent("efgh"))
    assertNotEquals(MetricEvent("ijkl"), MetricEvent("efgh"))
  }
}