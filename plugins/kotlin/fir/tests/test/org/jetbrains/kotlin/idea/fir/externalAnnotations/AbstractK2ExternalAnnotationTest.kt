// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.externalAnnotations

import org.jetbrains.kotlin.idea.base.test.IgnoreTests
import org.jetbrains.kotlin.idea.externalAnnotations.doExternalAnnotationTest
import org.jetbrains.kotlin.idea.externalAnnotations.externalAnnotationsProjectDescriptor
import org.jetbrains.kotlin.idea.test.IDEA_TEST_DATA_DIR
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import java.io.File

/**
 * Runs the external annotation tests of [doExternalAnnotationTest] on the `.fir.kt` file of the test, when it exists.
 */
abstract class AbstractK2ExternalAnnotationTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)

    /**
     * Runs the test of [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ doTest(it) }, javaClass, testDataFilePath)
    }

    private fun doTest(kotlinFilePath: String) {
        val original = File(kotlinFilePath)
        val k2Extension = IgnoreTests.FileExtension.FIR
        doExternalAnnotationTest(myFixture, IgnoreTests.getK2TestFile(original, k2Extension).path)
        IgnoreTests.cleanUpIdenticalK2TestFile(original, k2Extension)
    }

    private companion object {
        val DESCRIPTOR = externalAnnotationsProjectDescriptor(IDEA_TEST_DATA_DIR.resolve("externalAnnotations"))
        val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}
