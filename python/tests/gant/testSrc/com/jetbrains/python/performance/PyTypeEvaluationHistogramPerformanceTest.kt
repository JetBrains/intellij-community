// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.performance

import com.intellij.idea.TestFor
import com.intellij.testFramework.PerformanceUnitTest
import com.jetbrains.python.allure.Components
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.PyCodeInsightTestCase
import com.jetbrains.python.psi.types.PyTypeEvaluationAggregatesCollector
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension
import java.util.concurrent.Callable
import java.util.concurrent.Executors

/**
 * Measures the cost of [PyTypeEvaluationAggregatesCollector.recordPyCharmTypeEngineTime], which wraps each evaluation
 * of the PyCharm type engine. Each thread of a fixed pool records [RECORDS] empty evaluations. One attempt takes the
 * time of the slowest thread. Without contention, the time on four threads is the time on one thread.
 */
@PerformanceUnitTest
@Subsystems.Typing
@Components.TypeInference
@Layers.Performance
@TestFor(classes = [PyTypeEvaluationAggregatesCollector::class], issues = ["PY-92829"])
class PyTypeEvaluationHistogramPerformanceTest : PyCodeInsightTestCase() {

  @JvmField
  @RegisterExtension
  val perf = PyPerfProbeExtension { myFixture }

  @Test
  fun `histogram on one thread benchmark`() {
    measureRecords(threads = 1)
  }

  @Test
  fun `histogram on four threads benchmark`() {
    measureRecords(threads = 4)
  }

  private fun measureRecords(threads: Int) {
    // The probe counts the AST loads of the open file.
    myFixture.configureByText("a.py", "")
    val pool = Executors.newFixedThreadPool(threads)
    try {
      val tasks = List(threads) {
        Callable { repeat(RECORDS) { PyTypeEvaluationAggregatesCollector.recordPyCharmTypeEngineTime { null } } }
      }
      perf.probe.report(perf.probe.measure("histogram/threads=$threads", setup = {}) {
        pool.invokeAll(tasks).forEach { it.get() }
      })
    }
    finally {
      pool.shutdownNow()
    }
  }
}

private const val RECORDS = 1_000_000
