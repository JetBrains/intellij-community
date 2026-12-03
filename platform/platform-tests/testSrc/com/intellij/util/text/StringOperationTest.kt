// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("SpellCheckingInspection")
package com.intellij.util.text

import com.intellij.util.text.StringOperation.applyOperations
import com.intellij.util.text.StringOperation.insert
import com.intellij.util.text.StringOperation.remove
import com.intellij.util.text.StringOperation.replace
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class StringOperationTest {
  @Test
  fun `operation equivalence`() {
    assertEquals(replace(1, 1, "x"), insert(1, "x"))
    assertEquals(replace(1, 2, ""), remove(1, 2))
  }

  @Test
  fun `no operations`() {
    assertEquals("", applyOperations("", emptyList()))
    assertEquals("abc", applyOperations("abc", emptyList()))
  }

  @Test
  fun replace() {
    assertEquals("ac", applyOperations("abc", listOf(replace(1, 2, ""))))
    assertEquals("adc", applyOperations("abc", listOf(replace(1, 2, "d"))))
    assertEquals("abc", applyOperations("abc", listOf(replace(1, 1, ""))))
    assertEquals("adbc", applyOperations("abc", listOf(replace(1, 1, "d"))))
  }

  @Test
  fun `replace whole string`() {
    assertEquals("", applyOperations("", listOf(replace(0, 0, ""))))
    assertEquals("a", applyOperations("", listOf(replace(0, 0, "a"))))
    assertEquals("", applyOperations("abc", listOf(replace(0, 3, ""))))
    assertEquals("d", applyOperations("abc", listOf(replace(0, 3, "d"))))
  }

  @Test
  fun `replace ends`() {
    assertEquals("abc", applyOperations("abc", listOf(replace(0, 0, ""))))
    assertEquals("dabc", applyOperations("abc", listOf(replace(0, 0, "d"))))
    assertEquals("abc", applyOperations("abc", listOf(replace(3, 3, ""))))
    assertEquals("abcd", applyOperations("abc", listOf(replace(3, 3, "d"))))
  }

  @Test
  fun `replace outside of string`() {
    assertThrows<IndexOutOfBoundsException> {
      applyOperations("abc", listOf(replace(2, 4, "d")))
    }
  }

  @Test
  fun `insert outside of string`() {
    assertThrows<IndexOutOfBoundsException> {
      applyOperations("abc", listOf(replace(4, 4, "d")))
    }
  }

  @Test
  fun `remove outside of string`() {
    assertThrows<IndexOutOfBoundsException> {
      applyOperations("abc", listOf(replace(2, 4, "")))
    }
  }

  @Test
  fun `insert near remove`() {
    assertEquals("adc", applyOperations("abc", listOf(insert(1, "d"), remove(1, 2))))
    assertEquals("adc", applyOperations("abc", listOf(remove(1, 2), insert(2, "d"))))
    assertEquals("adec", applyOperations("abc", listOf(insert(1, "d"), remove(1, 2), insert(2, "e"))))
  }

  @Test
  fun `replace same empty range twice`() {
    assertEquals("", applyOperations("", listOf(replace(0, 0, ""), replace(0, 0, ""))))
    assertEquals("abc", applyOperations("abc", listOf(replace(1, 1, ""), replace(1, 1, ""))))
    assertEquals("adbc", applyOperations("abc", listOf(replace(1, 1, "d"), replace(1, 1, ""))))
    assertEquals("adbc", applyOperations("abc", listOf(replace(1, 1, ""), replace(1, 1, "d"))))
    assertEquals("adebc", applyOperations("abc", listOf(replace(1, 1, "d"), replace(1, 1, "e"))))
  }

  @Test
  fun `remove same range twice`() {
    assertThrows<IndexOutOfBoundsException> {
      applyOperations("abc", listOf(replace(1, 2, ""), replace(1, 2, "")))
    }
  }

  @Test
  fun `replace same range twice`() {
    assertThrows<IndexOutOfBoundsException> {
      applyOperations("abc", listOf(replace(1, 2, "d"), replace(1, 2, "e")))
    }
  }

  @Test
  fun `remove intersected ranges`() {
    assertThrows<IndexOutOfBoundsException> {
      applyOperations("abc", listOf(replace(0, 2, ""), replace(1, 3, "")))
    }
  }

  @Test
  fun `replace intersected ranges`() {
    assertThrows<IndexOutOfBoundsException> {
      applyOperations("abc", listOf(replace(0, 2, "d"), replace(1, 3, "e")))
    }
  }

  @Test
  fun `remove ranges with same start offset`() {
    assertThrows<IndexOutOfBoundsException> {
      applyOperations("abc", listOf(replace(1, 2, ""), replace(1, 3, "")))
    }
  }

  @Test
  fun `replace ranges with same start offset`() {
    assertThrows<IndexOutOfBoundsException> {
      applyOperations("abc", listOf(replace(1, 2, "d"), replace(1, 3, "e")))
    }
  }

  @Test
  fun `remove ranges with same end offset`() {
    assertThrows<IndexOutOfBoundsException> {
      applyOperations("abc", listOf(replace(0, 2, ""), replace(1, 2, "")))
    }
  }

  @Test
  fun `replace ranges with same end offset`() {
    assertThrows<IndexOutOfBoundsException> {
      applyOperations("abc", listOf(replace(0, 2, "d"), replace(1, 2, "e")))
    }
  }

  @Test
  fun `unsorted operations`() {
    assertEquals("bxxxc", applyOperations("abcde", listOf(remove(3, 5), insert(2, "xxx"), remove(0, 1))))
  }
}
