// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.inspections

import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.opentest4j.TestAbortedException
import java.nio.file.Path
import kotlin.io.path.readText
import kotlin.io.path.writeText

class InspectionWarningTestDataTest {
    @TempDir
    lateinit var directory: Path

    @Test
    fun removesTheCaretAndNormalizesLineSeparators() {
        val file = directory.resolve("test.kt")
        file.writeText("// A comment\r\nfun test() = <caret>Unit\r\n")
        val data = InspectionWarningTestData(file)
        assertEquals("// A comment\nfun test() = Unit\n", data.text)
        assertEquals(data.text.indexOf("Unit"), data.caretOffset)
    }

    @Test
    fun rejectsIndentedLanguageVersion() {
        val file = testFile("    // LANGUAGE_VERSION: 1.8")
        assertEquals("1.8", InTextDirectivesUtils.findStringWithPrefixes(file.readText(), "LANGUAGE_VERSION:"))
        assertUnsupportedDirective(file, "LANGUAGE_VERSION")
    }

    @Test
    fun rejectsSpaceSeparatedStdlibVersion() {
        val file = testFile("// WITH_STDLIB 1.7.0")
        assertEquals("1.7.0", InTextDirectivesUtils.findStringWithPrefixes(file.readText(), "WITH_STDLIB"))
        assertUnsupportedDirective(file, "WITH_STDLIB")
    }

    @Test
    fun rejectsColonSeparatedStdlibVersion() {
        val file = testFile("    // WITH_STDLIB: 1.7.0")
        assertEquals("1.7.0", InspectionWarningTestData(file).stdlibVersion)
        assertUnsupportedDirective(file, "WITH_STDLIB")
    }

    @Test
    fun acceptsTheDefaultStdlib() {
        val file = testFile("    // WITH_STDLIB")
        val data = InspectionWarningTestData(file)
        assertNull(data.stdlibVersion)
        skipUnsupportedWarningTestData(file, data)
    }

    @Test
    fun readsHostEditorDirective() {
        val file = testFile("    // HOST_EDITOR")
        val data = InspectionWarningTestData(file)
        assertTrue(data.useHostEditor)
        skipUnsupportedWarningTestData(file, data)
    }

    @Test
    fun acceptsCompilerErrorExpectationsForWarningChecks() {
        val file = testFile("// ERROR: an error\n// K2_ERROR: AN_ERROR\n// AFTER_ERROR: an error\n// K2_AFTER_ERROR: AN_ERROR")
        skipUnsupportedWarningTestData(file, InspectionWarningTestData(file))
    }

    @Test
    fun acceptsSupportedDirectives() {
        val file = testFile("    // PROBLEM: none\n\t// FIX: none\n// HIGHLIGHT: WARNING\n// NO_FIX")
        val data = InspectionWarningTestData(file)
        skipUnsupportedWarningTestData(file, data)
        assertEquals(listOf("PROBLEM", "FIX", "HIGHLIGHT", "NO_FIX"), data.directiveNames.toList())
        assertFalse(data.hasSelection)
        assertFalse(data.useHostEditor)
        assertEquals("none", data.expectedProblem)
        assertEquals("WARNING", data.expectedHighlightType)
    }

    @Test
    fun rejectsSelectionInFixture() {
        val file = testFile("val selected = <selection>Unit</selection>")
        val data = InspectionWarningTestData(file)
        assertTrue(data.hasSelection)
        assertThrows(TestAbortedException::class.java) {
            skipUnsupportedWarningTestData(file, data)
        }
    }

    @Test
    fun rejectsScriptInFixture() {
        val file = testFile("// PROBLEM: none", "test.kts")
        val data = InspectionWarningTestData(file)
        assertEquals("none", data.expectedProblem)
        assertThrows(TestAbortedException::class.java) {
            skipUnsupportedWarningTestData(file, data)
        }
    }

    @Test
    fun skipsUnsupportedDirectiveBeforeParsingExpectations() {
        val file = testFile("// LANGUAGE_VERSION: 1.8\n// PROBLEM: first\n// PROBLEM: second")
        assertUnsupportedDirective(file, "LANGUAGE_VERSION")
    }

    private fun assertUnsupportedDirective(file: Path, directive: String) {
        val data = InspectionWarningTestData(file)
        assertTrue(directive in data.directiveNames)
        val exception = assertThrows(TestAbortedException::class.java) {
            skipUnsupportedWarningTestData(file, data)
        }
        assertTrue(exception.message.orEmpty().contains("does not support $directive in"))
    }

    private fun testFile(directives: String, name: String = "test.kt"): Path = directory.resolve(name).apply {
        writeText("$directives\nfun test() = <caret>Unit\n")
    }
}
