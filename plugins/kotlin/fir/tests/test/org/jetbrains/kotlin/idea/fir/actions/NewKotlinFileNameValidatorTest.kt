// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.fir.actions

import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.actions.NewKotlinFileNameValidator
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@TestApplication
class NewKotlinFileNameValidatorTest {
    companion object {
        private const val EMPTY_PARTS_ERROR = "Name can't have empty parts"
        private const val EMPTY_ERROR = "Name can't be empty"
        private const val UNDERSCORE_ERROR = "Name can't consist only of underscores"
    }

    @Test
    fun testEmptyName() {
        validateName("", EMPTY_ERROR)
    }

    @Test
    fun testSpaces() {
        validateName("    ", EMPTY_ERROR)
    }

    @Test
    fun testEmptyEnd() {
        validateName("Foo/", EMPTY_PARTS_ERROR)
    }

    @Test
    fun testEmptyPartInQualified() {
        validateName("a..b", EMPTY_PARTS_ERROR)
    }

    @Test
    fun testFileWithKt() {
        validateName("test.kt", null)
    }

    @Test
    fun testFileWithUnixPathKt() {
        validateName("a/b/test.kt", null)
    }

    @Test
    fun testFileWithWinPathKt() {
        validateName("a\\b\\test.kt", null)
    }

    @Test
    fun testSimpleFile() {
        validateName("some", null)
    }

    @Test
    fun testSimpleFileWithPath() {
        validateName("a/bb\\some", null)
    }

    @Test
    fun testUnderscore() {
        validateName("_", UNDERSCORE_ERROR)
        validateName("__", UNDERSCORE_ERROR)
        validateName("___", UNDERSCORE_ERROR)
    }

    @Test
    fun testUnderscoreInQualified() {
        validateName("a._.b", UNDERSCORE_ERROR)
        validateName("a.__.b", UNDERSCORE_ERROR)
        validateName("a.___.b", UNDERSCORE_ERROR)
    }

    @Test
    fun testValidNamesWithUnderscores() {
        validateName("_a", null)
        validateName("a_", null)
        validateName("a_b", null)
        validateName("a._b.c", null)
    }

    private fun validateName(name: String, errorMessage: String?) {
        val actualError = NewKotlinFileNameValidator.getErrorText(name)
        assertEquals(errorMessage, actualError, "Invalid error message")
    }
}