// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.navigation

import com.intellij.openapi.application.ReadAction
import com.intellij.testFramework.runInEdtAndGet
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture

/**
 * Runs the "Go to Implementation" tests on one file.
 * The `// REF:` lines of the file give the expected targets.
 * The directives of the file select the project descriptor.
 */
abstract class AbstractKotlinGotoImplementationTest {
    private val fixture by kotlinLightCodeInsightFixture(projectFixture)

    /**
     * Runs the test of [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ doTest(it) }, javaClass, testDataFilePath)
    }

    private fun doTest(path: String) {
        fixture.configureByFile(path)
        val gotoData = runInEdtAndGet { NavigationTestUtils.invokeGotoImplementations(fixture.editor, fixture.file) }
        ReadAction.computeBlocking<Unit, RuntimeException> { NavigationTestUtils.assertGotoDataMatching(fixture.editor, gotoData) }
    }

    companion object {
        private val projectFixture = kotlinProjectFixture()
    }
}