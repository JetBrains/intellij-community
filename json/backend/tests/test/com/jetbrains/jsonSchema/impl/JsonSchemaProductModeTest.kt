// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.jsonSchema.impl

import com.intellij.platform.productMode.ProductMode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class JsonSchemaProductModeTest {
  @Test
  fun `only a process without a backend to ask hosts the schema model`() {
    for (mode in ProductMode.entries) {
      val expected = when (mode) {
        ProductMode.MONOLITH,
        ProductMode.BACKEND,
        ProductMode.LANGUAGE_SERVER,
        ProductMode.LIGHT_MONOLITH,
        ProductMode.LIGHT_REMOTE,
          -> true
        ProductMode.FRONTEND,
        ProductMode.LIGHT_WITH_RD_CONNECTION,
          -> false
      }
      assertEquals(expected, doesProcessHostSchemaModel(mode), mode.name)
    }
  }
}
