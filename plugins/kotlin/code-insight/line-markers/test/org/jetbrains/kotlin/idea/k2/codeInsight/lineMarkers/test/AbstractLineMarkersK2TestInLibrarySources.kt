// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.codeInsight.lineMarkers.test

import org.jetbrains.kotlin.idea.codeInsight.KotlinLineMarkersTester
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture

/**
 * The base of the generated line marker tests in library sources. The generated `@Test` methods call [runTest].
 * Each test compiles the library of [KotlinLineMarkersTester.doTestWithLibrarySources], and adds it to the module for the test.
 */
abstract class AbstractLineMarkersK2TestInLibrarySources {
    private val fixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)

    /**
     * Runs the line marker test of [testDataFilePath] relative to the `@TestRoot` of the generated class.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ KotlinLineMarkersTester(fixture).doTestWithLibrarySources(it) }, javaClass, testDataFilePath)
    }

    companion object {
        private val DESCRIPTOR = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
        private val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}
