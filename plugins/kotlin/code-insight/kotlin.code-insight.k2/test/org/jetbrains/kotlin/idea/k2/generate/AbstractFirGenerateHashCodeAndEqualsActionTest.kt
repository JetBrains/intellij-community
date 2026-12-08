// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.generate

import org.jetbrains.kotlin.idea.codeInsight.generate.KotlinCodeInsightActionTester
import org.jetbrains.kotlin.idea.k2.codeinsight.generate.KotlinGenerateEqualsAndHashcodeAction
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture

/**
 * Runs the "Generate equals() and hashCode()" tests of [KotlinCodeInsightActionTester] with [KotlinGenerateEqualsAndHashcodeAction].
 */
abstract class AbstractFirGenerateHashCodeAndEqualsActionTest {
    private val fixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)

    /**
     * Runs the test of [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest(
            { KotlinCodeInsightActionTester(fixture, createAction = { KotlinGenerateEqualsAndHashcodeAction() }).doHashCodeAndEqualsTest(it) },
            javaClass,
            testDataFilePath,
        )
    }

    companion object {
        private val DESCRIPTOR = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
        private val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}
