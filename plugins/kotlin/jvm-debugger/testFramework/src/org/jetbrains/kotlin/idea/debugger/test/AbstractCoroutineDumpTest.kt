// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.debugger.test

import com.intellij.debugger.engine.SuspendContextImpl
import com.intellij.execution.process.ProcessOutputTypes
import org.jetbrains.kotlin.idea.debugger.coroutine.data.CoroutineInfoData
import org.jetbrains.kotlin.idea.debugger.coroutine.proxy.CoroutineDebugProbesProxy
import org.jetbrains.kotlin.idea.debugger.test.preference.DebuggerPreferences

/** The base of the generated tests that print the coroutine dump at each stop. */
abstract class AbstractCoroutineDumpTest(options: KotlinDebuggerTestOptions = KotlinDebuggerTestOptions()) {
    protected val kotlinDebugger: KotlinDebuggerTestFixture by kotlinDebuggerTestFixture(options)

    /** Runs the test of [testDataFilePath]. The generated `@Test` methods call it. */
    protected fun runTest(testDataFilePath: String) {
        kotlinDebugger.runTest(javaClass, testDataFilePath, ::doMultiFileTest)
    }

    @Suppress("UNUSED_PARAMETER")
    private fun doMultiFileTest(files: TestFiles, preferences: DebuggerPreferences) {
        for (i in 0..kotlinDebugger.countBreakpointsNumber(files.wholeFile)) {
            kotlinDebugger.doOnBreakpoint {
                try {
                    printCoroutinesDump()
                } finally {
                    kotlinDebugger.resume(this)
                }
            }
        }
    }

    private fun SuspendContextImpl.printCoroutinesDump() {
        val infoCache = CoroutineDebugProbesProxy(this).dumpCoroutines()
        if (!infoCache.isOk()) {
            throw AssertionError("Dump failed")
        }
        val states = infoCache.cache
        kotlinDebugger.print(stringDump(states), ProcessOutputTypes.SYSTEM)
    }

    private fun stringDump(infoData: List<CoroutineInfoData>) = buildString {
        infoData.forEach {
            appendLine("\"${it.name}#${it.id}\", state: ${it.state}")
        }
    }
}
