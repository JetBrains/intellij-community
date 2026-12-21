// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.

package org.jetbrains.kotlin.idea.debugger.test

import com.intellij.debugger.engine.JavaExecutionStack
import com.intellij.debugger.engine.JavaStackFrame
import com.intellij.debugger.engine.SuspendContextImpl
import com.intellij.debugger.engine.events.SuspendContextCommandImpl
import com.intellij.debugger.impl.DebuggerContextImpl
import com.intellij.execution.process.ProcessOutputTypes
import com.intellij.openapi.application.runReadAction
import com.intellij.xdebugger.XTestEvaluationCallback
import com.intellij.xdebugger.XTestValueNode
import com.intellij.xdebugger.frame.XNamedValue
import com.intellij.xdebugger.frame.XStackFrame
import com.intellij.xdebugger.frame.XValuePlace
import com.intellij.xdebugger.impl.breakpoints.XExpressionImpl
import com.intellij.xdebugger.impl.frame.HiddenFramesStackFrame
import com.intellij.xdebugger.impl.frame.XStackFrameWithSeparatorAbove
import com.intellij.xdebugger.impl.ui.XDebuggerUIConstants
import org.jetbrains.kotlin.idea.KotlinLanguage
import org.jetbrains.kotlin.idea.debugger.core.CodeFragmentContextTuner
import org.jetbrains.kotlin.idea.debugger.coroutine.data.CoroutineStackFrame
import org.jetbrains.kotlin.idea.debugger.evaluate.DebugContextProvider
import org.jetbrains.kotlin.idea.debugger.test.util.FramePrinter
import org.jetbrains.kotlin.idea.debugger.test.util.XDebuggerTestUtil
import org.jetbrains.kotlin.idea.debugger.test.util.iterator
import java.io.PrintWriter
import java.io.StringWriter
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

@Deprecated("Use kotlinDebuggerTestFixture in a JUnit 5 test")
@Suppress("DEPRECATION")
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

    /**
     * Evaluates [expressions] in [stackFrame] and prints the results.
     */
    private fun outExpressionValues(stackFrame: JavaStackFrame, suspendContext: SuspendContextImpl, expressions: List<String>) {
        if (expressions.isEmpty()) return
        supplyTestDebugContext(stackFrame, suspendContext)
        for (expression in expressions) {
            val callback = XTestEvaluationCallback()
            val evaluator = stackFrame.evaluator ?: error("The frame has no evaluator")
            evaluator.evaluate(XExpressionImpl(expression, KotlinLanguage.INSTANCE, null), callback, stackFrame.sourcePosition)
            val evaluationResult = callback.waitFor(XDebuggerTestUtil.TIMEOUT_MS.toLong())
            val value = evaluationResult.first
            val result = if (value != null) {
                val node = XTestValueNode()
                value.computePresentation(node, XValuePlace.TREE)
                // The first presentation can come before the value is ready
                do {
                    node.waitFor(XDebuggerTestUtil.TIMEOUT_MS.toLong())
                } while (node.myValue == XDebuggerUIConstants.getCollectingDataMessage())
                node.myValue
            } else {
                evaluationResult.second
            }
            out(INDENT_VARIABLES, "$expression = $result")
        }
    }

    /**
     * Gives the debugger context of [stackFrame] to the Kotlin evaluator.
     * In a test, the evaluator gets the debugger context from the context element, see [DebugContextProvider].
     */
    private fun supplyTestDebugContext(stackFrame: JavaStackFrame, suspendContext: SuspendContextImpl) {
        val frameProxy = stackFrame.stackFrameProxy
        val done = CompletableFuture<Unit>()
        suspendContext.managerThread.schedule(object : SuspendContextCommandImpl(suspendContext) {
            override fun contextAction(suspendContext: SuspendContextImpl) {
                val debuggerContext =
                    DebuggerContextImpl.createDebuggerContext(debuggerSession, suspendContext, frameProxy.threadProxy(), frameProxy)
                debuggerContext.initCaches()
                runReadAction {
                    val contextElement = debuggerContext.getContextElement() ?: error("The frame has no context element")
                    DebugContextProvider.supplyTestDebugContext(contextElement, debuggerContext)
                    CodeFragmentContextTuner.getInstance().tuneContextElement(contextElement)
                        ?.let { DebugContextProvider.supplyTestDebugContext(it, debuggerContext) }
                }
                done.complete(Unit)
            }

            override fun commandCancelled() {
                done.completeExceptionally(IllegalStateException("The command was cancelled"))
            }
        })
        done.get(XDebuggerTestUtil.TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)
    }

    /**
     * Prints the frames of [executionStack].
     * The [expressions] are evaluated in the first coroutine frame that the debugger restores from a continuation.
     */
    private fun printStackTrace(
        executionStack: JavaExecutionStack,
        suspendContext: SuspendContextImpl,
        framePrinter: FramePrinter?,
        expressions: List<String>
    ) {
        out("Thread stack trace:")
        val frames = XDebuggerTestUtil.collectFrames(executionStack)
        val evaluationFrame = frames.firstOrNull { it.javaClass == CoroutineStackFrame::class.java } as? JavaStackFrame
        for (frame in frames) {
            printStackFrame(frame, framePrinter)
            if (frame === evaluationFrame) {
                outExpressionValues(evaluationFrame, suspendContext, expressions)
            }
        }
    }

    fun printStackTrace(printSpilledVariableValues: Boolean = false, expressions: List<String> = emptyList()) {
        doWhenXSessionPausedThenResume {
            printContext(debugProcess.debuggerContext)
            val suspendContext = debuggerSession.xDebugSession?.suspendContext as? SuspendContextImpl
            val executionStack = suspendContext?.activeExecutionStack
            if (executionStack != null) {
                try {
                    val framePrinter = if (printSpilledVariableValues) FramePrinter(suspendContext) else null
                    printStackTrace(executionStack, suspendContext, framePrinter, expressions)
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
