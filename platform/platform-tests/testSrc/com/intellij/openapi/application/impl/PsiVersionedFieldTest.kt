// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.application.impl

import com.intellij.psi.impl.source.tree.mvcc.PsiVersionedField
import com.intellij.psi.impl.source.tree.mvcc.VersionedPayloadMap
import com.intellij.testFramework.junit5.TestApplication
import org.junit.jupiter.api.Test
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

@TestApplication
internal class PsiVersionedFieldTest {

  @Test
  fun `a value of the owner version is stored without a map and is visible from the owner version on`() {
    val value = Value("value")
    val stored = PsiVersionedField.craftNewValue(null, 10, 10, value)

    assertSame(value, stored)
    assertFalse(PsiVersionedField.needsCleanup(stored))
    assertNull(PsiVersionedField.get<Value>(stored, 10, 8))
    assertSame(value, PsiVersionedField.get<Value>(stored, 10, 10))
    assertSame(value, PsiVersionedField.get<Value>(stored, 10, 11))
    assertSame(value, PsiVersionedField.get<Value>(stored, 10, 20))
  }

  @Test
  fun `a value of a forked owner version is visible in that version only`() {
    val forked = Value("forked")
    val stored = PsiVersionedField.craftNewValue(null, 11, 11, forked)

    assertSame(forked, PsiVersionedField.get<Value>(stored, 11, 11))
    assertNull(PsiVersionedField.get<Value>(stored, 11, 12))
  }

  @Test
  fun `a value of the owner version replaces the stored value`() {
    val first = Value("first")
    val second = Value("second")
    val stored = PsiVersionedField.craftNewValue(PsiVersionedField.craftNewValue(null, 10, 10, first), 10, 10, second)

    assertSame(second, stored)
    assertNull(PsiVersionedField.craftNewValue(stored, 10, 10, null))
  }

  @Test
  fun `the same value in a reachable version changes nothing`() {
    val value = Value("value")
    val stored = PsiVersionedField.craftNewValue(null, 10, 10, value)

    assertSame(stored, PsiVersionedField.craftNewValue(stored, 10, 12, value))
    assertSame(stored, PsiVersionedField.craftNewValue(stored, 10, 11, value))
  }

  @Test
  fun `null in a version that is not the owner version is stored explicitly`() {
    val stored = PsiVersionedField.craftNewValue(null, 10, 12, null)

    assertIs<VersionedPayloadMap>(stored)
    assertTrue(PsiVersionedField.isErasedFor(stored, 10, 12))
    assertNull(PsiVersionedField.craftNewValue(null, 10, 10, null))
  }

  @Test
  fun `a value of an older version stays invisible after null in a newer version`() {
    // a reader at version 12 computes the value while a writer at version 14 erases it
    val erased = PsiVersionedField.craftNewValue(null, 10, 14, null)
    val stored = PsiVersionedField.craftNewValue(erased, 10, 12, Value("stale"))

    assertNull(PsiVersionedField.get<Value>(stored, 10, 14))
    assertNull(PsiVersionedField.get<Value>(stored, 10, 16))
    assertTrue(PsiVersionedField.isErasedFor(stored, 10, 14))
  }

  @Test
  fun `a value of the owner version stays invisible after null in a newer version`() {
    val erased = PsiVersionedField.craftNewValue(null, 10, 12, null)
    val stored = PsiVersionedField.craftNewValue(erased, 10, 10, Value("stale"))

    assertNull(PsiVersionedField.get<Value>(stored, 10, 12))
  }

  @Test
  fun `direct null is erased only for the owner version`() {
    assertTrue(PsiVersionedField.isErasedFor(null, 10, 10))
    assertFalse(PsiVersionedField.isErasedFor(null, 10, 12))
    assertFalse(PsiVersionedField.isErasedFor(Value("value"), 10, 10))
    assertFalse(PsiVersionedField.isErasedFor(PsiVersionedField.craftNewValue(null, 10, 12, Value("value")), 10, 12))
  }

  @Test
  fun `a value of a newer version keeps the older value for the older versions`() {
    val older = Value("older")
    val newer = Value("newer")
    val stored = PsiVersionedField.craftNewValue(PsiVersionedField.craftNewValue(null, 10, 10, older), 10, 12, newer)

    assertIs<VersionedPayloadMap>(stored)
    assertTrue(PsiVersionedField.needsCleanup(stored))
    assertSame(older, PsiVersionedField.get<Value>(stored, 10, 10))
    assertSame(older, PsiVersionedField.get<Value>(stored, 10, 11))
    assertSame(newer, PsiVersionedField.get<Value>(stored, 10, 12))
  }

  @Test
  fun `a value of a version that is not the owner version needs a map`() {
    val value = Value("value")
    val stored = PsiVersionedField.craftNewValue(null, 10, 12, value)

    assertIs<VersionedPayloadMap>(stored)
    assertNull(PsiVersionedField.get<Value>(stored, 10, 10))
    assertSame(value, PsiVersionedField.get<Value>(stored, 10, 12))
  }

  @Test
  fun `null in a newer version hides the value from the newer versions only`() {
    val older = Value("older")
    val stored = PsiVersionedField.craftNewValue(PsiVersionedField.craftNewValue(null, 10, 10, older), 10, 12, null)

    assertSame(older, PsiVersionedField.get<Value>(stored, 10, 10))
    assertNull(PsiVersionedField.get<Value>(stored, 10, 12))
  }

  @Test
  fun `the cleanup gives back the value itself when one version stays`() {
    val older = Value("older")
    val newer = Value("newer")
    val stored = PsiVersionedField.craftNewValue(PsiVersionedField.craftNewValue(null, 10, 10, older), 10, 12, newer)

    assertSame(stored, PsiVersionedField.craftCleanedUp(stored, 10, 10))
    val cleaned = PsiVersionedField.craftCleanedUp(stored, 10, 12)
    assertSame(newer, cleaned)
    assertSame(newer, PsiVersionedField.get<Value>(cleaned, 10, 12))
    assertSame(newer, PsiVersionedField.get<Value>(cleaned, 10, 14))
  }

  @Test
  fun `the cleanup keeps a map when the owner version is forked`() {
    val forked = Value("forked")
    val newer = Value("newer")
    val stored = PsiVersionedField.craftNewValue(PsiVersionedField.craftNewValue(null, 11, 11, forked), 11, 12, newer)

    val cleaned = PsiVersionedField.craftCleanedUp(stored, 11, 12)
    assertIs<VersionedPayloadMap>(cleaned)
    assertSame(newer, PsiVersionedField.get<Value>(cleaned, 11, 12))
  }

  @Test
  fun `the cleanup keeps a map when the remaining version is newer than the barrier`() {
    val older = Value("older")
    val newer = Value("newer")
    val stored = PsiVersionedField.craftNewValue(PsiVersionedField.craftNewValue(null, 10, 10, older), 10, 14, newer)

    val cleaned = PsiVersionedField.craftCleanedUp(stored, 10, 12)
    assertSame(stored, cleaned)
    assertSame(older, PsiVersionedField.get<Value>(cleaned, 10, 12))
  }

  @Test
  fun `the cleanup gives back null when the newest version stores null`() {
    val older = Value("older")
    val stored = PsiVersionedField.craftNewValue(PsiVersionedField.craftNewValue(null, 10, 10, older), 10, 12, null)

    assertNull(PsiVersionedField.craftCleanedUp(stored, 10, 12))
  }

  @Test
  fun `the cleanup keeps a value without a map`() {
    val value = Value("value")

    assertSame(value, PsiVersionedField.craftCleanedUp(value, 10, 20))
    assertNull(PsiVersionedField.craftCleanedUp(null, 10, 20))
  }

  private class Value(private val name: String) {
    override fun toString(): String = name
  }
}
