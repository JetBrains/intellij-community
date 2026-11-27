// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.debugger.test

import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.progress.ProgressManager
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.util.concurrency.AppExecutorUtil
import org.jetbrains.kotlin.idea.debugger.evaluate.compilation.CodeFragmentCompilationStats
import org.jetbrains.kotlin.idea.test.KotlinLightPlatformCodeInsightFixtureTestCase
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

// KTIJ-15594, KTIJ-19974: a write action during the analysis of a code fragment (a breakpoint condition) restarts the
// analysis instead of failing the evaluation with ProcessCanceledException
class CodeFragmentCompilationStatsTest : KotlinLightPlatformCodeInsightFixtureTestCase() {

    fun testAnalysisInterruptedByWriteActionIsRestarted() {
        val stats = CodeFragmentCompilationStats()
        val firstAttemptStarted = CountDownLatch(1)

        val future = AppExecutorUtil.getAppExecutorService().submit(analysisCancellingFirstAttempt(stats, firstAttemptStarted))

        assertTrue("The analysis did not start", firstAttemptStarted.await(TIMEOUT_MS, TimeUnit.MILLISECONDS))
        runEmptyWriteAction()

        val result = PlatformTestUtil.waitForFuture(future, TIMEOUT_MS)
        assertEquals("analysed on attempt 2", result.getOrThrow())
        assertEquals(1, stats.interruptions)
        assertTrue(stats.analysisTimeMs >= 0)
    }

    // No lambdas in the test method: JUnit 3 takes their synthetic methods "test...\$lambda\$N" for tests.
    private fun runEmptyWriteAction() {
        WriteAction.run<Throwable> { }
    }

    private fun analysisCancellingFirstAttempt(
        stats: CodeFragmentCompilationStats,
        firstAttemptStarted: CountDownLatch,
    ): Callable<Result<String>> = Callable {
        val attempts = AtomicInteger()
        stats.startAndMeasureAnalysisUnderReadAction {
            val attempt = attempts.incrementAndGet()
            if (attempt == 1) {
                firstAttemptStarted.countDown()
                val deadline = System.currentTimeMillis() + TIMEOUT_MS
                while (System.currentTimeMillis() < deadline) {
                    ProgressManager.checkCanceled()
                    Thread.sleep(1)
                }
                "first attempt was not cancelled by the write action"
            } else {
                "analysed on attempt $attempt"
            }
        }
    }

    private companion object {
        const val TIMEOUT_MS = 30_000L
    }
}
