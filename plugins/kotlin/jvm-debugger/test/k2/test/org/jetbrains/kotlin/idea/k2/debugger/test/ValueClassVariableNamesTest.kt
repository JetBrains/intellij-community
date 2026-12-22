// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.debugger.test

import org.jetbrains.kotlin.idea.debugger.base.util.decodeValueClassVariableName
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class ValueClassVariableNamesTest {
    @Test
    fun `parameter`() {
        val name = decodeValueClassVariableName("\$v\$c\$pkg\$_IC\$\$x")!!
        assertEquals("pkg.IC", name.classFqName)
        assertEquals("x", name.parameterName)
        assertEquals("x", name.variableName)
        assertNull(name.thisLabel)
    }

    @Test
    fun `captured value`() {
        val name = decodeValueClassVariableName("\$\$v\$c\$pkg\$_IC\$\$x")!!
        assertEquals("x", name.parameterName)
        assertEquals("\$x", name.variableName)
        assertNull(name.thisLabel)
    }

    @Test
    fun `captured dispatch receiver`() {
        val name = decodeValueClassVariableName("\$\$v\$c\$pkg\$_Outer\$_IC\$\$this")!!
        assertEquals("IC", name.thisLabel)
    }

    @Test
    fun `captured extension receiver`() {
        val name = decodeValueClassVariableName("\$\$v\$c\$pkg\$_IC\$\$\$this\$test")!!
        assertEquals("test", name.thisLabel)
    }

    @Test
    fun `receiver without label`() {
        val name = decodeValueClassVariableName("\$\$v\$c\$pkg\$_IC\$\$\$this\$")!!
        assertEquals("", name.thisLabel)
    }

    @Test
    fun `other name`() {
        assertNull(decodeValueClassVariableName("\$x"))
        assertNull(decodeValueClassVariableName("x"))
    }
}
