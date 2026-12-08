// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.j2k.k2

import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.j2k.JavaToKotlinSingleFileConverterTester
import org.jetbrains.kotlin.j2k.javaToKotlinSingleFileConverterFixture

/**
 * Runs the single-file J2K tests of [JavaToKotlinSingleFileConverterTester] in a module with the full JDK.
 */
abstract class AbstractK2JavaToKotlinConverterSingleFileFullJDKTest {
    private val codeInsightFixture = kotlinLightCodeInsightFixture(projectFixture, descriptor = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstanceFullJdk())
    private val converter by javaToKotlinSingleFileConverterFixture(codeInsightFixture)

    /**
     * Runs the test of [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ converter.doTest(it) }, javaClass, testDataFilePath)
    }

    companion object {
        private val projectFixture = kotlinProjectFixture(KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstanceFullJdk())
    }
}
