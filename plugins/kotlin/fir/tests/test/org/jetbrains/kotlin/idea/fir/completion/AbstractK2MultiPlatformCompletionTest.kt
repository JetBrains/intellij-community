// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.fir.completion

import com.intellij.testFramework.common.timeoutRunBlocking
import org.jetbrains.kotlin.idea.completion.test.COMPLETION_TEST_DATA_BASE
import org.jetbrains.kotlin.idea.completion.test.doMultiPlatformCompletionTest
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleTestFixture
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleTestProjectFixture
import org.jetbrains.kotlin.idea.test.runSkippingUnsupportedTarget
import org.jetbrains.kotlin.idea.test.util.slashedPath
import java.io.File
import kotlin.time.Duration.Companion.minutes

/**
 * Runs the multiplatform completion tests of [doMultiPlatformCompletionTest].
 * The test data directory of a test holds a directory for each module. The tests of a class share one project.
 */
abstract class AbstractK2MultiPlatformCompletionTest {
    private val fixture by kotlinMultiModuleTestFixture(projectFixture, COMPLETION_TEST_DATA_BASE.resolve("smartMultiFile").slashedPath + "/")

    /**
     * Runs the test of the directory [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ path ->
            runSkippingUnsupportedTarget {
                timeoutRunBlocking(timeout = 1.minutes) { doMultiPlatformCompletionTest(fixture, File(path)) }
            }
        }, javaClass, testDataFilePath)
    }

    companion object {
        private val projectFixture = kotlinMultiModuleTestProjectFixture()
    }
}
