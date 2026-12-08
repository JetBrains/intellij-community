// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.slicer

import com.intellij.testFramework.runInEdtAndWait
import org.jetbrains.kotlin.idea.slicer.KotlinSlicerTester
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.TestMetadataUtil
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleTestFixture
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleTestProjectFixture
import org.jetbrains.kotlin.idea.test.runSkippingUnsupportedTarget
import org.jetbrains.kotlin.idea.test.util.slashedPath
import org.jetbrains.kotlin.test.util.invalidateCaches
import org.junit.jupiter.api.AfterEach
import java.io.File

/**
 * Runs the multiplatform slicer tests of [KotlinSlicerTester.doMultiplatformTest].
 * The test data directory of a test holds a directory for each module.
 * The tests of a class share one project.
 */
abstract class AbstractFirSlicerMultiplatformTest {
    private val fixture by kotlinMultiModuleTestFixture(projectFixture, File(TestMetadataUtil.getTestDataPath(javaClass)).slashedPath)

    /**
     * Runs the test of the directory [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ path ->
            runSkippingUnsupportedTarget { KotlinSlicerTester.doMultiplatformTest(fixture, File(path)) }
        }, javaClass, testDataFilePath)
    }

    @AfterEach
    fun invalidateProjectCaches() {
        runInEdtAndWait { fixture.project.invalidateCaches() }
    }

    companion object {
        private val projectFixture = kotlinMultiModuleTestProjectFixture()
    }
}
