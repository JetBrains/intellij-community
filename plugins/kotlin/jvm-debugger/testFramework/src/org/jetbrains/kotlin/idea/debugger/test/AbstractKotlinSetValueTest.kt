// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.debugger.test

import com.intellij.debugger.engine.SuspendContextImpl
import com.intellij.debugger.engine.events.SuspendContextCommandImpl
import com.intellij.diagnostic.ThreadDumper
import com.intellij.execution.process.ProcessOutputTypes
import com.intellij.xdebugger.XDebuggerTestUtil
import com.intellij.xdebugger.XDebuggerUtil
import com.intellij.xdebugger.XTestValueNode
import com.intellij.xdebugger.evaluation.EvaluationMode
import com.intellij.xdebugger.frame.XNamedValue
import com.intellij.xdebugger.frame.XStackFrame
import com.intellij.xdebugger.frame.XValueModifier
import com.intellij.xdebugger.frame.XValuePlace
import org.jetbrains.kotlin.idea.KotlinLanguage
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils.findLinesWithPrefixesRemoved
import org.jetbrains.kotlin.idea.debugger.test.preference.DebuggerPreferences
import org.jetbrains.kotlin.idea.debugger.test.util.FramePrinter
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Prints `TIMEOUT` and a thread dump if Set Value hangs. */
abstract class AbstractKotlinSetValueTest(options: KotlinDebuggerTestOptions = KotlinDebuggerTestOptions()) {
    protected val kotlinDebugger: KotlinDebuggerTestFixture by kotlinDebuggerTestFixture(options)

    /** Runs the test of [testDataFilePath]. The generated `@Test` methods call it. */
    protected fun runTest(testDataFilePath: String) {
        kotlinDebugger.runTest(javaClass, testDataFilePath, ::doMultiFileTest)
    }

    @Suppress("UNUSED_PARAMETER")
    private fun doMultiFileTest(files: TestFiles, preferences: DebuggerPreferences) {
        val assignments = findLinesWithPrefixesRemoved(files.wholeFile.content, "// SET_VALUE: ").map { line ->
            val (name, expression) = line.split("=", limit = 2).map { it.trim() }
            name to expression
        }
        check(assignments.isNotEmpty()) { "No `// SET_VALUE: <name> = <expression>` directives found in ${files.wholeFile.name}" }

        for (i in 0..kotlinDebugger.countBreakpointsNumber(files.wholeFile)) {
            kotlinDebugger.doOnBreakpoint {
                val suspendContext = this
                kotlinDebugger.processStackFramesOnPooledThread {
                    val completed = try {
                        val completed = assignments.all { (name, expression) -> setValue(first(), name, expression) }
                        if (completed) {
                            val frame = createTopFrame(suspendContext)
                            kotlinDebugger.print(FramePrinter(suspendContext).printTopVariables(frame), ProcessOutputTypes.SYSTEM)
                        }
                        completed
                    } catch (e: Throwable) {
                        kotlinDebugger.resume(suspendContext)
                        throw e
                    }
                    if (completed) {
                        kotlinDebugger.resume(suspendContext)
                    } else {
                        // The debugger manager thread is blocked, so a resume command never runs.
                        suspendContext.debugProcess.processHandler.destroyProcess()
                    }
                }
            }
        }
    }

    private fun setValue(frame: XStackFrame, name: String, expression: String): Boolean {
        val variable = XDebuggerTestUtil.collectChildren(frame).filterIsInstance<XNamedValue>().firstOrNull { it.name == name }
        if (variable == null) {
            kotlinDebugger.println("no variable $name", ProcessOutputTypes.SYSTEM)
            return true
        }

        XTestValueNode().also {
            variable.computePresentation(it, XValuePlace.TREE)
            it.waitFor(XDebuggerTestUtil.TIMEOUT_MS.toLong())
        }

        val modifier = variable.modifier
        if (modifier == null) {
            kotlinDebugger.println("no modifier for $name", ProcessOutputTypes.SYSTEM)
            return true
        }

        val latch = CountDownLatch(1)
        var result: String? = null
        val callback = object : XValueModifier.XModificationCallback {
            override fun valueModified() {
                result = "ok"
                latch.countDown()
            }

            override fun errorOccurred(errorMessage: String) {
                result = "error: $errorMessage"
                latch.countDown()
            }
        }

        val xExpression = XDebuggerUtil.getInstance().createExpression(expression, KotlinLanguage.INSTANCE, null, EvaluationMode.EXPRESSION)
        modifier.setValue(xExpression, callback)

        if (!latch.await(SET_VALUE_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
            kotlinDebugger.println("SET_VALUE $name = $expression: TIMEOUT", ProcessOutputTypes.SYSTEM)
            System.err.println("Set Value of `$name` to `$expression` timed out. Thread dump:")
            System.err.println(ThreadDumper.dumpThreadsToString())
            return false
        }
        kotlinDebugger.println("SET_VALUE $name = $expression: $result", ProcessOutputTypes.SYSTEM)
        return true
    }

    private fun createTopFrame(suspendContext: SuspendContextImpl): XStackFrame {
        val future = CompletableFuture<XStackFrame>()
        suspendContext.managerThread.schedule(object : SuspendContextCommandImpl(suspendContext) {
            override fun contextAction(suspendContext: SuspendContextImpl) {
                val frameProxy = suspendContext.frameProxy ?: error("Frame proxy is absent")
                val debugProcess = suspendContext.debugProcess
                val descriptor = debugProcess.xdebugProcess!!.nodeManager.getStackFrameDescriptor(null, frameProxy)
                future.complete(debugProcess.positionManager.createStackFrames(descriptor)!!.first())
            }

            override fun commandCancelled() {
                future.cancel(false)
            }
        })
        return future.get(XDebuggerTestUtil.TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)
    }
}

private const val SET_VALUE_TIMEOUT_SECONDS = 15L
