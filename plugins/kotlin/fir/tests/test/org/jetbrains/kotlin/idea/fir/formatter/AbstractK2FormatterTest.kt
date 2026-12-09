// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.formatter

import org.jetbrains.kotlin.formatter.doFormatterTest
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.test.util.invalidateCaches
import org.junit.jupiter.api.AfterEach

/**
 * Runs the formatter tests of [doFormatterTest]. The directives of the expected file select the descriptor.
 */
abstract class AbstractK2FormatterTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture)

    /**
     * Runs the test of [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        runTest(testDataFilePath, ::doTest)
    }

    /**
     * Runs [test] for [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it with one of the `doTest*` methods.
     */
    protected fun runTest(testDataFilePath: String, test: (String) -> Unit) {
        KotlinTestUtils.runTest({ test(it) }, javaClass, testDataFilePath)
    }

    protected fun doTest(expectedFileNameWithExtension: String) {
        doFormatterTest(myFixture, expectedFileNameWithExtension)
    }

    protected fun doTestInverted(expectedFileNameWithExtension: String) {
        doFormatterTest(myFixture, expectedFileNameWithExtension, inverted = true, callSite = false)
    }

    protected fun doTestInvertedCallSite(expectedFileNameWithExtension: String) {
        doFormatterTest(myFixture, expectedFileNameWithExtension, inverted = true, callSite = false)
    }

    protected fun doTestCallSite(expectedFileNameWithExtension: String) {
        doFormatterTest(myFixture, expectedFileNameWithExtension, inverted = false, callSite = true)
    }

    @AfterEach
    fun invalidateProjectCaches() {
        myFixture.project.invalidateCaches()
    }

    private companion object {
        val projectFixture = kotlinProjectFixture()
    }
}
