// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.debugger.test.performance

import com.intellij.debugger.engine.SuspendContextImpl
import com.intellij.openapi.application.ex.ApplicationManagerEx
import com.intellij.tools.ide.metrics.benchmark.Benchmark
import com.intellij.tools.ide.metrics.collector.MetricsCollector
import com.intellij.tools.ide.metrics.collector.metrics.PerformanceMetrics
import com.jetbrains.jdi.VirtualMachineImpl
import org.jetbrains.kotlin.config.JvmClosureGenerationScheme
import org.jetbrains.kotlin.idea.debugger.test.AbstractIrKotlinSteppingTest
import org.jetbrains.kotlin.idea.debugger.test.KotlinDebuggerTestOptions
import org.jetbrains.kotlin.idea.debugger.test.KotlinDebuggerTestRun
import org.jetbrains.kotlin.idea.debugger.test.TestFiles
import org.jetbrains.kotlin.idea.debugger.test.preference.DebuggerPreferenceKeys
import org.jetbrains.kotlin.idea.debugger.test.preference.DebuggerPreferences
import org.junit.jupiter.api.BeforeEach
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.roundToInt

/**
 * Counts the JDWP packets and the method invocations of the debugger at each breakpoint.
 * After the steps, a benchmark runs the debuggee to the end and reports the counts.
 */
abstract class AbstractKotlinSteppingPacketsNumberTest(
    options: KotlinDebuggerTestOptions = KotlinDebuggerTestOptions(),
) : AbstractIrKotlinSteppingTest(options.withLambdasGenerationScheme(JvmClosureGenerationScheme.INDY)) {
    private var isFrameTest = false
    private val allPackets = mutableListOf<Int>()
    private val allMethods = mutableListOf<Int>()
    private val packets = AtomicInteger()
    private val methods = AtomicInteger()
    private var first = true

    @BeforeEach
    fun setUpPacketsMeasure() {
        kotlinDebugger.debugger.setUpPacketsMeasureTest()
    }

    override fun runSteppingTest(path: String) {
        ApplicationManagerEx.runInStressTest<Exception>(true) { super.runSteppingTest(path) }
    }

    override fun createTestRun(): KotlinDebuggerTestRun = KotlinDebuggerTestRun(::doMultiFileTest, afterTestBody = ::runBenchmark)

    override fun doMultiFileTest(files: TestFiles, preferences: DebuggerPreferences) {
        isFrameTest = preferences[DebuggerPreferenceKeys.PRINT_FRAME]
        kotlinDebugger.breakpointActionWrapper = { suspendContext, action ->
            val wrapperAction: SuspendContextImpl.() -> Unit = {
                collectMetrics(this)
                action()
            }
            if (isFrameTest) {
                kotlinDebugger.printFrame(suspendContext, wrapperAction)
            } else {
                suspendContext.wrapperAction()
            }
        }
        super.doMultiFileTest(files, preferences)
    }

    private fun runBenchmark() {
        val meterCollector: MetricsCollector = object : MetricsCollector {
            override fun collect(logsDirPath: Path): List<PerformanceMetrics.Metric> {
                return listOf(
                    PerformanceMetrics.newCounter("packets.avg", allPackets.average().roundToInt()),
                    PerformanceMetrics.newCounter("packets.max", allPackets.max()),
                    PerformanceMetrics.newCounter("methods.avg", allMethods.average().roundToInt()),
                    PerformanceMetrics.newCounter("methods.max", allMethods.max()),
                )
            }
        }
        Benchmark.newBenchmark("benchmark") {
            kotlinDebugger.debugger.runProcessAndAwaitCompleted()
        }.warmupIterations(0).attempts(1).withMetricsCollector(meterCollector).runAsStressTest().start()
    }
    private fun collectMetrics(context: SuspendContextImpl) {
        val totalPacketsNumber = (context.virtualMachineProxy.virtualMachine as VirtualMachineImpl).waitPacketsNumber
        val totalMethodsNumber = context.debugProcess.methodInvocationsCount
        val previousPacketsNumber = packets.getAndSet(totalPacketsNumber)
        val previousMethodsNumber = methods.getAndSet(totalMethodsNumber)
        if (first) {
            first = false
            return
        }

        allPackets += totalPacketsNumber - previousPacketsNumber
        allMethods += totalMethodsNumber - previousMethodsNumber
    }
}
