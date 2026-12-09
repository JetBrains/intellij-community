// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.findUsages

import org.jetbrains.kotlin.findUsages.FindUsageTestType
import org.jetbrains.kotlin.findUsages.MULTI_MODULE_FIND_USAGES_TEST_DATA_DIR
import org.jetbrains.kotlin.findUsages.runMultiModuleFindUsagesTest
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleTestFixture
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleTestProjectFixture
import org.jetbrains.kotlin.idea.test.runSkippingUnsupportedTarget
import org.jetbrains.kotlin.idea.test.util.slashedPath
import org.jetbrains.kotlin.test.util.invalidateCaches
import org.junit.jupiter.api.AfterEach
import java.io.File

/**
 * Runs the K2 multi-module find usages tests of [runMultiModuleFindUsagesTest].
 * The test data directory of a test holds a directory for each module. The tests of a class share one project.
 */
abstract class AbstractFindUsagesMultiModuleFirTest {
    private val fixture by kotlinMultiModuleTestFixture(projectFixture, MULTI_MODULE_FIND_USAGES_TEST_DATA_DIR.slashedPath + "/")

    /**
     * Runs the test of the directory [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ path ->
            runSkippingUnsupportedTarget { runMultiModuleFindUsagesTest(fixture, File(path), FindUsageTestType.FIR, ignoreLog = true) }
        }, javaClass, testDataFilePath)
    }

    @AfterEach
    fun invalidateProjectCaches() {
        fixture.project.invalidateCaches()
    }

    companion object {
        private val projectFixture = kotlinMultiModuleTestProjectFixture()
    }
}
