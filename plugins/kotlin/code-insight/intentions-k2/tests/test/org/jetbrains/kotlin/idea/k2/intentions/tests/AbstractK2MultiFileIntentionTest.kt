// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.intentions.tests

import org.jetbrains.kotlin.idea.intentions.KotlinMultiFileIntentionTester
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture

/**
 * Runs the K2 multi-file intention tests of [KotlinMultiFileIntentionTester]. The `intentionK2Class` key names the intention.
 */
abstract class AbstractK2MultiFileIntentionTest {
    private val fixture by kotlinLightCodeInsightFixture(
        projectFixture,
        descriptorForMainFile = KotlinMultiFileIntentionTester::projectDescriptor,
    )

    /**
     * Runs the test of [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ KotlinMultiFileIntentionTester(fixture, "intentionK2Class").doTest(it) }, javaClass, testDataFilePath)
    }

    companion object {
        private val projectFixture = kotlinProjectFixture()
    }
}
