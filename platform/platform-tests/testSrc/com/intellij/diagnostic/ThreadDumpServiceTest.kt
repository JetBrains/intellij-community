// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.diagnostic

import com.intellij.testFramework.junit5.TestApplication
import com.intellij.util.ui.EDT
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@TestApplication
class ThreadDumpServiceTest {
  @Test
  fun dumpSpecificThread() {
    val cookie = ThreadDumpService.getInstance().start(0, 50, 3, EDT.getEventDispatchThread())
    Thread.sleep(500)
    cookie.close()
    assertEquals(3, cookie.traces.size)
    for (throwable in cookie.traces) {
      assertTrue(throwable.stackTraceToString().contains("EventDispatchThread"), throwable.stackTraceToString())
    }
  }
}