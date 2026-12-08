// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.inheritorsSearch

import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.psi.search.searches.DefinitionsScopedSearch
import org.jetbrains.kotlin.idea.test.KotlinLightCodeInsightFixtureTestCase
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.psi.KtCallExpression

class KotlinSamImplementationSearchTest : KotlinLightCodeInsightFixtureTestCase() {
    override fun getProjectDescriptor(): KotlinWithJdkAndRuntimeLightProjectDescriptor = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()

    fun testExplicitJavaSamConstructors() {
        val predicate = myFixture.addClass("package sample; public interface Predicate { boolean test(String value); }")
        myFixture.addFileToProject("usage.kt", """
            import sample.Predicate

            val predicate = Predicate { value -> value.isNotEmpty() }
            val qualified = sample.Predicate({ value -> value.isBlank() })

            fun accept(predicate: Predicate) {}
            fun implicit() = accept { true }
        """.trimIndent())
        myFixture.addFileToProject("factory.kt", """
            package factory

            fun Predicate(check: (String) -> Boolean): sample.Predicate = error("factory")
            val predicate = Predicate { value -> value.isEmpty() }
        """.trimIndent())

        val method = runReadActionBlocking { predicate.methods.single() }
        for (target in listOf(predicate, method)) {
            val implementations = ActionUtil.underModalProgress(project, "Find implementations") {
                DefinitionsScopedSearch.search(target).findAll()
            }
            val calls = runReadActionBlocking { implementations.filterIsInstance<KtCallExpression>().map { it.text } }
            assertSameElements(calls, "Predicate { value -> value.isNotEmpty() }", "Predicate({ value -> value.isBlank() })")
        }
    }
}
