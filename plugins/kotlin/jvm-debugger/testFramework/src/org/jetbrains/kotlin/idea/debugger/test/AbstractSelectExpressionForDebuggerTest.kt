// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.

package org.jetbrains.kotlin.idea.debugger.test

import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.psi.PsiElement
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils
import org.jetbrains.kotlin.idea.debugger.core.KotlinEditorTextProvider
import org.jetbrains.kotlin.idea.debugger.core.withCustomConfiguration
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.junit.jupiter.api.Assertions.assertEquals
import java.io.File

/**
 * See also [KotlinDebuggerEvaluatorTest].
 */
sealed class AbstractSelectExpressionForDebuggerTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance())

    protected abstract val expectedDirectiveName: String

    protected fun doTest(unused: String, useAnalysisApi: Boolean) {
        val testFile = File(myFixture.testDataPath, File(unused).name)

        myFixture.configureByFile(testFile.name)
        val fileText = runReadActionBlocking { myFixture.file.text }

        val selectedExpression: PsiElement? = runReadActionBlocking {
            val allowMethodCalls = !InTextDirectivesUtils.isDirectiveDefined(fileText, "DISALLOW_METHOD_CALLS")
            val elementAt = myFixture.file?.findElementAt(myFixture.caretOffset)!!

            KotlinEditorTextProvider.withCustomConfiguration(useAnalysisApi = useAnalysisApi) { provider ->
                provider.findEvaluationTarget(elementAt, allowMethodCalls)
            }
        }

        val actual = runReadActionBlocking { selectedExpression?.text } ?: "null"

        val expectedCustom = InTextDirectivesUtils.findStringWithPrefixes(fileText, "// $expectedDirectiveName: ")
        if (expectedCustom != null) {
            assertEquals(expectedCustom, actual)
        } else {
            val expectedFile = KotlinTestUtils.replaceExtension(testFile, "txt")
            if (expectedFile.exists()) {
                KotlinTestUtils.assertEqualsToFile(expectedFile, actual)
            } else {
                val expected = InTextDirectivesUtils.findStringWithPrefixes(fileText, "// EXPECTED: ")
                assertEquals(expected, actual, "Another expression should be selected")
            }
        }
    }

    companion object {
        private val projectFixture = kotlinProjectFixture(KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance())
    }
}

abstract class AbstractSelectExpressionForDebuggerTestWithAnalysisApi : AbstractSelectExpressionForDebuggerTest() {
    override val expectedDirectiveName: String
        get() = "EXPECTED_ANALYSIS_API"

    protected open fun doTest(unused: String) = doTest(unused, useAnalysisApi = true)

    /**
     * Runs [doTest] for [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ doTest(it) }, javaClass, testDataFilePath)
    }
}
