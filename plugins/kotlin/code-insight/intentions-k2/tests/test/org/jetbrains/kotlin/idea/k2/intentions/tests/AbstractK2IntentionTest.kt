// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.k2.intentions.tests

import com.intellij.testFramework.runInEdtAndWait
import org.jetbrains.kotlin.idea.base.test.IgnoreTests
import org.jetbrains.kotlin.idea.fir.K2DirectiveBasedActionUtils
import org.jetbrains.kotlin.idea.intentions.KotlinIntentionTester
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.idea.test.runAll
import org.jetbrains.kotlin.test.util.invalidateCaches
import org.junit.jupiter.api.AfterEach
import kotlin.io.path.Path

/**
 * Runs the K2 intention tests of [KotlinIntentionTester] with the K2 error checks.
 * The `// IGNORE_K2` directive marks a test that must fail.
 */
abstract class AbstractK2IntentionTest {
    private val fixture by kotlinLightCodeInsightFixture(projectFixture, defaultDescriptor = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance())

    /**
     * Runs the test of [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        val tester = KotlinIntentionTester(
            fixture,
            checkForErrorsBefore = K2DirectiveBasedActionUtils::checkForErrorsBefore,
            checkForErrorsAfter = K2DirectiveBasedActionUtils::checkForErrorsAfter,
            skipErrorsBeforeCheckDirectives =
                KotlinIntentionTester.DEFAULT_SKIP_ERRORS_BEFORE_CHECK_DIRECTIVES + K2DirectiveBasedActionUtils.DISABLE_K2_ERRORS_DIRECTIVE,
            skipErrorsAfterCheckDirectives =
                KotlinIntentionTester.DEFAULT_SKIP_ERRORS_AFTER_CHECK_DIRECTIVES + K2DirectiveBasedActionUtils.DISABLE_K2_ERRORS_DIRECTIVE,
        )
        KotlinTestUtils.runTest({ path ->
            IgnoreTests.runTestIfNotDisabledByFileDirective(Path(path), IgnoreTests.DIRECTIVES.IGNORE_K2) {
                tester.doTest(path)
            }
        }, javaClass, testDataFilePath)
    }

    @AfterEach
    fun invalidateK2CachesAndResetInlayHints() {
        runAll(
            { runInEdtAndWait { fixture.project.invalidateCaches() } },
            { KotlinIntentionTester.resetInlayHints() },
        )
    }

    companion object {
        private val projectFixture = kotlinProjectFixture(KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance())
    }
}
