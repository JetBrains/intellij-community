// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.diagnostic

import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test

class PlatformMemoryUtilTest {
  @Test
  fun `test memory stats are available`() {
    assertNotNull(PlatformMemoryUtil.getInstance().getCurrentProcessMemoryStats(),
                  "Platform memory stats are unavailable")
  }
}