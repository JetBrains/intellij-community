// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.lang.psi

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class PatchHunkHeaderTest {
  @Test
  fun testParseWithCountsAndTail() {
    assertHeader("@@ -1,3 +1,4 @@ f", "1,3 1,4", "-1,3 +1,4")
  }

  @Test
  fun testParseOmittedCountsAreOne() {
    assertHeader("@@ -1 +1 @@", "1,1 1,1", "-1 +1")
  }

  @Test
  fun testParseNewFile() {
    assertHeader("@@ -0,0 +1,2 @@", "0,0 1,2", "-0,0 +1,2")
  }

  @Test
  fun testParseMalformedHeader() {
    assertNull(PatchHunkHeader.parse("@@ bad @@"))
  }

  @Test
  fun testParseNumberOutOfIntRange() {
    assertNull(PatchHunkHeader.parse("@@ -1,99999999999 +1 @@"))
  }

  @Test
  fun testParseStartAndCountWithSumOutOfIntRange() {
    assertNull(PatchHunkHeader.parse("@@ -2147483647,2 +1 @@"))
    assertNull(PatchHunkHeader.parse("@@ -1 +2147483647,1 @@"))
    assertHeader("@@ -2147483646,1 +1 @@", "2147483646,1 1,1", "-2147483646,1 +1")
  }

  @Test
  fun testParseContextHunkHeader() {
    assertNull(PatchHunkHeader.parse("*** 1,3 ****"))
  }

  private fun assertHeader(line: String, numbers: String, numbersText: String) {
    val header = PatchHunkHeader.parse(line)!!
    assertEquals(numbers, "${header.beforeStart},${header.beforeCount} ${header.afterStart},${header.afterCount}")
    assertEquals(numbersText, header.numbersRange.substring(line))
  }
}
