// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.codeInsight.lineMarkers.test

import org.jetbrains.kotlin.idea.codeInsight.KotlinLineMarkersTester
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture

/**
 * The base of the generated tests of the test framework detection by the run line markers.
 * The generated `@Test` methods call [runTest] with [doPsiBasedTest], [doPureTest] or [doTestWithGradleConfiguration].
 */
abstract class AbstractKotlinPsiBasedTestFrameworkK2Test {
    private val fixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)

    /**
     * Runs [test] for [testDataFilePath] relative to the `@TestRoot` of the generated class.
     */
    protected fun runTest(testDataFilePath: String, test: (String) -> Unit) {
        KotlinTestUtils.runTest({ test(it) }, javaClass, testDataFilePath)
    }

    protected fun doPsiBasedTest(path: String) {
        KotlinLineMarkersTester(fixture).doPsiBasedTest(path)
    }

    protected fun doPureTest(path: String) {
        KotlinLineMarkersTester(fixture).doPureTest(path)
    }

    protected fun doTestWithGradleConfiguration(path: String) {
        KotlinLineMarkersTester(fixture).doTestWithGradleConfiguration(path)
    }

    companion object {
        private val DESCRIPTOR = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
        private val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}
