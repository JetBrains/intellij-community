// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.fir.editor

import org.jetbrains.kotlin.idea.codeinsights.impl.base.createTemplateSequenceTokenString
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class TemplateTokenSequenceTest {
    fun doTest(input: String, expected: String) {
        val output = createTemplateSequenceTokenString(input, 0)
        assertEquals(expected, output, "Unexpected template sequence output for $input: ")
    }

    @Test
    fun `test multiple template tokens`() {
        doTest(
            $$"literal ${a.length} literal ${b.length}",
            $$"LITERAL_CHUNK(literal )ENTRY_CHUNK(${a.length})LITERAL_CHUNK( literal )ENTRY_CHUNK(${b.length})"
        )
    }

    @Test
    fun `test broken entry`() {
        doTest(
            $$"literal ${a.lengt \n literal",
            $$"LITERAL_CHUNK(literal )LITERAL_CHUNK(${a.lengt )NEW_LINE()LITERAL_CHUNK( literal)"
        )
    }

    @Test
    fun `test multiple short entries`() {
        doTest(
            $$"literal $a literal $a",
            $$"LITERAL_CHUNK(literal )ENTRY_CHUNK($a)LITERAL_CHUNK( literal )ENTRY_CHUNK($a)"
        )
    }

    @Test
    fun `test leading new lines`() {
        doTest("\n\nliteral", "NEW_LINE()NEW_LINE()LITERAL_CHUNK(literal)")
    }

    //last empty line is skipped
    @Test
    fun `test trailing new lines`() {
        doTest("literal\n\n", "LITERAL_CHUNK(literal)NEW_LINE()NEW_LINE()")

    }

    @Test
    fun `test multi new lines`() {
        doTest("literal\n\nliteral", "LITERAL_CHUNK(literal)NEW_LINE()NEW_LINE()LITERAL_CHUNK(literal)")

    }
}
