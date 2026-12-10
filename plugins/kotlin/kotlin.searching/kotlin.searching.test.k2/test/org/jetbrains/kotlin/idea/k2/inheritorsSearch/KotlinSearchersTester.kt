// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.inheritorsSearch

import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.psi.ElementDescriptionUtil
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiMethod
import com.intellij.psi.util.parentOfType
import com.intellij.testFramework.fixtures.CodeInsightTestFixture
import com.intellij.usageView.UsageViewLongNameLocation
import com.intellij.util.Query
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.psi.KtCallableDeclaration
import org.jetbrains.kotlin.psi.KtClass
import java.nio.file.Paths

/**
 * Runs a search for the declaration at the caret of a test data file of [fixture].
 * It compares the rendered results with the `.result.kt` sibling file of the test data file.
 * The search functions select the searcher of the test.
 * The search runs on the test thread without a read action, as the searchers take their own read actions.
 */
class KotlinSearchersTester(
    private val fixture: CodeInsightTestFixture,
    private val searchClass: (KtClass) -> Query<out PsiElement>,
    private val searchCallable: (KtCallableDeclaration) -> Query<out PsiElement>,
    private val searchJavaClass: (PsiClass) -> Query<out PsiElement>,
    private val searchJavaMethod: (PsiMethod) -> Query<out PsiElement>,
) {
    fun doTestKotlinClass(testFilePath: String) {
        fixture.configureByFile(testFilePath)
        val ktClass = declarationAtCaret<KtClass>(fixture)

        if (testFilePath.contains("withJava")) {
            fixture.configureByFile(testFilePath.replace("kt", "java"))
        }

        checkSearchResults(testFilePath, searchClass(ktClass).asIterable().toList())
    }

    fun doTestCallable(testFilePath: String) {
        fixture.configureByFile(testFilePath)
        val ktFunction = declarationAtCaret<KtCallableDeclaration>(fixture)

        if (testFilePath.contains("withJava")) {
            fixture.configureByFile(testFilePath.replace("kt", "java"))
        }

        checkSearchResults(testFilePath, searchCallable(ktFunction).asIterable().toList())
    }

    fun doTestJavaClass(testFilePath: String) {
        fixture.configureByFile(testFilePath.replace(".java", ".kt"))
        fixture.configureByFile(testFilePath)
        val psiClass = declarationAtCaret<PsiClass>(fixture)

        checkSearchResults(testFilePath, searchJavaClass(psiClass).asIterable().toList())
    }

    fun doTestJavaMethod(testFilePath: String) {
        fixture.configureByFile(testFilePath.replace(".java", ".kt"))
        fixture.configureByFile(testFilePath)
        val psiMethod = declarationAtCaret<PsiMethod>(fixture)

        checkSearchResults(testFilePath, searchJavaMethod(psiMethod).asIterable().toList())
    }
}

/**
 * Returns the declaration of type [T] at the caret of [fixture], or the declaration of type [T] that contains the caret element.
 */
inline fun <reified T : PsiElement> declarationAtCaret(fixture: CodeInsightTestFixture): T = runReadActionBlocking {
    fixture.elementAtCaret.parentOfType<T>(withSelf = true)
} ?: error("No declaration found at caret")

/**
 * Compares the rendered [elements] with the `.result.kt` sibling file of [testFilePath].
 */
fun checkSearchResults(testFilePath: String, elements: Collection<PsiElement>) {
    val actual = runReadActionBlocking { renderSearchResults(elements) }
    KotlinTestUtils.assertEqualsToSibling(Paths.get(testFilePath), ".result.kt", actual)
}

/**
 * Renders each of [elements] as its class name and its long name, one element on each line, in the sorted order.
 */
fun renderSearchResults(elements: Collection<PsiElement>): String = buildList {
    for (declaration in elements) {
        val name = ElementDescriptionUtil.getElementDescription(declaration, UsageViewLongNameLocation.INSTANCE)
        add(declaration::class.simpleName!! + ": " + name)
    }
}.sorted().joinToString(separator = "\n")
