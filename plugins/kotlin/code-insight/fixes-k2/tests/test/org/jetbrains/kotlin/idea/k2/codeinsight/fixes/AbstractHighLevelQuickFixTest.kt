// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.codeinsight.fixes

import com.intellij.testFramework.runInEdtAndWait
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils
import org.jetbrains.kotlin.idea.fir.K2DirectiveBasedActionUtils
import org.jetbrains.kotlin.idea.quickfix.KotlinQuickFixTester
import org.jetbrains.kotlin.idea.quickfix.tests.K2_QUICK_FIX_DEFAULT_DESCRIPTOR
import org.jetbrains.kotlin.idea.quickfix.tests.k2AfterFileName
import org.jetbrains.kotlin.idea.test.DirectiveBasedActionUtils
import org.jetbrains.kotlin.idea.test.DirectiveBasedActionUtils.KEEP_ACTIONS_LIST_ORDER_DIRECTIVE
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.test.util.invalidateCaches
import org.junit.jupiter.api.AfterEach

/**
 * Runs the K2 quick fix tests of [KotlinQuickFixTester] with the `K2_ACTION:` hints and the K2 error and warning checks.
 * The action list is checked only with the `// KEEP_ACTIONS_LIST_ORDER` directive.
 */
abstract class AbstractHighLevelQuickFixTest {
    private val fixture by kotlinLightCodeInsightFixture(
        projectFixture,
        descriptorForMainFile = { KotlinQuickFixTester.quickFixProjectDescriptor(it, K2_QUICK_FIX_DEFAULT_DESCRIPTOR) },
    )

    /**
     * Runs the test of [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        val tester = KotlinQuickFixTester(
            fixture,
            actionPrefix = "K2_ACTION:",
            checkForWarningsBefore = K2DirectiveBasedActionUtils::checkForWarningsBefore,
            checkForErrorsBefore = K2DirectiveBasedActionUtils::checkForErrorsBefore,
            checkForWarningsAfter = K2DirectiveBasedActionUtils::checkForWarningsAfter,
            checkForErrorsAfter = K2DirectiveBasedActionUtils::checkForErrorsAfter,
            checkAvailableActionsAreExpected = { file, mainFile, actions ->
                val fileText = mainFile.readText()
                // We only explicitly enable checking that all actions are listed in the directives if the
                // KEEP_ACTIONS_LIST_ORDER_DIRECTIVE is present.
                // Most other tests do not list all possible actions and also not their order.
                if (InTextDirectivesUtils.isDirectiveDefined(fileText, KEEP_ACTIONS_LIST_ORDER_DIRECTIVE)) {
                    DirectiveBasedActionUtils.checkAvailableActionsAreExpected(
                        file,
                        mainFile, actions,
                        actionsToExclude = emptyList(),
                        actionsListDirectives = arrayOf(
                            DirectiveBasedActionUtils.K2_ACTIONS_LIST_DIRECTIVE,
                            DirectiveBasedActionUtils.K1_ACTIONS_LIST_DIRECTIVE
                        )
                    )
                }
            },
            afterFileName = { k2AfterFileName(fixture, it) },
        )
        KotlinTestUtils.runTest({ tester.doTest(it) }, javaClass, testDataFilePath)
    }

    @AfterEach
    fun invalidateK2Caches() {
        runInEdtAndWait { fixture.project.invalidateCaches() }
    }

    companion object {
        private val projectFixture = kotlinProjectFixture(K2_QUICK_FIX_DEFAULT_DESCRIPTOR)
    }
}
