// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.surroundWith

import com.intellij.testFramework.runInEdtAndWait
import org.jetbrains.kotlin.idea.codeInsight.surroundWith.KotlinSurroundWithTester
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.test.util.invalidateCaches
import org.junit.jupiter.api.AfterEach

/**
 * Runs the "Surround With" tests of [KotlinSurroundWithTester].
 * Each `doTestWith*` method runs the test with one surrounder.
 */
abstract class AbstractKotlinFirSurroundWithTest {
    private val fixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)
    private val surroundWith get() = KotlinSurroundWithTester(fixture)

    /**
     * Runs [test] for [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it with one of the `doTestWith*` methods.
     */
    protected fun runTest(testDataFilePath: String, test: (String) -> Unit) {
        KotlinTestUtils.runTest({ test(it) }, javaClass, testDataFilePath)
    }

    protected fun doTestWithIfSurrounder(path: String) {
        surroundWith.doTestWithIfSurrounder(path)
    }

    protected fun doTestWithIfElseSurrounder(path: String) {
        surroundWith.doTestWithIfElseSurrounder(path)
    }

    protected fun doTestWithIfElseExpressionSurrounder(path: String) {
        surroundWith.doTestWithIfElseExpressionSurrounder(path)
    }

    protected fun doTestWithIfElseExpressionBracesSurrounder(path: String) {
        surroundWith.doTestWithIfElseExpressionBracesSurrounder(path)
    }

    protected fun doTestWithNotSurrounder(path: String) {
        surroundWith.doTestWithNotSurrounder(path)
    }

    protected fun doTestWithParenthesesSurrounder(path: String) {
        surroundWith.doTestWithParenthesesSurrounder(path)
    }

    protected fun doTestWithStringTemplateSurrounder(path: String) {
        surroundWith.doTestWithStringTemplateSurrounder(path)
    }

    protected fun doTestWithWhenSurrounder(path: String) {
        surroundWith.doTestWithWhenSurrounder(path)
    }

    protected fun doTestWithTryCatchSurrounder(path: String) {
        surroundWith.doTestWithTryCatchSurrounder(path)
    }

    protected fun doTestWithTryCatchExpressionSurrounder(path: String) {
        surroundWith.doTestWithTryCatchExpressionSurrounder(path)
    }

    protected fun doTestWithTryFinallyExpressionSurrounder(path: String) {
        surroundWith.doTestWithTryFinallyExpressionSurrounder(path)
    }

    protected fun doTestWithTryCatchFinallySurrounder(path: String) {
        surroundWith.doTestWithTryCatchFinallySurrounder(path)
    }

    protected fun doTestWithTryCatchFinallyExpressionSurrounder(path: String) {
        surroundWith.doTestWithTryCatchFinallyExpressionSurrounder(path)
    }

    protected fun doTestWithTryFinallySurrounder(path: String) {
        surroundWith.doTestWithTryFinallySurrounder(path)
    }

    protected fun doTestWithFunctionLiteralSurrounder(path: String) {
        surroundWith.doTestWithFunctionLiteralSurrounder(path)
    }

    protected fun doTestWithSurroundWithIfExpression(path: String) {
        surroundWith.doTestWithSurroundWithIfExpression(path)
    }

    protected fun doTestWithSurroundWithIfElseExpression(path: String) {
        surroundWith.doTestWithSurroundWithIfElseExpression(path)
    }

    protected fun doTestWithWhileSurrounder(path: String) {
        surroundWith.doTestWithWhileSurrounder(path)
    }

    protected fun doTestWithDoWhileSurrounder(path: String) {
        surroundWith.doTestWithDoWhileSurrounder(path)
    }

    protected fun doTestWithForSurrounder(path: String) {
        surroundWith.doTestWithForSurrounder(path)
    }

    @AfterEach
    fun invalidateProjectCaches() {
        runInEdtAndWait { fixture.project.invalidateCaches() }
    }

    companion object {
        private val DESCRIPTOR = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
        private val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}
