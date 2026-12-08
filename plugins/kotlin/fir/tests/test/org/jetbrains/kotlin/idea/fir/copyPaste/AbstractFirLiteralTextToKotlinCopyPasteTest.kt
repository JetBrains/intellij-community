// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.copyPaste

import org.jetbrains.kotlin.idea.conversion.copy.KotlinLiteralCopyPasteTester
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import java.io.File

/**
 * Runs the tests of [KotlinLiteralCopyPasteTester.doTextToKotlinTest].
 * The expected file is the `.expected.k2.kt` file when it exists, or else the `.expected.kt` file.
 */
abstract class AbstractFirLiteralTextToKotlinCopyPasteTest {
    private val fixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)

    /**
     * Runs the test of [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ KotlinLiteralCopyPasteTester(fixture).doTextToKotlinTest(it, ::expectedFile) }, javaClass, testDataFilePath)
    }

    private fun expectedFile(testFile: File): File {
        return File(testFile.parent, testFile.nameWithoutExtension + ".expected.k2.kt").takeIf { it.exists() }
            ?: File(testFile.parent, testFile.nameWithoutExtension + ".expected.kt")
    }

    companion object {
        private val DESCRIPTOR = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
        private val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}
