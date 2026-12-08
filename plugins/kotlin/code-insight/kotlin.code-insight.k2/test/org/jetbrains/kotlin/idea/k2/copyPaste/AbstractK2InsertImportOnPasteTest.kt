// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.copyPaste

import org.jetbrains.kotlin.idea.codeInsight.KotlinInsertImportOnPasteTester
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture

/**
 * Runs the tests of [KotlinInsertImportOnPasteTester]. The directives of each test file select the descriptor.
 */
abstract class AbstractK2InsertImportOnPasteTest {
    private val fixture by kotlinLightCodeInsightFixture(projectFixture)

    /**
     * Runs the copy test of the file [testDataFilePath].
     */
    protected fun doTestCopy(testDataFilePath: String) {
        KotlinInsertImportOnPasteTester(fixture).doTestCopy(testDataFilePath)
    }

    /**
     * Runs the cut test of the file [testDataFilePath].
     */
    protected fun doTestCut(testDataFilePath: String) {
        KotlinInsertImportOnPasteTester(fixture).doTestCut(testDataFilePath)
    }

    /**
     * Runs [test] on [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String, test: (String) -> Unit) {
        KotlinTestUtils.runTest({ test(it) }, javaClass, testDataFilePath)
    }

    companion object {
        private val projectFixture = kotlinProjectFixture()
    }
}
