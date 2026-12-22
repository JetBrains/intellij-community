// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.debugger.test.cases

import com.intellij.debugger.engine.SuspendContextImpl
import com.intellij.execution.process.ProcessOutputTypes
import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.xdebugger.XDebuggerTestUtil
import org.jetbrains.kotlin.idea.base.test.TestRoot
import org.jetbrains.kotlin.idea.debugger.core.stackFrame.KotlinStackFrame
import org.jetbrains.kotlin.idea.debugger.test.TestFiles
import org.jetbrains.kotlin.idea.debugger.test.preference.DebuggerPreferences
import org.jetbrains.kotlin.test.TestMetadata
import org.junit.jupiter.api.Test

/** Checks the method names of the Kotlin frames between the breakpoint in `stop` and `main`. */
@TestApplication
@TestRoot("jvm-debugger/test/k2")
@TestDataPath($$"$CONTENT_ROOT")
@TestMetadata("../testData/frameMethodNames")
class K2FrameMethodNamesTest : AbstractK2IdeK2CodeContinuationStackTraceTest() {
    @Test
    @TestMetadata("inlineClassMangling.kt")
    fun testInlineClassMangling() {
        kotlinDebugger.runTest(javaClass, "../testData/frameMethodNames/inlineClassMangling.kt", ::doMultiFileTest)
    }

    @Suppress("UNUSED_PARAMETER")
    private fun doMultiFileTest(files: TestFiles, preferences: DebuggerPreferences) {
        kotlinDebugger.debugger.doWhenXSessionPausedThenResume {
            val suspendContext = kotlinDebugger.debuggerSession.xDebugSession!!.suspendContext as SuspendContextImpl
            val names = XDebuggerTestUtil.collectFrames(suspendContext.activeExecutionStack!!)
                .filterIsInstance<KotlinStackFrame>()
                .map { XDebuggerTestUtil.getFramePresentation(it).substringBefore(',') }
                .filterNot { it.startsWith("stop:") || it.startsWith("main:") }
            kotlinDebugger.println(names.joinToString(" <- "), ProcessOutputTypes.SYSTEM)
        }
    }
}
