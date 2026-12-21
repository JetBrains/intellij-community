// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.debugger.test

import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils.findLinesWithPrefixesRemoved
import org.jetbrains.kotlin.idea.debugger.test.preference.DebuggerPreferenceKeys
import org.jetbrains.kotlin.idea.debugger.test.preference.DebuggerPreferences

/** The base of the generated tests that print the stack trace at the first stop. */
abstract class AbstractContinuationStackTraceTest(options: KotlinDebuggerTestOptions = KotlinDebuggerTestOptions()) {
    protected val kotlinDebugger: KotlinDebuggerTestFixture by kotlinDebuggerTestFixture(options)

    /** Runs the test of [testDataFilePath]. The generated `@Test` methods call it. */
    protected fun runTest(testDataFilePath: String) {
        kotlinDebugger.runTest(javaClass, testDataFilePath, ::doMultiFileTest)
    }

    private fun doMultiFileTest(files: TestFiles, preferences: DebuggerPreferences) {
        val expressions = findLinesWithPrefixesRemoved(files.wholeFile.content, "// EXPRESSION: ")
        kotlinDebugger.printStackTrace(printSpilledVariableValues = preferences[DebuggerPreferenceKeys.PRINT_FRAME], expressions)
    }
}
