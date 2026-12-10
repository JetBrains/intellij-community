// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.refactoring.modplan

import com.intellij.refactoring.modplan.changeSignature.ModPlanSignatureChange
import com.intellij.refactoring.modplan.changeSignature.ModPlanSignatureChange.Parameter
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class ModPlanSignatureChangeTest {
  private fun roundTrip(change: ModPlanSignatureChange): ModPlanSignatureChange? = ModPlanSignatureChange.parse(change.format())

  @Test
  fun `format then parse gives the same change`() {
    val change = ModPlanSignatureChange(listOf(
      Parameter(1, "second", "Map<String, List<Integer>>", null),
      Parameter(0, "first", "int", null),
    ))

    assertEquals(change, roundTrip(change))
  }

  @Test
  fun `a new parameter keeps its default value`() {
    val change = ModPlanSignatureChange(listOf(Parameter(Parameter.NEW_PARAMETER, "count", "int", "42")))

    assertEquals("-1\tcount\tint\t42", change.format())
    assertEquals(change, roundTrip(change))
  }

  @Test
  fun `no default value and an empty default value stay different`() {
    val absent = ModPlanSignatureChange(listOf(Parameter(Parameter.NEW_PARAMETER, "count", "int", null)))
    val empty = ModPlanSignatureChange(listOf(Parameter(Parameter.NEW_PARAMETER, "count", "int", "")))

    assertEquals(absent, roundTrip(absent))
    assertEquals(empty, roundTrip(empty))
    assertNull(roundTrip(absent)!!.parameters.single().defaultValue)
    assertEquals("", roundTrip(empty)!!.parameters.single().defaultValue)
  }

  @Test
  fun `a tab, a line break and a backslash in a field survive`() {
    val change = ModPlanSignatureChange(listOf(Parameter(Parameter.NEW_PARAMETER, "text", "String", "\"a\tb\nc\r\\d\"")))

    assertEquals(change, roundTrip(change))
  }

  @Test
  fun `a line break of Windows is read`() {
    assertEquals(
      ModPlanSignatureChange(listOf(Parameter(0, "a", "int", null), Parameter(1, "b", "long", null))),
      ModPlanSignatureChange.parse("0\ta\tint\r\n1\tb\tlong\r\n"),
    )
  }

  @Test
  fun `a bad line gives null`() {
    assertNull(ModPlanSignatureChange.parse("0\tname"))
    assertNull(ModPlanSignatureChange.parse("0\ta\tint\t1\textra"))
    assertNull(ModPlanSignatureChange.parse("x\tname\tint"))
    assertNull(ModPlanSignatureChange.parse("-2\tname\tint"))
    assertNull(ModPlanSignatureChange.parse("0\t\tint"))
    assertNull(ModPlanSignatureChange.parse("0\tname\t"))
    assertNull(ModPlanSignatureChange.parse("0\tname\tint\t\\x"))
    assertNull(ModPlanSignatureChange.parse("0\tname\tint\t\\"))
    assertNull(ModPlanSignatureChange.parse("0\ta\tint\nbad"))
  }

  @Test
  fun `an empty text gives no parameters`() {
    assertEquals(ModPlanSignatureChange(emptyList()), ModPlanSignatureChange.parse(""))
    assertEquals("", ModPlanSignatureChange(emptyList()).format())
  }

  @Test
  fun `an old index below the index of a new parameter is not a parameter`() {
    assertThrows<IllegalArgumentException> { Parameter(-2, "name", "int", null) }
  }

  @Test
  fun `an empty name or an empty type text is not a parameter`() {
    assertThrows<IllegalArgumentException> { Parameter(0, "", "int", null) }
    assertThrows<IllegalArgumentException> { Parameter(0, "name", "", null) }
  }
}
