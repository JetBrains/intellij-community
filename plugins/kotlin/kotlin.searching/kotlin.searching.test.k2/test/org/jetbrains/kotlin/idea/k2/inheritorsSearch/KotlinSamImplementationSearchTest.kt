// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.inheritorsSearch

import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.psi.search.searches.DefinitionsScopedSearch
import com.intellij.psi.search.searches.ReferencesSearch
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.util.QueryExecutor
import org.jetbrains.kotlin.idea.searching.inheritors.KotlinFirDefinitionsSearcher
import org.jetbrains.kotlin.idea.test.KotlinLightCodeInsightFixtureTestCase
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.psi.KtCallExpression
import java.util.concurrent.atomic.AtomicBoolean

class KotlinSamImplementationSearchTest : KotlinLightCodeInsightFixtureTestCase() {
    override fun getProjectDescriptor(): KotlinWithJdkAndRuntimeLightProjectDescriptor = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()

    fun testExplicitJavaSamConstructors() {
        val predicate = myFixture.addClass("package sample; public interface Predicate889 { boolean test(String value); }")
        myFixture.addFileToProject("usage.kt", """
            import sample.Predicate889

            val predicate = Predicate889 { value -> value.isNotEmpty() }
            val qualified = sample.Predicate889({ value -> value.isBlank() })

            fun accept(predicate: Predicate889) {}
            fun implicit() = accept { true }
        """.trimIndent())
        myFixture.addFileToProject("factory.kt", """
            package factory

            fun Predicate889(check: (String) -> Boolean): sample.Predicate889 = error("factory")
            val predicate = Predicate889 { value -> value.isEmpty() }
        """.trimIndent())

        val method = runReadActionBlocking { predicate.methods.single() }
        for (target in listOf(predicate, method)) {
            val implementations = ActionUtil.underModalProgress(project, "Find implementations") {
                DefinitionsScopedSearch.search(target).findAll()
            }
            val calls = runReadActionBlocking { implementations.filterIsInstance<KtCallExpression>().map { it.text } }
            assertSameElements(calls, "Predicate889 { value -> value.isNotEmpty() }", "Predicate889({ value -> value.isBlank() })")
        }
    }

    fun testNonSamInterfaceSkipsReferenceSearch() {
        val target = myFixture.addClass("package sample; public interface NonSam { void first(); void second(); }")
        val searched = AtomicBoolean()
        ExtensionTestUtil.addExtensions(
            ReferencesSearch.EP_NAME,
            listOf(QueryExecutor { parameters, _ ->
                if (parameters.elementToSearch == target) searched.set(true)
                true
            }),
            testRootDisposable
        )

        ActionUtil.underModalProgress(project, "Find implementations") {
            KotlinFirDefinitionsSearcher().execute(DefinitionsScopedSearch.SearchParameters(target)) { true }
        }

        assertFalse("The Kotlin search must skip references for a non-SAM interface", searched.get())
    }
}
