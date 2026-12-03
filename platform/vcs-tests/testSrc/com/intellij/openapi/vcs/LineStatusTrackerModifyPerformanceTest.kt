// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.openapi.vcs

import com.intellij.testFramework.PerformanceUnitTest
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.junit5.StressTestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.tools.ide.metrics.benchmark.Benchmark
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInfo

@PerformanceUnitTest
@StressTestApplication
class LineStatusTrackerModifyPerformanceTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }

  private val fixture by lineStatusTrackerFixture(projectFixture)

  private lateinit var benchmarkName: String

  @BeforeEach
  fun setUp(testInfo: TestInfo) {
    benchmarkName = PlatformTestUtil.getTestName(testInfo.testMethod.get().name, true)
  }

  @Test
  fun testInitialUnfreeze(): Unit = fixture.runTest {
    val sb1 = StringBuilder()
    val sb2 = StringBuilder()
    for (i in 1..100000) {
      val text = "Line $i\n"
      if (i % 4 == 0) sb2.append("Modified ")
      sb1.append(text)
      sb2.append(text)
    }
    val text1 = sb1.toString()
    val text2 = sb2.toString()

    Benchmark.newBenchmark(benchmarkName) {
      test(text1) {
        tracker.doFrozen(Runnable {
          simpleTracker.setBaseRevision(text2)
        })
      }
    }.start()
  }

  @Test
  fun testDirtyUnfreeze(): Unit = fixture.runTest {
    val sb1 = StringBuilder()
    val sb2 = StringBuilder()
    val sb3 = StringBuilder()
    for (i in 1..100000) {
      val text = "Line $i\n"
      if (i % 4 == 0) sb2.append("Modified ")
      if (i % 5 == 0) sb3.append("Modified ")
      sb1.append(text)
      sb2.append(text)
      sb3.append(text)
    }
    val text1 = sb1.toString()
    val text2 = sb2.toString()
    val text3 = sb3.toString()

    Benchmark.newBenchmark(benchmarkName) {
      test(text1, text2) {
        tracker.doFrozen(Runnable {
          simpleTracker.setBaseRevision(text3)
        })
      }
    }.start()
  }
}
