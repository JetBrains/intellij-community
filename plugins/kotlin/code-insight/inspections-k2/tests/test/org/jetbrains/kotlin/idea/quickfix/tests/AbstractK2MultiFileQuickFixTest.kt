// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.quickfix.tests

import org.jetbrains.kotlin.idea.quickfix.KotlinQuickFixMultiFileTester
import org.jetbrains.kotlin.idea.test.DirectiveBasedActionUtils
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture

/**
 * Runs the K2 quick fix tests of [KotlinQuickFixMultiFileTester] with the `K2_ACTION:` hints.
 */
abstract class AbstractK2MultiFileQuickFixTest {
    private val fixture by kotlinLightCodeInsightFixture(projectFixture)

    /**
     * Runs the test of [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        val tester = KotlinQuickFixMultiFileTester(
            fixture,
            actionPrefix = "K2_ACTION:",
            checkAvailableActionsAreExpected = { mainFile, actions ->
                DirectiveBasedActionUtils.checkAvailableActionsAreExpected(
                    fixture.file,
                    mainFile, actions,
                    actionsToExclude = AbstractK2QuickFixTest.ACTIONS_NOT_IMPLEMENTED + AbstractK2QuickFixTest.ACTIONS_DIFFERENT_FROM_K1,
                    actionsListDirectives = arrayOf(
                        DirectiveBasedActionUtils.K2_ACTIONS_LIST_DIRECTIVE,
                        DirectiveBasedActionUtils.K1_ACTIONS_LIST_DIRECTIVE
                    )
                )
            },
        )
        KotlinTestUtils.runTest({ tester.doTestWithExtraFile(it) }, javaClass, testDataFilePath)
    }

    companion object {
        private val projectFixture = kotlinProjectFixture()
    }
}
