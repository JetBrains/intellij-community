// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.slicer

import com.intellij.testFramework.runInEdtAndWait
import org.jetbrains.kotlin.idea.k2.codeinsight.slicer.KotlinSliceProvider
import org.jetbrains.kotlin.idea.slicer.KotlinSlicerTester
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.test.util.invalidateCaches
import org.junit.jupiter.api.AfterEach

/**
 * Runs the nullness grouping tests of [KotlinSlicerTester] with the nullness analyzer of [KotlinSliceProvider].
 */
abstract class AbstractFirSlicerNullnessGroupingTest {
    private val fixture by kotlinLightCodeInsightFixture(projectFixture)

    /**
     * Runs the test of [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest(
            { KotlinSlicerTester(fixture).doNullnessGroupingTest(it) { sliceProvider -> (sliceProvider as KotlinSliceProvider).nullnessAnalyzer } },
            javaClass,
            testDataFilePath,
        )
    }

    @AfterEach
    fun invalidateProjectCaches() {
        runInEdtAndWait { fixture.project.invalidateCaches() }
    }

    companion object {
        private val projectFixture = kotlinProjectFixture()
    }
}
