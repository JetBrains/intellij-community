package com.intellij.ide.starter

import com.intellij.tools.ide.util.common.withRetryOrThrowBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import kotlin.time.Duration

class WithRetryOrThrowTest {
  @Test
  fun `the failure of the last attempt is thrown`() {
    var attempts = 0

    val thrown = assertThrows<IllegalStateException> {
      withRetryOrThrowBlocking<Unit>("", retries = 3, delay = Duration.ZERO) {
        attempts++
        error("attempt $attempts")
      }
    }

    assertEquals("attempt 3", thrown.message)
    assertEquals(3, attempts)
  }

  @Test
  fun `no attempt runs with zero retries`() {
    var attempts = 0

    assertThrows<IllegalArgumentException> {
      withRetryOrThrowBlocking("", retries = 0, delay = Duration.ZERO) { attempts++ }
    }

    assertEquals(0, attempts)
  }

  @Test
  fun `the value of the first successful attempt is returned`() {
    var attempts = 0

    val value = withRetryOrThrowBlocking("", retries = 3, delay = Duration.ZERO) {
      attempts++
      if (attempts < 2) error("attempt $attempts")
      "value of attempt $attempts"
    }

    assertEquals("value of attempt 2", value)
    assertEquals(2, attempts)
  }
}
