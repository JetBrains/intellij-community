// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.debugger.test

import com.intellij.debugger.engine.SuspendContextImpl
import com.intellij.execution.process.ProcessOutputTypes
import org.jetbrains.kotlin.idea.debugger.test.preference.DebuggerPreferences
import org.jetbrains.kotlin.idea.debugger.test.util.FramePrinter

/** The base of the generated tests that print the variables of the top frame at each stop. */
abstract class AbstractKotlinVariablePrintingTest(options: KotlinDebuggerTestOptions = KotlinDebuggerTestOptions()) {
    protected val kotlinDebugger: KotlinDebuggerTestFixture by kotlinDebuggerTestFixture(options)

    /** Runs the test of [testDataFilePath]. The generated `@Test` methods call it. */
    protected fun runTest(testDataFilePath: String) {
        kotlinDebugger.runTest(javaClass, testDataFilePath, ::doMultiFileTest)
    }

    @Suppress("UNUSED_PARAMETER")
    private fun doMultiFileTest(files: TestFiles, preferences: DebuggerPreferences) {
        for (i in 0..kotlinDebugger.countBreakpointsNumber(files.wholeFile)) {
            kotlinDebugger.doOnBreakpoint {
                printFrame()
            }
        }
    }

    private fun SuspendContextImpl.printFrame() =
        kotlinDebugger.processStackFramesOnPooledThread {
            val out = FramePrinter(this@printFrame).printTopVariables(first())
            kotlinDebugger.print(out, ProcessOutputTypes.SYSTEM)
            kotlinDebugger.resume(this@printFrame)
        }
}
