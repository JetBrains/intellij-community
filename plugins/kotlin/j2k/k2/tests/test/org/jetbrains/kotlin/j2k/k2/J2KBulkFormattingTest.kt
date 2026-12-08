// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.j2k.k2

import com.intellij.testFramework.LoggedErrorProcessor
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.j2k.ConverterSettings
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The formatter rewrites the whole document when it has more than 3000 whitespace changes.
 * The trailing comma post-format processor then edits the PSI.
 */
@TestApplication
class J2KBulkFormattingTest : AbstractK2JavaToKotlinConverterSingleFileTest() {
    @Test
    fun testTrailingCommaAfterBulkWhitespaceChanges() {
        val methods = (0 until 1500).joinToString("\n") { "static int m$it(int l) { return l; }" }
        val java = "public class C {\nstatic int[] A = new int[] {\n1,\n2,\n};\n$methods\n}"
        val loggedErrors = mutableListOf<String>()
        val processor = object : LoggedErrorProcessor() {
            override fun processError(category: String, message: String, details: Array<String>, t: Throwable?): Set<Action> {
                loggedErrors += message
                return Action.NONE
            }
        }
        lateinit var kotlin: String
        LoggedErrorProcessor.executeWith<RuntimeException>(processor) {
            kotlin = converter.fileToKotlin(java, ConverterSettings.defaultSettings)
        }
        assertEquals(emptyList<String>(), loggedErrors)
        assertTrue(kotlin.contains("var A: IntArray = intArrayOf(\n        1,\n        2,\n    )\n"), kotlin)
    }
}
