// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.internal.statistic.collectors.fus.os

import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedClass
import org.junit.jupiter.params.provider.MethodSource
import kotlin.test.assertEquals

@ParameterizedClass(name = "{0}")
@MethodSource("data")
class LinuxSessionTypeCollectorTest(private val sessionTypeEnvVar: String?, private val reportedValue: String) {

  companion object {
    @JvmStatic
    fun data() : List<Array<String?>> {
      return listOf(
          arrayOf(null, "empty"),
          arrayOf("foo", "Unknown"),
          arrayOf("tty", "Terminal"),
          arrayOf("x11", "X11"),
          arrayOf("wayland", "Wayland"))
    }
  }

  @Test
  fun `test session type parser`() {
    assertEquals(reportedValue, LinuxWindowManagerUsageCollector.toReportedSessionName(sessionTypeEnvVar))
  }
}