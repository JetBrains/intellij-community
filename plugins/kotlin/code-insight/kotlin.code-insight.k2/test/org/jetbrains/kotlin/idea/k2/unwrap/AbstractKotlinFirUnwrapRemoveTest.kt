// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.unwrap

import com.intellij.codeInsight.unwrap.Unwrapper
import com.intellij.testFramework.runInEdtAndWait
import org.jetbrains.kotlin.idea.codeInsight.unwrap.KotlinFunctionParameterUnwrapper
import org.jetbrains.kotlin.idea.codeInsight.unwrap.KotlinLambdaUnwrapper
import org.jetbrains.kotlin.idea.codeInsight.unwrap.KotlinUnwrapRemoveTester
import org.jetbrains.kotlin.idea.codeInsight.unwrap.KotlinUnwrappers
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.test.util.invalidateCaches
import org.junit.jupiter.api.AfterEach

/**
 * Runs the "Unwrap/Remove" tests of [KotlinUnwrapRemoveTester].
 * Each `doTest*` method selects the expected unwrapper of the test.
 */
abstract class AbstractKotlinFirUnwrapRemoveTest {
    private val fixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)

    /**
     * Runs [test] for [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it with one of the `doTest*` methods.
     */
    protected fun runTest(testDataFilePath: String, test: (String) -> Unit) {
        KotlinTestUtils.runTest({ test(it) }, javaClass, testDataFilePath)
    }

    protected fun doTestExpressionRemover(path: String): Unit = doTest(path, KotlinUnwrappers.KotlinExpressionRemover::class.java)
    protected fun doTestThenUnwrapper(path: String): Unit = doTest(path, KotlinUnwrappers.KotlinThenUnwrapper::class.java)
    protected fun doTestElseUnwrapper(path: String): Unit = doTest(path, KotlinUnwrappers.KotlinElseUnwrapper::class.java)
    protected fun doTestElseRemover(path: String): Unit = doTest(path, KotlinUnwrappers.KotlinElseRemover::class.java)
    protected fun doTestLoopUnwrapper(path: String): Unit = doTest(path, KotlinUnwrappers.KotlinLoopUnwrapper::class.java)
    protected fun doTestTryUnwrapper(path: String): Unit = doTest(path, KotlinUnwrappers.KotlinTryUnwrapper::class.java)
    protected fun doTestCatchUnwrapper(path: String): Unit = doTest(path, KotlinUnwrappers.KotlinCatchUnwrapper::class.java)
    protected fun doTestCatchRemover(path: String): Unit = doTest(path, KotlinUnwrappers.KotlinCatchRemover::class.java)
    protected fun doTestFinallyUnwrapper(path: String): Unit = doTest(path, KotlinUnwrappers.KotlinFinallyUnwrapper::class.java)
    protected fun doTestFinallyRemover(path: String): Unit = doTest(path, KotlinUnwrappers.KotlinFinallyRemover::class.java)
    protected fun doTestLambdaUnwrapper(path: String): Unit = doTest(path, KotlinLambdaUnwrapper::class.java)
    protected fun doTestFunctionParameterUnwrapper(path: String): Unit = doTest(path, KotlinFunctionParameterUnwrapper::class.java)

    private fun doTest(path: String, unwrapperClass: Class<out Unwrapper>) {
        KotlinUnwrapRemoveTester(fixture).doTest(path, unwrapperClass)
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
