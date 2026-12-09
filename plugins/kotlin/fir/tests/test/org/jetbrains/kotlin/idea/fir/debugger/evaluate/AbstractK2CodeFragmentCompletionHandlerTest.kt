// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.fir.debugger.evaluate

import com.intellij.codeInsight.completion.CompletionType
import com.intellij.openapi.application.EDT
import com.intellij.testFramework.fixtures.LightJavaCodeInsightTestFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.idea.completion.test.handlers.KotlinCompletionHandlerTester
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import java.io.File

/**
 * Runs the basic completion handler tests of [KotlinCompletionHandlerTester] in a K2 code fragment, see [configureByK2ModeCodeFragment].
 * A test file with `IGNORE_K2` must fail.
 */
abstract class AbstractK2CodeFragmentCompletionHandlerTest {
    private val myFixture: LightJavaCodeInsightTestFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)

    /**
     * Runs the test of [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ path ->
            val testFile = File(myFixture.testDataPath, File(path).name)
            KotlinCompletionHandlerTester(myFixture, CompletionType.BASIC).doTest(testFile, configure = {
                // The configuration reads the PSI of the context file, and then configures the code fragment.
                withContext(Dispatchers.EDT) {
                    myFixture.configureByK2ModeCodeFragment(testFile.path)
                }
            })
        }, javaClass, testDataFilePath)
    }

    companion object {
        private val DESCRIPTOR = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
        private val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}
