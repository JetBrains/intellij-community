// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.j2k.k2

import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.j2k.J2K_PROJECT_DESCRIPTOR
import org.jetbrains.kotlin.j2k.JavaToKotlinSingleFileConverterTester
import org.jetbrains.kotlin.j2k.j2kSingleFileProjectDescriptor
import org.jetbrains.kotlin.j2k.javaToKotlinSingleFileConverterFixture

/**
 * Runs the single-file J2K tests of [JavaToKotlinSingleFileConverterTester].
 * A test with the `ADD_LOMBOK_ANNOTATIONS` directive gets a module with Lombok.
 */
abstract class AbstractK2JavaToKotlinConverterSingleFileTest {
    private val codeInsightFixture = kotlinLightCodeInsightFixture(projectFixture, descriptorForMainFile = ::j2kSingleFileProjectDescriptor)
    protected val converter: JavaToKotlinSingleFileConverterTester by javaToKotlinSingleFileConverterFixture(codeInsightFixture)

    /**
     * Runs the test of [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ converter.doTest(it) }, javaClass, testDataFilePath)
    }

    companion object {
        private val projectFixture = kotlinProjectFixture(J2K_PROJECT_DESCRIPTOR)
    }
}
