// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.codeInsight

import org.jetbrains.kotlin.idea.base.projectStructure.compositeAnalysis.KotlinMultiplatformAnalysisModeComponent
import org.jetbrains.kotlin.idea.codeMetaInfo.LINE_MARKER_CODE_META_INFO_CONFIGURATIONS
import org.jetbrains.kotlin.idea.codeMetaInfo.doCodeMetaInfoTest
import org.jetbrains.kotlin.idea.test.IDEA_TEST_DATA_DIR
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleTestFixture
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleTestProjectFixture
import org.jetbrains.kotlin.idea.test.runSkippingUnsupportedTarget
import org.jetbrains.kotlin.idea.test.util.slashedPath
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach

/**
 * Runs the multi-module line marker tests of [doCodeMetaInfoTest] in the composite multiplatform analysis mode.
 * The test data directory of a test holds a directory for each module. The tests of a class share one project.
 */
abstract class AbstractK2MultiModuleLineMarkerTest {
    private val fixture by kotlinMultiModuleTestFixture(projectFixture, IDEA_TEST_DATA_DIR.resolve("multiplatform").slashedPath)

    /**
     * Runs the test of the directory [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ path ->
            runSkippingUnsupportedTarget { doCodeMetaInfoTest(fixture, path, LINE_MARKER_CODE_META_INFO_CONFIGURATIONS) }
        }, javaClass, testDataFilePath)
    }

    @BeforeEach
    fun setCompositeAnalysisMode() {
        KotlinMultiplatformAnalysisModeComponent.setMode(fixture.project, KotlinMultiplatformAnalysisModeComponent.Mode.COMPOSITE)
    }

    @AfterEach
    fun setSeparateAnalysisMode() {
        KotlinMultiplatformAnalysisModeComponent.setMode(fixture.project, KotlinMultiplatformAnalysisModeComponent.Mode.SEPARATE)
    }

    private companion object {
        val projectFixture = kotlinMultiModuleTestProjectFixture()
    }
}
