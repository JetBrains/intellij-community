// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2

import org.jetbrains.kotlin.idea.codeInsight.KotlinPairMatcherTester
import org.jetbrains.kotlin.idea.test.KotlinLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture

/**
 * Runs the pair matcher tests of [KotlinPairMatcherTester].
 */
abstract class AbstractKotlinFirPairMatcherTest {
    private val fixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = KotlinLightProjectDescriptor.INSTANCE)

    /**
     * Runs the test of [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ KotlinPairMatcherTester(fixture).doTest(it) }, javaClass, testDataFilePath)
    }

    companion object {
        private val projectFixture = kotlinProjectFixture(KotlinLightProjectDescriptor.INSTANCE)
    }
}
