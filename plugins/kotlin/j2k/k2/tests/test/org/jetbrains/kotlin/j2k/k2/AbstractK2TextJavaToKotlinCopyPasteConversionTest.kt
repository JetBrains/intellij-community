// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.j2k.k2

import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.j2k.J2K_PROJECT_DESCRIPTOR
import org.jetbrains.kotlin.j2k.JavaToKotlinCopyPasteConversionTester
import org.jetbrains.kotlin.j2k.javaToKotlinCopyPasteConversionFixture

/**
 * Runs the J2K copy-paste tests of [JavaToKotlinCopyPasteConversionTester] that copy Java code as plain text.
 */
abstract class AbstractK2TextJavaToKotlinCopyPasteConversionTest {
    private val codeInsightFixture = kotlinLightCodeInsightFixture(projectFixture, descriptor = J2K_PROJECT_DESCRIPTOR)
    private val copyPaste by javaToKotlinCopyPasteConversionFixture(codeInsightFixture)

    /**
     * Runs the test of [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ copyPaste.doPlainTextTest(it) }, javaClass, testDataFilePath)
    }

    companion object {
        private val projectFixture = kotlinProjectFixture(J2K_PROJECT_DESCRIPTOR)
    }
}
