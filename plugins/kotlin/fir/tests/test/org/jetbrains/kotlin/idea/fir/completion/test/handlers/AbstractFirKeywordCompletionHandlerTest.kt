// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.fir.completion.test.handlers

import com.intellij.codeInsight.completion.CompletionType
import com.intellij.testFramework.fixtures.LightJavaCodeInsightTestFixture
import org.jetbrains.kotlin.idea.base.test.IgnoreTests
import org.jetbrains.kotlin.idea.completion.test.handlers.KotlinCompletionHandlerTester
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.test.util.invalidateCaches
import org.jetbrains.kotlin.test.utils.withExtension
import org.junit.jupiter.api.AfterEach
import java.io.File

/**
 * Runs the K2 keyword completion handler tests of [KotlinCompletionHandlerTester] on the JVM with the Kotlin runtime.
 * A test reads the `.fir` file of the test when it exists. A test file with `IGNORE_K2` must fail.
 * After a passed test, the test fails when the `.fir.kt` and `.fir.kt.after` files are the same as the original files.
 */
abstract class AbstractFirKeywordCompletionHandlerTest {
    private val myFixture: LightJavaCodeInsightTestFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)

    /**
     * Runs the test of [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ path -> doTest(k2CompletionHandlerTestFile(myFixture, path)) }, javaClass, testDataFilePath)
    }

    private fun doTest(testFile: File) {
        IgnoreTests.runTestIfNotDisabledByFileDirective(testFile.toPath(), IgnoreTests.DIRECTIVES.IGNORE_K2, ".after") {
            KotlinCompletionHandlerTester(myFixture, CompletionType.BASIC).doTest(testFile)
            IgnoreTests.cleanUpIdenticalK2TestFile(
                testFile,
                k2Extension = IgnoreTests.FileExtension.FIR,
                additionalFileToMarkFirIdentical = testFile.withExtension("kt.after"),
                additionalFileToDeleteIfIdentical = testFile.withExtension("fir.kt.after"),
                additionalFilesToCompare = listOf(testFile.withExtension("kt.after") to testFile.withExtension("fir.kt.after")),
            )
        }
    }

    @AfterEach
    fun invalidateProjectCaches() {
        myFixture.project.invalidateCaches()
    }

    companion object {
        private val DESCRIPTOR = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
        private val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}
