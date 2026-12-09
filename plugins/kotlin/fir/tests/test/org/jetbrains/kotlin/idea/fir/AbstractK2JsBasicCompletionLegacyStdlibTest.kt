// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.fir

import com.intellij.codeInsight.completion.CompletionType
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.LightJavaCodeInsightTestFixture
import org.jetbrains.kotlin.idea.completion.test.KotlinCompletionTester
import org.jetbrains.kotlin.idea.fir.completion.SerializabilityChecker
import org.jetbrains.kotlin.idea.fir.completion.k2CompletionTestFile
import org.jetbrains.kotlin.idea.fir.completion.runK2CompletionTest
import org.jetbrains.kotlin.idea.test.KotlinStdJSLegacyCombinedJarProjectDescriptor
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.platform.js.JsPlatforms
import org.jetbrains.kotlin.test.util.invalidateCaches
import org.junit.jupiter.api.AfterEach
import java.io.File
import kotlin.time.Duration.Companion.minutes

/**
 * Runs the K2 basic completion tests of [KotlinCompletionTester] on JS, with the legacy combined jar of the JS standard library.
 * A test reads the `.fir` file of the test when it exists. A test file with `IGNORE_K2` must fail.
 * Each lookup item must be serializable for the Kotlin LSP, see [SerializabilityChecker].
 */
abstract class AbstractK2JsBasicCompletionLegacyStdlibTest {
    private val myFixture: LightJavaCodeInsightTestFixture
            by kotlinLightCodeInsightFixture(projectFixture, descriptor = KotlinStdJSLegacyCombinedJarProjectDescriptor)

    /**
     * Runs the test of [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ timeoutRunBlocking(timeout = 1.minutes) { doTest(File(it)) } }, javaClass, testDataFilePath)
    }

    private suspend fun doTest(testPath: File) {
        val testFile = k2CompletionTestFile(testPath)
        val tester = KotlinCompletionTester(myFixture, JsPlatforms.defaultJsPlatform, CompletionType.BASIC, checkLookupElement = {
            SerializabilityChecker.checkLookupElement(it, myFixture.project)
        })
        tester.doTest(testFile, executeTest = { test -> runK2CompletionTest(testFile, cleanUpIdenticalK2File = true, test) })
    }

    @AfterEach
    fun invalidateProjectCaches() {
        myFixture.project.invalidateCaches()
    }

    companion object {
        private val projectFixture = kotlinProjectFixture(KotlinStdJSLegacyCombinedJarProjectDescriptor)
    }
}
