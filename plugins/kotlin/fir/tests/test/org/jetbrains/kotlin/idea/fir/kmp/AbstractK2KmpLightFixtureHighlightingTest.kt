// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.fir.kmp

import com.intellij.openapi.application.EDT
import com.intellij.testFramework.common.timeoutRunBlocking
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.configureMultiPlatformModuleStructure
import org.jetbrains.kotlin.idea.test.kotlinLightMultiplatformCodeInsightFixture
import kotlin.time.Duration.Companion.minutes

/**
 * Configures the multiplatform test file on the light multiplatform project, and checks the highlighting of all its files.
 */
abstract class AbstractK2KmpLightFixtureHighlightingTest {
    private val myFixture by kotlinLightMultiplatformCodeInsightFixture()

    /**
     * Runs the test of [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ timeoutRunBlocking(timeout = 1.minutes) { doTest(it) } }, javaClass, testDataFilePath)
    }

    private suspend fun doTest(path: String) {
        withContext(Dispatchers.EDT) {
            val allFiles = myFixture.configureMultiPlatformModuleStructure(path).allFiles
            myFixture.testHighlightingAllFiles(true, false, false, *allFiles.toTypedArray())
        }
    }
}
