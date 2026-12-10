// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.util.registry

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

class RegistryValueCacheRaceTest {
  private val value get() = Registry.get(KEY)

  @BeforeEach
  fun setUp() {
    // Bazel sharding can run this class before anything else loads the registry state.
    Registry.loadState(null, null)
  }

  @AfterEach
  fun tearDown() {
    value.resetToDefault()
  }

  @Test
  fun `a concurrent read does not keep the old value in the cache`() {
    val value = value
    value.setValue(false)
    val stop = AtomicBoolean()
    val reader = thread(name = "registry reader") {
      while (!stop.get()) {
        value.asBoolean()
      }
    }
    try {
      repeat(ITERATIONS) { iteration ->
        val expected = iteration % 2 == 0
        value.setValue(expected)
        assertEquals(expected, value.asBoolean(), "the value after setValue($expected), iteration $iteration")
      }
    }
    finally {
      stop.set(true)
      reader.join()
    }
  }

  private companion object {
    const val KEY = "registry.cache.race.test.boolean"
    const val ITERATIONS = 20_000
  }
}
