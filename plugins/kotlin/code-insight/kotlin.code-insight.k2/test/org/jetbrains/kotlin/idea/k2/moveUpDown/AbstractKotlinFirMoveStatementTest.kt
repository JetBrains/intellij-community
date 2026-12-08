// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.moveUpDown

import com.intellij.testFramework.runInEdtAndWait
import org.jetbrains.kotlin.idea.codeInsight.moveUpDown.KotlinCodeMoverTester
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.test.util.invalidateCaches
import org.junit.jupiter.api.AfterEach

/**
 * Runs the "Move Statement" tests of [KotlinCodeMoverTester].
 */
abstract class AbstractKotlinFirMoveStatementTest {
    private val fixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)
    private val mover get() = KotlinCodeMoverTester(fixture)

    /**
     * Runs [test] for [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it with one of the `doTest*` methods.
     */
    protected fun runTest(testDataFilePath: String, test: (String) -> Unit) {
        KotlinTestUtils.runTest({ test(it) }, javaClass, testDataFilePath)
    }

    protected fun doTestClassBodyDeclaration(path: String) {
        mover.doTestClassBodyDeclaration(path)
    }

    protected fun doTestExpression(path: String) {
        mover.doTestExpression(path)
    }

    protected fun doTestExpressionWithTrailingComma(path: String) {
        mover.doTestExpressionWithTrailingComma(path)
    }

    protected fun doTestLine(path: String) {
        mover.doTestLine(path)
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
