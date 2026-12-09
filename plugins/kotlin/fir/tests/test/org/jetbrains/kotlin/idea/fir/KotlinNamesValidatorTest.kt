// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir

import com.intellij.lang.refactoring.NamesValidator
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.refactoring.KotlinNamesValidator
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@TestApplication
class KotlinNamesValidatorTest {

    val validator: NamesValidator = KotlinNamesValidator()

    private fun isKeyword(string: String) = validator.isKeyword(string, null)
    private fun isIdentifier(string: String) = validator.isIdentifier(string, null)

    @Test
    fun testKeywords() {
        assertTrue(isKeyword("val"))
        assertTrue(isKeyword("class"))
        assertTrue(isKeyword("fun"))

        assertFalse(isKeyword("constructor"))
        assertFalse(isKeyword("123"))
        assertFalse(isKeyword("a.c"))
        assertFalse(isKeyword("-"))
    }

    @Test
    fun testIdentifiers() {
        assertTrue(isIdentifier("abc"))
        assertTrue(isIdentifier("q_q"))
        assertTrue(isIdentifier("constructor"))
        assertTrue(isIdentifier("`val`"))

        assertFalse(isIdentifier("val"))
        assertFalse(isIdentifier("class"))
        assertFalse(isIdentifier("fun"))
        assertFalse(isIdentifier("1"))
        assertFalse(isIdentifier("1abc"))
        assertFalse(isIdentifier("a.c"))
        assertFalse(isIdentifier("-"))
        assertFalse(isIdentifier("``"))
    }
}
