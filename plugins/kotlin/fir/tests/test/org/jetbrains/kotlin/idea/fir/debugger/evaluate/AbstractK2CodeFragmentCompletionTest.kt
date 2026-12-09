// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.fir.debugger.evaluate

import com.intellij.codeInsight.completion.CompletionType
import com.intellij.openapi.application.EDT
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture
import com.intellij.testFramework.fixtures.LightJavaCodeInsightTestFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.idea.base.test.IgnoreTests
import org.jetbrains.kotlin.idea.completion.test.KotlinCompletionTester
import org.jetbrains.kotlin.idea.completion.test.KotlinJdkAndLibraryProjectDescriptorOnJdk18
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.platform.jvm.JvmPlatforms
import java.io.File
import kotlin.time.Duration.Companion.minutes

/**
 * Runs the basic completion tests of [KotlinCompletionTester] in a K2 code fragment, see [configureByK2ModeCodeFragment].
 * A test file with `IGNORE_K2` in its last line must fail.
 */
abstract class AbstractK2CodeFragmentCompletionTest {
    private val myFixture: LightJavaCodeInsightTestFixture
            by kotlinLightCodeInsightFixture(projectFixture, descriptor = KotlinJdkAndLibraryProjectDescriptorOnJdk18)

    /**
     * Runs the test of [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ path ->
            runK2CodeFragmentCompletionTest(myFixture, File(path)) {
                // The configuration reads the PSI of the context file, and then configures the code fragment.
                withContext(Dispatchers.EDT) {
                    myFixture.configureByK2ModeCodeFragment(path)
                }
            }
        }, javaClass, testDataFilePath)
    }

    companion object {
        private val projectFixture = kotlinProjectFixture(KotlinJdkAndLibraryProjectDescriptorOnJdk18)
    }
}

/**
 * Runs the completion test of [testFile] on [fixture] with [configure], unless the last line of [testFile] has `IGNORE_K2`.
 * A test with the directive must fail.
 */
internal fun runK2CodeFragmentCompletionTest(fixture: JavaCodeInsightTestFixture, testFile: File, configure: suspend () -> Unit) {
    IgnoreTests.runTestIfNotDisabledByFileDirective(
        testFile.toPath(),
        IgnoreTests.DIRECTIVES.IGNORE_K2,
        directivePosition = IgnoreTests.DirectivePosition.LAST_LINE_IN_FILE
    ) {
        timeoutRunBlocking(timeout = 1.minutes) {
            KotlinCompletionTester(fixture, JvmPlatforms.jvm8, CompletionType.BASIC).doTest(testFile, configure)
        }
    }
}
