// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.selection

import com.intellij.testFramework.fixtures.JavaLightProjectDescriptors
import org.jetbrains.kotlin.idea.KotlinSelectionTester
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture

/**
 * Runs the tests of [KotlinSelectionTester.doTestWordSelection].
 */
abstract class AbstractK2WordSelectionTest {
    private val fixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)

    /**
     * Runs the test of [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ KotlinSelectionTester(fixture).doTestWordSelection(it) }, javaClass, testDataFilePath)
    }

    companion object {
        private val DESCRIPTOR = JavaLightProjectDescriptors.JAVA_LATEST
        private val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}
