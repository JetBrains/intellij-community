// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class EngineDisplayNameTest {
  @Test
  fun `the name has the engine name and the context`() {
    assertEquals("Docker · desktop-linux", engineDisplayName("Docker", "desktop-linux"))
  }

  @Test
  fun `the name without a context is the engine name`() {
    assertEquals("Docker", engineDisplayName("Docker", null))
    assertEquals("Docker", engineDisplayName("Docker", ""))
    assertEquals("Docker", engineDisplayName("Docker", "  "))
  }
}
