// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.search

import com.intellij.openapi.application.runReadAction
import com.intellij.psi.util.parentOfType
import com.intellij.testFramework.LightVirtualFile
import org.jetbrains.kotlin.analysis.api.session.analysisScope
import org.jetbrains.kotlin.analysis.api.session.analyze
import org.jetbrains.kotlin.idea.base.projectStructure.KotlinResolveScopeEnlarger
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtFile

/**
 * Registers a [KotlinResolveScopeEnlarger] for a file out of the project, and checks that the analysis scope of the element
 * at the caret contains the file.
 */
abstract class AbstractScopeEnlargerTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture)

    /**
     * Runs the test of [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ doTest(it) }, javaClass, testDataFilePath)
    }

    private fun doTest(testFilePath: String) {
        myFixture.configureByFile(testFilePath) as KtFile
        val fileOutOfProjectScope = LightVirtualFile("dummy.txt", "No content")

        val ktElementAtCaret = runReadAction { myFixture.elementAtCaret.parentOfType<KtElement>(withSelf = true) }
            ?: error("No declaration found at caret")

        KotlinResolveScopeEnlarger.EP_NAME.point.registerExtension(
            KtResolveScopeEnlargerForTests(fileOutOfProjectScope), myFixture.testRootDisposable
        )

        runReadAction {
            analyze(ktElementAtCaret) {
                assert(analysisScope.contains(fileOutOfProjectScope))
            }
        }
    }

    companion object {
        private val projectFixture = kotlinProjectFixture()
    }
}
