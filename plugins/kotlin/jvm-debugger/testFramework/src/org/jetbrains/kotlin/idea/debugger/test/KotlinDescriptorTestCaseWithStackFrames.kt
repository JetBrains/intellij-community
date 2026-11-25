// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.

package org.jetbrains.kotlin.idea.debugger.test

import com.intellij.debugger.engine.JavaExecutionStack
import com.intellij.debugger.engine.SuspendContextImpl
import com.intellij.execution.process.ProcessOutputTypes
import com.intellij.xdebugger.frame.XNamedValue
import com.intellij.xdebugger.frame.XStackFrame
import com.intellij.xdebugger.impl.frame.HiddenFramesStackFrame
import com.intellij.xdebugger.impl.frame.XStackFrameWithSeparatorAbove
import org.jetbrains.kotlin.idea.debugger.coroutine.data.CoroutineStackFrame
import org.jetbrains.kotlin.idea.debugger.test.util.FramePrinter
import org.jetbrains.kotlin.idea.debugger.test.util.XDebuggerTestUtil
import org.jetbrains.kotlin.idea.debugger.test.util.iterator
import java.io.PrintWriter
import java.io.StringWriter

abstract class KotlinDescriptorTestCaseWithStackFrames : KotlinDescriptorTestCaseWithStepping() {
    private companion object {
        const val INDENT_FRAME = 1
        const val INDENT_VARIABLES = 2
    }

    private fun outVariables(stackFrame: XStackFrame) {
        val variables = stackFrame.iterator().asSequence()
            .filterIsInstance<XNamedValue>()
            .map { it.name }
            .sorted()
            .toList()
        out(INDENT_VARIABLES, "(${variables.joinToString()})")
    }

    protected fun out(text: String) {
        println(text, ProcessOutputTypes.SYSTEM)
    }

    protected fun out(indent: Int, text: String) {
        println("\t".repeat(indent) + text, ProcessOutputTypes.SYSTEM)
    }

    private fun Throwable.stackTraceAsString(): String {
        val writer = StringWriter()
        printStackTrace(PrintWriter(writer))
        return writer.toString()
    }

    /**
     * Prints the values of the spilled variables of a coroutine frame that the debugger restores from a continuation.
     * Other variables can show values of library internals, so the output shows only their names.
     */
    private fun outSpilledVariableValues(stackFrame: XStackFrame, framePrinter: FramePrinter) {
        if (stackFrame.javaClass != CoroutineStackFrame::class.java) return
        framePrinter.printTopVariables(stackFrame).lines().filter { "[continuation]" in it }.forEach {
            out(INDENT_VARIABLES, it.trim())
        }
    }

    private fun printStackFrame(frame: XStackFrame?, framePrinter: FramePrinter?) {
        if (frame == null) return

        if (frame is XStackFrameWithSeparatorAbove && frame.hasSeparatorAbove()) {
            out(0, frame.captionAboveOf)
        }

        if (frame is HiddenFramesStackFrame) {
            out(INDENT_FRAME, "<hidden frames>")
        } else {
            out(INDENT_FRAME, frame.javaClass.simpleName + " FRAME:" + XDebuggerTestUtil.getFramePresentation(frame))
            outVariables(frame)
            if (framePrinter != null) {
                outSpilledVariableValues(frame, framePrinter)
            }
        }
    }

    private fun printStackTrace(executionStack: JavaExecutionStack, framePrinter: FramePrinter?) {
        out("Thread stack trace:")
        for (frame in XDebuggerTestUtil.collectFrames(executionStack)) {
            printStackFrame(frame, framePrinter)
        }
    }

    fun printStackTrace(printSpilledVariableValues: Boolean = false) {
        doWhenXSessionPausedThenResume {
            printContext(debugProcess.debuggerContext)
            val suspendContext = debuggerSession.xDebugSession?.suspendContext as? SuspendContextImpl
            val executionStack = suspendContext?.activeExecutionStack
            if (executionStack != null) {
                try {
                    printStackTrace(executionStack, if (printSpilledVariableValues) FramePrinter(suspendContext) else null)
                } catch (e: Throwable) {
                    val stackTrace = e.stackTraceAsString()
                    System.err.println("Exception occurred on calculating async stack traces: $stackTrace")
                    throw e
                }
            } else {
                println("FrameProxy is 'null', can't calculate async stack trace", ProcessOutputTypes.SYSTEM)
            }
        }
    }
}
