// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.j2k.k2

import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.j2k.JavaToKotlinMultiFileConverterTester
import org.jetbrains.kotlin.j2k.javaToKotlinMultiFileConverterFixture

/**
 * Runs the multi-file J2K tests of [JavaToKotlinMultiFileConverterTester].
 */
abstract class AbstractK2JavaToKotlinConverterMultiFileTest {
    private val codeInsightFixture = kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)
    private val converter by javaToKotlinMultiFileConverterFixture(codeInsightFixture)

    /**
     * Runs the test of the directory [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ converter.doTest(it) }, javaClass, testDataFilePath)
    }

    companion object {
        private val DESCRIPTOR = KotlinWithJdkAndRuntimeLightProjectDescriptor()
        private val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}
