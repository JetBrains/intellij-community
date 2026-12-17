// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.util.containers

import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

internal class ConcurrentObjectMapResizeTest {
  @Test
  fun `look up int key zero through two resizes`() {
    val map = ConcurrentIntObjectHashMap<Any>()
    val value = Any()
    map.put(0, value)
    val oldTable = map.table

    for (key in 1..2 * oldTable.size) {
      map.put(key, Any())
    }

    assertTrue(map.table.size >= 4 * oldTable.size)
    assertSame(value, oldTable[0].find(0, 0)?.`val`)
  }

  @Test
  fun `look up long key zero through two resizes`() {
    val map = ConcurrentLongObjectHashMap<Any>()
    val value = Any()
    map.put(0L, value)
    val oldTable = map.table

    for (key in 1L..2L * oldTable.size) {
      map.put(key, Any())
    }

    assertTrue(map.table.size >= 4 * oldTable.size)
    assertSame(value, oldTable[0].find(0, 0L)?.`val`)
  }
}
