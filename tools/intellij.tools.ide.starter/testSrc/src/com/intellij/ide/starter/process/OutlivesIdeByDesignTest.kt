package com.intellij.ide.starter.process

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class OutlivesIdeByDesignTest {
  @Test
  fun `the agent host of Air is no leak of the IDE under its cut and its full name`() {
    assertTrue(outlivesIdeByDesign("air-agent-host-"))
    assertTrue(outlivesIdeByDesign("air-agent-host-08ede0625bec7e99.exe"))
  }

  @Test
  fun `another process is a leak`() {
    assertFalse(outlivesIdeByDesign("cef_server"))
    assertFalse(outlivesIdeByDesign("air-mux"))
  }
}
