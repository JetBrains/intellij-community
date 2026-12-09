// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.search

import com.intellij.codeInsight.navigation.GotoTargetHandler.computePresentationInBackground
import com.intellij.codeInsight.navigation.ItemWithPresentation
import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.openapi.application.runReadAction
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.search.searches.DefinitionsScopedSearch
import com.intellij.psi.util.parentOfType
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtFile
import java.nio.file.Paths

/**
 * Searches the implementations of the declaration at the caret, and compares them with the `.result.kt` file.
 */
abstract class AbstractHLImplementationSearcherTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, defaultDescriptor = DEFAULT_DESCRIPTOR)

    /**
     * Runs the test of [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ doTest(it) }, javaClass, testDataFilePath)
    }

    private fun doTest(testFilePath: String) {
        myFixture.configureByFile(testFilePath) as KtFile

        val declarationAtCaret = runReadAction { myFixture.elementAtCaret.parentOfType<KtDeclaration>(withSelf = true) }
            ?: error("No declaration found at caret")

        val project = myFixture.project
        val result = ActionUtil.underModalProgress(project, "") { DefinitionsScopedSearch.search(declarationAtCaret).asIterable().toList() }
        val hasDifferentNames = runReadAction { result.mapNotNull { (it as? PsiNamedElement)?.name }.distinct().size > 1 }
        val presentations = computePresentationInBackground(project, result.toTypedArray(), hasDifferentNames)
        val actual = runReadAction { render(presentations) }
        KotlinTestUtils.assertEqualsToSibling(Paths.get(testFilePath), ".result.kt", actual)
    }

    private fun render(presentations: List<ItemWithPresentation>): String = buildList {
        for (presentation in presentations) {
            val element = presentation.dereference() ?: error("Unable to restore")
            val name = presentation.presentation.presentableText
            add(element::class.simpleName!! + ": " + name)
        }
    }.sorted().joinToString(separator = "\n")

    companion object {
        private val DEFAULT_DESCRIPTOR = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
        private val projectFixture = kotlinProjectFixture(DEFAULT_DESCRIPTOR)
    }
}
