// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.fir.debugger.evaluate

import com.intellij.openapi.application.EDT
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.idea.base.test.IgnoreTests
import org.jetbrains.kotlin.idea.debugger.evaluate.doCodeFragmentHighlightingTest
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.test.util.invalidateCaches
import org.junit.jupiter.api.AfterEach
import java.nio.file.Paths

/**
 * Runs the highlighting tests of [doCodeFragmentHighlightingTest] in a K2 code fragment, see [configureByK2ModeCodeFragment].
 * The directives of the test file select the descriptor. A test file with `IGNORE_K2` in its last line must fail.
 */
abstract class AbstractK2CodeFragmentHighlightingTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, defaultDescriptor = DEFAULT_DESCRIPTOR)

    /**
     * Runs the test of [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ doTest(it) }, javaClass, testDataFilePath)
    }

    private fun doTest(filePath: String) {
        IgnoreTests.runTestIfNotDisabledByFileDirective(
            Paths.get(filePath),
            IgnoreTests.DIRECTIVES.IGNORE_K2,
            directivePosition = IgnoreTests.DirectivePosition.LAST_LINE_IN_FILE
        ) {
            doCodeFragmentHighlightingTest(myFixture, filePath) { path ->
                // The configuration reads the PSI of the context file, and then configures the code fragment.
                withContext(Dispatchers.EDT) {
                    myFixture.configureByK2ModeCodeFragment(path)
                }
            }
        }
    }

    @AfterEach
    fun invalidateProjectCaches() {
        myFixture.project.invalidateCaches()
    }

    private companion object {
        val DEFAULT_DESCRIPTOR = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
        val projectFixture = kotlinProjectFixture(DEFAULT_DESCRIPTOR)
    }
}
