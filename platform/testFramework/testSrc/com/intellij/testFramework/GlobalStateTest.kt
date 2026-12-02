// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.testFramework

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.io.PrintStream

class GlobalStateTest {
  /** A second test plan, such as the rerun of the failed tests, gives the streams a new interceptor and remembers it. */
  @Test
  fun `the check compares the streams with the remembered ones`() {
    val planOut = System.out
    val planErr = System.err
    val nextPlanOut = PrintStream(ByteArrayOutputStream())
    val nextPlanErr = PrintStream(ByteArrayOutputStream())
    try {
      System.setOut(nextPlanOut)
      System.setErr(nextPlanErr)
      GlobalState.rememberSystemStreams()
      GlobalState.checkSystemStreams()

      System.setOut(planOut)
      assertThatThrownBy { GlobalState.checkSystemStreams() }.hasMessageContaining("'System.out' has changed")
      assertThat(System.out).isSameAs(nextPlanOut)
    }
    finally {
      System.setOut(planOut)
      System.setErr(planErr)
      GlobalState.rememberSystemStreams()
    }
  }
}
