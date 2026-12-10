// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.debugger.test

import com.intellij.debugger.engine.SuspendContextImpl
import com.intellij.debugger.jdi.StackFrameProxyImpl
import com.intellij.execution.process.ProcessOutputTypes
import org.jetbrains.kotlin.idea.debugger.coroutine.data.CoroutineStackFrameItem
import org.jetbrains.kotlin.idea.debugger.coroutine.util.CoroutineFrameBuilder
import org.jetbrains.kotlin.idea.debugger.test.preference.DebuggerPreferences
import java.io.PrintWriter
import java.io.StringWriter

abstract class AbstractSuspendStackTraceTest(options: KotlinDebuggerTestOptions = KotlinDebuggerTestOptions()) {
    private companion object {
        const val MARGIN = "    "
    }

    private val kotlinDebugger by kotlinDebuggerTestFixture(options)

    /**
     * Runs the test of [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        kotlinDebugger.runTest(javaClass, testDataFilePath, ::doMultiFileTest)
    }

    private fun doMultiFileTest(files: TestFiles, preferences: DebuggerPreferences) {
        kotlinDebugger.doOnBreakpoint {
            val frameProxy = this.frameProxy
            if (frameProxy != null) {
                try {
                    printAsyncStackTrace(frameProxy)
                } catch (e: Throwable) {
                    val stackTrace = e.stackTraceAsString()
                    System.err.println("Exception occurred on calculating async stack traces: $stackTrace")
                    throw e
                }
            } else {
                kotlinDebugger.println("FrameProxy is 'null', can't calculate async stack trace", ProcessOutputTypes.SYSTEM)
            }

            kotlinDebugger.resume(this)
        }
    }

    private fun SuspendContextImpl.printAsyncStackTrace(frameProxy: StackFrameProxyImpl) {
        val coroutineInfoData = CoroutineFrameBuilder.lookupContinuation(this, frameProxy)?.coroutineStacksInfoData
        if (coroutineInfoData != null && coroutineInfoData.continuationStackFrames.isNotEmpty()) {
            kotlinDebugger.print(renderAsyncStackTrace(coroutineInfoData.continuationStackFrames), ProcessOutputTypes.SYSTEM)
        } else {
            kotlinDebugger.println("No async stack trace available", ProcessOutputTypes.SYSTEM)
        }
    }

    private fun Throwable.stackTraceAsString(): String {
        val writer = StringWriter()
        printStackTrace(PrintWriter(writer))
        return writer.toString()
    }

    private fun renderAsyncStackTrace(trace: List<CoroutineStackFrameItem>) = buildString {
        appendLine("Async stack trace:")
        for (item in trace) {
            append(MARGIN).appendLine(item.toString())
            for (variable in item.spilledVariables) {
                val descriptor = variable.descriptor
                val name = descriptor.calcValueName()
                val value = descriptor.calcValue(kotlinDebugger.evaluationContext)

                append(MARGIN).append(MARGIN).append(name).append(" = ").appendLine(value)
            }
        }
    }
}

